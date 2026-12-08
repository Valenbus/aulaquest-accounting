package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.services.challenges.EngineAttemptStatusClient;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationReleaseJob;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A closure of Motor that arrives after the stale reservation job released the
 * reservation of the attempt (#588): a technical failure sent it to the DLT and it
 * was reprocessed past the margin of the job. It is settled anyway, with the
 * decisions of the issue: the coins of an approval are credited; a disapproval takes
 * a free life, or writes an entry of zero and counts the loss; a shield the attempt
 * had reserved and Motor listed saves the life if it still has a charge; a listed
 * item spends a charge if it still has one. The hold stays RELEASED.
 */
// Same properties as StaleReservationReleaseMySqlIntegrationTest, so both share one Spring context.
@TestPropertySource(properties = {"app.challenges.stale-reservations.enabled=true",
        "app.challenges.stale-reservations.max-per-run=2",
        "app.challenges.stale-reservations.max-pages-per-run=1"})
class LateClosureAfterStaleReleaseMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    // Past the 48 h closed-margin of application.properties (#589), so a closed attempt is released.
    private static final Instant LONG_AGO = Instant.now().minusSeconds(50L * 3600);

    @MockitoBean
    private EngineAttemptStatusClient engine;

    @Autowired
    private StaleReservationReleaseJob job;

    /** Ages the reservation of the attempt past 24 h and lets the job release it, as Motor closed it. */
    private void releaseAsStale(Fixture account, String attempt) {
        jdbcTemplate.update("UPDATE life_holds SET created_datetime = created_datetime - INTERVAL 30 HOUR "
                + "WHERE account_id = ? AND challenge_id = ?", account.id().toString(), attempt);
        jdbcTemplate.update("UPDATE inventory_item_transitions SET created_datetime = "
                + "created_datetime - INTERVAL 30 HOUR WHERE account_id = ? AND challenge_id = ? "
                + "AND transition_type = 'RESERVED'", account.id().toString(), attempt);
        when(engine.statusOf(any())).thenAnswer(call -> Map.of(attempt,
                new EngineAttemptStatus(attempt, true, "COMPLETED", true, null, LONG_AGO, true)));
        job.run();
        assertEquals("STALE_RESERVATION", holdReleaseReason(account, attempt));
        assertEquals(0, settlementRows(account, attempt), "the release is not a closure");
    }

    /** The LIQUIDATION_APPLIED of one attempt. */
    private JsonNode appliedPayload(Fixture account, String attempt) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE "
                + "aggregate_type = 'CHALLENGE' AND event_type = 'LIQUIDATION_APPLIED' AND aggregate_id = ? "
                + "AND partition_key = ?", String.class, attempt, account.partitionKey());
        assertEquals(1, payloads.size(), "LIQUIDATION_APPLIED of attempt " + attempt);
        return mapper.readTree(payloads.get(0));
    }

    private int lateDeducts(Fixture account, String attempt, int quantity) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ? "
                + "AND source_reference_id = ? AND movement_type = 'CHALLENGE_DEDUCT' AND quantity = ?",
                Integer.class, account.id().toString(), attempt, quantity);
    }

    private int resolvedRows(UUID item, String attempt, boolean spent) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ? "
                + "AND challenge_id = ? AND transition_type = 'RESOLVED' AND charge_spent = ?", Integer.class,
                item.toString(), attempt, spent);
    }

    @Test
    @DisplayName("Aprobado tardio: acredita las monedas, gasta la carga del boost listado y el hold queda liberado")
    void aLateApprovalCreditsTheCoinsAndSpendsTheListedBoost() throws Exception {
        Fixture account = account(INITIAL_LIVES, "0.00");
        UUID boost = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        assertEquals("EQUIPPED", itemStatus(boost));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "APPROVED", "40", boost));

            assertEquals(1, audit.lines("LATE_CLOSURE_AFTER_STALE_RELEASE").size());
        }

        JsonNode applied = appliedPayload(account, attempt);
        assertAll(
                () -> assertBalance(account, "40.00"),
                () -> assertEquals("RELEASED", holdStatus(account, attempt), "a terminal hold is never reopened"),
                () -> assertEquals("STALE_RESERVATION", holdReleaseReason(account, attempt)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(1, remainingUses(boost), "the listed boost spent one charge"),
                () -> assertEquals("EQUIPPED", itemStatus(boost), "it goes on in its row"),
                () -> assertEquals(1, resolvedRows(boost, attempt, true)),
                () -> assertEquals(1, settlementRows(account, attempt)),
                () -> assertEquals(0, applied.path("life_delta").asInt()),
                () -> assertEquals("APPROVED_NO_LIFE_CHANGE", applied.path("life_reason").asText()));
    }

    @Test
    @DisplayName("Desaprobado tardio sin escudo: toma una vida libre con CHALLENGE_DEDUCT de -1")
    void aLateDisapprovalTakesAFreeLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        Map<String, Integer> before = outboxEventTypes(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        JsonNode applied = appliedPayload(account, attempt);
        assertAll(
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "reserved_lives")),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertEquals(1, lateDeducts(account, attempt, -1)),
                () -> assertEquals("RELEASED", holdStatus(account, attempt)),
                () -> assertEquals(-1, applied.path("life_delta").asInt()),
                () -> assertEquals("LIFE_DEDUCTED", applied.path("life_reason").asText()),
                () -> assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1)));
    }

    @Test
    @DisplayName("Desaprobado tardio con 0 vidas: asiento de 0 y la perdida cuenta igual")
    void aLateDisapprovalAtZeroLivesCountsTheLoss() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        // Meanwhile the student lost the rest of the lives in other attempts.
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        JsonNode applied = appliedPayload(account, attempt);
        assertAll(
                () -> assertEquals(0, intColumn(account, "current_lives"), "never below zero"),
                () -> assertEquals(1, intColumn(account, "total_lives_lost"), "the loss counts for the ranking"),
                () -> assertEquals(1, lateDeducts(account, attempt, 0)),
                () -> assertEquals(0, applied.path("life_delta").asInt()),
                () -> assertEquals("LIFE_DEDUCTED", applied.path("life_reason").asText()));
    }

    @Test
    @DisplayName("Desaprobado tardio con todas las vidas reservadas por otro intento: asiento de 0, la reserva sigue cubierta")
    void aLateDisapprovalNeverUncoversAnotherReservation() throws Exception {
        Fixture account = account(1);
        String late = UUID.randomUUID().toString();
        reserve(account, late).andExpect(status().isCreated());
        releaseAsStale(account, late);
        String playing = UUID.randomUUID().toString();
        reserve(account, playing).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, late, "DISAPPROVE", "0", null));

        assertAll(
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertEquals(1, intColumn(account, "reserved_lives"), "the other attempt keeps its life"),
                () -> assertEquals("PENDING", holdStatus(account, playing)),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertEquals(1, lateDeducts(account, late, 0)),
                () -> assertEquals(0, appliedPayload(account, late).path("life_delta").asInt()));
    }

    @Test
    @DisplayName("Desaprobado tardio con escudo listado y con carga: gasta la carga y conserva la vida")
    void aLateDisapprovalWithTheReservedShieldKeepsTheLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, TWO_CHARGE_ITEM, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield));

        JsonNode applied = appliedPayload(account, attempt);
        assertAll(
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost")),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertEquals("EQUIPPED", itemStatus(shield)),
                () -> assertEquals(1, resolvedRows(shield, attempt, true)),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT")),
                () -> assertEquals("SHIELD_APPLIED", applied.path("life_reason").asText()));
    }

    @Test
    @DisplayName("Escudo reservado por otro intento: el cierre tardio igual gasta su ultima carga y lo saca de esa reserva")
    void aShieldReservedByAnotherAttemptIsSpentToo() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String late = UUID.randomUUID().toString();
        reserve(account, late).andExpect(status().isCreated());
        releaseAsStale(account, late);
        String playing = UUID.randomUUID().toString();
        reserve(account, playing).andExpect(status().isCreated());
        assertEquals(playing, reservedChallengeId(shield));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, late, "DISAPPROVE", "0", shield));

        assertAll(
                () -> assertEquals("CONSUMED", itemStatus(shield)),
                () -> assertEquals(0, remainingUses(shield)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"), "the shield saved the life"),
                () -> assertEquals("SHIELD_APPLIED", appliedPayload(account, late).path("life_reason").asText()),
                () -> assertEquals(1, outboxEventTypes(account).getOrDefault("ITEM_CONSUMED", 0)));

        // The attempt that held the shield closes later: the shield is gone, so it loses the life
        // even if Motor lists it. Decision 2 of #588, the surprise the runbook warns about.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, playing, "DISAPPROVE", "0", shield));

        assertAll(
                () -> assertEquals("COMMITTED", holdStatus(account, playing)),
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "reserved_lives")),
                () -> assertEquals("LIFE_DEDUCTED", appliedPayload(account, playing).path("life_reason").asText()),
                () -> assertEquals(0, resolvedRows(shield, playing, true), "the shield spent no charge of its own"));
    }

    @Test
    @DisplayName("Aprobado tardio con escudo listado: el escudo no se gasta y queda resuelto para una rectificacion")
    void aLateApprovalKeepsTheListedShield() throws Exception {
        Fixture account = account(INITIAL_LIVES, "0.00");
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "APPROVED", "40", shield));

            assertEquals(1, audit.lines("SHIELD_KEPT_ATTEMPT_APPROVED").size());
        }

        assertAll(
                () -> assertBalance(account, "40.00"),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertEquals("EQUIPPED", itemStatus(shield)),
                () -> assertEquals(1, resolvedRows(shield, attempt, false),
                        "resolved without a charge, so a rectification finds it"));
    }

    @Test
    @DisplayName("Item listado y revocado mientras tanto: no se gasta, no deja fila y queda auditado")
    void aRevokedItemIsNotSpent() throws Exception {
        Fixture account = account(INITIAL_LIVES, "0.00");
        UUID boost = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        jdbcTemplate.update("UPDATE inventory_items SET status = 'REVOKED', equipped_row = NULL WHERE id = ?",
                boost.toString());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "APPROVED", "40", boost));

            assertEquals(1, audit.lines("LATE_CLOSURE_ITEM_NOT_SPENT").size());
        }

        assertAll(
                () -> assertBalance(account, "40.00"),
                () -> assertEquals("REVOKED", itemStatus(boost)),
                () -> assertEquals(1, remainingUses(boost)),
                () -> assertEquals(0, resolvedRows(boost, attempt, false) + resolvedRows(boost, attempt, true)));
    }

    @Test
    @DisplayName("Boost por tiempo listado: nunca gasta cargas y queda resuelto sin carga")
    void aTimeBasedBoostSpendsNoCharge() throws Exception {
        Fixture account = account(INITIAL_LIVES, "0.00");
        UUID boost = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        // A boost credited by time (#447): no charges, a duration and an end in the future.
        jdbcTemplate.update("UPDATE inventory_items SET max_charges = NULL, remaining_uses = NULL, "
                + "duration_minutes = 60, expires_datetime = ? WHERE id = ?",
                Timestamp.from(Instant.now().plusSeconds(3600)), boost.toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40", boost));

        assertAll(
                () -> assertEquals("EQUIPPED", itemStatus(boost)),
                () -> assertEquals(1, resolvedRows(boost, attempt, false)),
                () -> assertEquals(0, resolvedRows(boost, attempt, true)));
    }

    @Test
    @DisplayName("Revertir un desaprobado tardio que asento 0 no devuelve vida pero si la perdida")
    void aReversalOfAZeroLateDeductGivesBackOnlyTheLoss() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        assertEquals(1, lateDeducts(account, attempt, 0));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        JsonNode reversed = jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE "
                        + "event_type = 'LIQUIDATION_REVERSED' AND partition_key = ?", String.class,
                        account.partitionKey()).stream().findFirst().map(this::readTree).orElseThrow();
        assertAll(
                () -> assertEquals(0, intColumn(account, "current_lives"), "the entry of zero gives back no life"),
                () -> assertEquals(0, intColumn(account, "total_lives_lost"), "the loss is forgotten"),
                () -> assertEquals("REVERSED_AT_FLOOR", reversed.path("life_reason").asText()));
    }

    @Test
    @DisplayName("Revertir un desaprobado tardio que gasto el escudo devuelve la carga")
    void aReversalOfALateShieldGivesTheChargeBack() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        String closure = completed(account, attempt, "DISAPPROVE", "0", shield);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        assertEquals("CONSUMED", itemStatus(shield));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        assertAll(
                () -> assertEquals(1, outboxEventTypes(account).getOrDefault("LIQUIDATION_REVERSED", 0)),
                () -> assertEquals("AVAILABLE", itemStatus(shield)),
                () -> assertEquals(1, remainingUses(shield)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")));
    }

    private JsonNode readTree(String json) {
        try {
            return mapper.readTree(json);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("Escudo listado que ya se gasto en otro intento: no se gasta, queda auditado y la vida se pierde")
    void aShieldSpentMeanwhileDoesNotSaveTheLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String late = UUID.randomUUID().toString();
        reserve(account, late).andExpect(status().isCreated());
        releaseAsStale(account, late);
        String other = UUID.randomUUID().toString();
        reserve(account, other).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, other, "DISAPPROVE", "0", shield));
        assertEquals("CONSUMED", itemStatus(shield));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, late, "DISAPPROVE", "0", shield));

            String line = audit.lines("LATE_CLOSURE_ITEM_NOT_SPENT").stream().findFirst().orElseThrow();
            assertTrue(line.contains(shield.toString()), line);
        }

        assertAll(
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(1, lateDeducts(account, late, -1)),
                () -> assertEquals("LIFE_DEDUCTED", appliedPayload(account, late).path("life_reason").asText()));
    }

    @Test
    @DisplayName("Una reversion despues del desaprobado tardio devuelve la vida y la perdida")
    void aReversalAfterALateDisapprovalGivesTheLifeBack() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));

        assertAll(
                () -> assertEquals(1, outboxEventTypes(account).getOrDefault("LIQUIDATION_REVERSED", 0)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost")));
    }

    @Test
    @DisplayName("Una rectificacion a aprobado despues del desaprobado tardio devuelve la vida")
    void aRectificationAfterALateDisapprovalGivesTheLifeBack() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, attempt, 1, "APPROVED", "0"));

        assertAll(
                () -> assertEquals(1, outboxEventTypes(account).getOrDefault("LIQUIDATION_ADJUSTED", 0)),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_CREDIT")));
    }

    @Test
    @DisplayName("Un segundo reproceso del cierre tardio lo rechaza challenge_settlements")
    void aSecondLateClosureIsRejectedAsSettled() throws Exception {
        Fixture account = account(INITIAL_LIVES, "0.00");
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        releaseAsStale(account, attempt);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40", null));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40", null));

        assertAll(
                () -> assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt)),
                () -> assertBalance(account, "40.00"));
    }
}
