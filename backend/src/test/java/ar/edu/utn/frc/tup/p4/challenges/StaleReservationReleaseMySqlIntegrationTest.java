package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.services.challenges.EngineAttemptStatusClient;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationReleaseJob;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The job that frees stale reservations against the real database, with the
 * Challenge Engine faked: what it releases only when the engine confirms, and
 * the limit of releasing without a closure (the attempt keeps no settlement).
 */
// A window of 2 candidates and one page, so the sharing between organizations shows.
@TestPropertySource(properties = {"app.challenges.stale-reservations.enabled=true",
        "app.challenges.stale-reservations.max-per-run=2",
        "app.challenges.stale-reservations.max-pages-per-run=1"})
class StaleReservationReleaseMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    // Past the 48 h closed-margin of application.properties (#589), so a closed attempt is released.
    private static final Instant LONG_AGO = Instant.now().minusSeconds(50L * 3600);

    @MockitoBean
    private EngineAttemptStatusClient engine;

    @Autowired
    private StaleReservationReleaseJob job;

    private static EngineAttemptStatus closed(String attempt, Boolean published) {
        return new EngineAttemptStatus(attempt, true, "COMPLETED", true, null, LONG_AGO, published);
    }

    private void engineSays(String attempt, EngineAttemptStatus row) {
        when(engine.statusOf(any())).thenAnswer(call -> Map.of(attempt, row));
    }

    /** Moves the reservation 30 hours back: the holds and the RESERVED transition of the attempt. */
    private void ageReservation(Fixture account, String attempt) {
        jdbcTemplate.update("UPDATE life_holds SET created_datetime = created_datetime - INTERVAL 30 HOUR "
                + "WHERE account_id = ? AND challenge_id = ?", account.id().toString(), attempt);
        jdbcTemplate.update("UPDATE inventory_item_transitions SET created_datetime = "
                + "created_datetime - INTERVAL 30 HOUR WHERE account_id = ? AND challenge_id = ? "
                + "AND transition_type = 'RESERVED'", account.id().toString(), attempt);
    }

    private void assertUntouched(Fixture account, String attempt, UUID item) {
        assertEquals("PENDING", holdStatus(account, attempt));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
    }

    @Test
    @DisplayName("Hold viejo y Motor confirma el cierre: se libera el hold con STALE_RESERVATION y los items")
    void anOldHoldWhoseAttemptTheEngineClosedIsReleased() throws Exception {
        Fixture account = account(INITIAL_LIVES, "100.00");
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservation(account, attempt);
        engineSays(attempt, closed(attempt, true));
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            job.run();

            String line = audit.lines("STALE_RESERVATION_RELEASED").stream().findFirst().orElseThrow();
            assertTrue(line.contains(attempt) && line.contains("closed"), line);
            assertEquals(1, audit.lines("STALE_RESERVATION_RELEASED").size());
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("STALE_RESERVATION", holdReleaseReason(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        assertEquals(coinRows, ledgerRows("coins_ledgers", account));
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM life_holds_audit WHERE account_id = ? "
                + "AND release_reason = 'STALE_RESERVATION'", Integer.class, account.id().toString()),
                "the mirror table accepts the new reason");
        assertEquals(0, settlementRows(account, attempt), "it is not a closure of the attempt");
        assertPublished(account, before, Map.of("LIFE_HOLD_RELEASED", 1));
        assertEquals("STALE_RESERVATION",
                outboxPayload(account, "LIFE_HOLD_RELEASED").get("release_reason").asText());
    }

    @Test
    @DisplayName("Si Motor dice que el intento sigue abierto no cambia nada")
    void anOpenAttemptIsLeftAlone() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservation(account, attempt);
        engineSays(attempt, new EngineAttemptStatus(attempt, true, "STARTED", false, null, null, null));
        Map<String, Integer> before = outboxEventTypes(account);

        job.run();

        assertUntouched(account, attempt, item);
        assertPublished(account, before, Map.of());
    }

    @Test
    @DisplayName("Cerrado pero con el evento de cierre todavia sin publicar: no cambia nada")
    void aClosureEventNotYetPublishedIsLeftAlone() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservation(account, attempt);
        engineSays(attempt, closed(attempt, false));

        job.run();

        assertUntouched(account, attempt, item);
    }

    @Test
    @DisplayName("Una reserva de menos de 24 h ni se consulta")
    void aYoungReservationIsNotEvenAsked() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        engineSays(attempt, closed(attempt, true));

        job.run();

        verify(engine, never()).statusOf(argThat(ids -> ids.contains(attempt)));
        assertUntouched(account, attempt, item);
    }

    @Test
    @DisplayName("Items RESERVED sin hold y Motor no conoce el intento: se liberan, sin evento de hold")
    void itemsWithoutAHoldOfAnUnknownAttemptAreReleased() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        ageReservation(account, attempt);
        engineSays(attempt, new EngineAttemptStatus(attempt, false, null, null, null, null, null));
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            job.run();

            String line = audit.lines("STALE_RESERVATION_RELEASED").stream().findFirst().orElseThrow();
            assertTrue(line.contains("not_found"), line);
        }

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        assertPublished(account, before, Map.of());
    }

    @Test
    @DisplayName("Si el hold se resolvio entre la consulta y el lock, no hace nada")
    void aHoldResolvedAfterTheQueryIsNotTouched() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservation(account, attempt);
        when(engine.statusOf(any())).thenAnswer(call -> {
            // Motor's own abort arrives while the job waits for the engine.
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
            return Map.of(attempt, closed(attempt, true));
        });

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            job.run();

            assertTrue(audit.lines("STALE_RESERVATION_RELEASED").isEmpty());
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals("CHALLENGE_ABORTED", holdReleaseReason(account, attempt));
    }

    @Test
    @DisplayName("Tras liberar, un CHALLENGE_COMPLETED del intento se liquida igual (#588): el desaprobado pierde la vida")
    void aClosureAfterTheReleaseIsSettledLate() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservation(account, attempt);
        engineSays(attempt, closed(attempt, true));
        job.run();
        assertEquals("STALE_RESERVATION", holdReleaseReason(account, attempt));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        // The detail of the late closure is in LateClosureAfterStaleReleaseMySqlIntegrationTest.
        assertEquals(1, outboxEventTypes(account).getOrDefault("LIQUIDATION_APPLIED", 0));
        assertEquals(0, outboxEventTypes(account).getOrDefault("LIQUIDATION_REJECTED", 0));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals("RELEASED", holdStatus(account, attempt), "the hold is never reopened");
    }

    @Test
    @DisplayName("La ventana se reparte entre organizaciones: una con más reservas viejas no deja afuera a la otra")
    void theWindowIsSharedBetweenOrganizations() throws Exception {
        Fixture first = account(INITIAL_LIVES);
        Fixture second = account(INITIAL_LIVES);
        Fixture other = account(INITIAL_LIVES);
        String firstAttempt = UUID.randomUUID().toString();
        String secondAttempt = UUID.randomUUID().toString();
        String otherAttempt = UUID.randomUUID().toString();
        reserve(first, firstAttempt).andExpect(status().isCreated());
        reserve(second, secondAttempt).andExpect(status().isCreated());
        reserve(other, otherAttempt).andExpect(status().isCreated());
        // The two of this organization are older than the one of the other.
        ageReservationBy(first, firstAttempt, 50);
        ageReservationBy(second, secondAttempt, 40);
        ageReservationBy(other, otherAttempt, 30);
        jdbcTemplate.update("UPDATE student_accounts SET organization_id = ? WHERE id = ?",
                TestOrganizations.OTHER, other.id().toString());
        List<List<String>> asked = new ArrayList<>();
        when(engine.statusOf(any())).thenAnswer(call -> {
            List<String> attempts = call.getArgument(0);
            asked.add(List.copyOf(attempts));
            return attempts.stream().collect(Collectors.toMap(id -> id, id -> closed(id, true)));
        });

        // Like the scheduler: the job runs with no organization open on the thread.
        try (OrganizationContext.Scope ignored = OrganizationContext.withoutOrganization()) {
            job.run();
        }

        assertEquals("RELEASED", holdStatus(first, firstAttempt), "the oldest of its organization");
        assertEquals("RELEASED", holdStatus(other, otherAttempt), "the other organization gets its turn");
        assertEquals("PENDING", holdStatus(second, secondAttempt), "waits for the next run");
        assertEquals(2, asked.size(), "one call to the engine per organization");
        assertTrue(asked.stream().noneMatch(attempts -> attempts.contains(secondAttempt)));
    }

    @Test
    @DisplayName("Con la JVM en otra zona, el hold y los items de 22 h no se consultan (no llegan a 24 h)")
    void reservationsYoungerThanTheCutAreNotAskedInAnotherTimeZone() throws Exception {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"));
        try {
            String withHold = reserveAgedHoldAndItems(22);
            String itemsOnly = reserveAgedItemsOnly(22);
            engineSays(withHold, closed(withHold, true));

            job.run();

            verify(engine, never()).statusOf(argThat(ids -> ids.contains(withHold) || ids.contains(itemsOnly)));
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    @DisplayName("Con la JVM en otra zona, el hold y los items de 26 h se consultan juntos")
    void reservationsOlderThanTheCutAreAskedTogetherInAnotherTimeZone() throws Exception {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"));
        try {
            String withHold = reserveAgedHoldAndItems(26);
            String itemsOnly = reserveAgedItemsOnly(26);
            List<String> asked = new ArrayList<>();
            when(engine.statusOf(any())).thenAnswer(call -> {
                asked.addAll(call.<java.util.Collection<String>>getArgument(0));
                return Map.of();
            });

            job.run();

            assertTrue(asked.contains(withHold), "el hold de 26 h");
            assertTrue(asked.contains(itemsOnly), "los items de 26 h");
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    private String reserveAgedHoldAndItems(int hours) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        ageReservationBy(account, attempt, hours);
        ageTransitionsBy(account, attempt, hours);
        return attempt;
    }

    private String reserveAgedItemsOnly(int hours) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        ageTransitionsBy(account, attempt, hours);
        return attempt;
    }

    /** Moves the RESERVED transitions of the attempt the given hours back. */
    private void ageTransitionsBy(Fixture account, String attempt, int hours) {
        jdbcTemplate.update("UPDATE inventory_item_transitions SET created_datetime = "
                + "created_datetime - INTERVAL ? HOUR WHERE account_id = ? AND challenge_id = ? "
                + "AND transition_type = 'RESERVED'", hours, account.id().toString(), attempt);
    }

    /** Moves the reservation the given hours back. */
    private void ageReservationBy(Fixture account, String attempt, int hours) {
        jdbcTemplate.update("UPDATE life_holds SET created_datetime = created_datetime - INTERVAL ? HOUR "
                + "WHERE account_id = ? AND challenge_id = ?", hours, account.id().toString(), attempt);
    }
}
