package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Las lineas de auditoria de la vida perdida (LIFE_CHALLENGE_DEDUCTED) y de la vida
 * recuperada (LIFE_RECOVERY_CREDITED) por el camino real de la liquidacion: Motor reserva
 * por HTTP y cierra el intento por challenges.events, contra MySQL. Las escribe el
 * orquestador, con el producer de Motor como actor y el eventId, igual que el resto de las
 * lineas de la misma liquidacion. Salen con el commit del intento: si la liquidacion falla
 * despues, no queda ninguna.
 */
class LivesAuditSettlementMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String LIFE_DEDUCTED = "LIFE_CHALLENGE_DEDUCTED";
    private static final String RECOVERY_CREDITED = "LIFE_RECOVERY_CREDITED";

    // ---- vida perdida ------------------------------------------------------------------------

    @Test
    void aFailedAttemptLeavesExactlyOneLifeDeductedLineWithMotorAsActor() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String lifeHoldId = jdbcTemplate.queryForObject("SELECT id FROM life_holds WHERE account_id = ?"
                + " AND challenge_id = ?", String.class, account.id().toString(), attempt);
        String eventId = UUID.randomUUID().toString();

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", null), eventId);
            lines = audit.lines(LIFE_DEDUCTED);
        }

        assertEquals(1, lines.size(), "una linea por vida perdida");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertAll(
                () -> assertEquals("SERVICE", fields.get("actorType")),
                () -> assertEquals(MOTOR, fields.get("actor"), "el producer del evento, como el resto de la liquidacion"),
                () -> assertEquals(account.id().toString(), fields.get("accountId")),
                () -> assertEquals(attempt, fields.get("reference"), "el attempt id de Motor"),
                () -> assertEquals("SUCCESS", fields.get("result")),
                () -> assertEquals(eventId, fields.get("eventId"), "se une con el evento de Motor"),
                () -> assertEquals(lifeHoldId, fields.get("lifeHoldId")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT")));
    }

    @Test
    void aFailureAfterTheLifeIsTakenLeavesNoLifeDeductedLine() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        // Los items se resuelven despues de la vida: hace su trabajo real y falla.
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("fallo despues de resolver la vida");
        }).when(inventorySpy).resolveReservedItemsForChallenge(any(), any(), any(), any(), any());

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR,
                    account, completed(account, attempt, "DISAPPROVE", "0", null), eventId));
            lines = audit.lines(LIFE_DEDUCTED);
        }

        assertAll(
                () -> assertTrue(lines.isEmpty(), "sin linea: la liquidacion se revirtio"),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"), "ni asiento"),
                () -> assertEquals("PENDING", holdStatus(account, attempt), "el hold sigue reservado"),
                () -> assertFalse(isRegistered(eventId), "el reintento de Kafka no se descarta"));
    }

    @Test
    void aShieldThatAbsorbsTheFailureLeavesNoLifeDeductedLine() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", shield));
            lines = audit.lines(LIFE_DEDUCTED);
        }

        assertAll(
                () -> assertTrue(lines.isEmpty(), "el escudo conservo la vida: no hay vida perdida"),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT")));
    }

    // ---- vida recuperada ---------------------------------------------------------------------

    @Test
    void anApprovedRecoveryLeavesExactlyOneRecoveryLineWithMotorAsActor() {
        Fixture account = account(0);
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completedRecovery(account, attempt, "APPROVED"), eventId);
            lines = audit.lines(RECOVERY_CREDITED);
        }

        assertEquals(1, lines.size(), "una linea por vida recuperada");
        String entryId = jdbcTemplate.queryForObject("SELECT id FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_RECOVERY_CREDIT'", String.class, account.id().toString());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertAll(
                () -> assertEquals("SERVICE", fields.get("actorType")),
                () -> assertEquals(MOTOR, fields.get("actor")),
                () -> assertEquals(account.id().toString(), fields.get("accountId")),
                () -> assertEquals(attempt, fields.get("reference"), "el attempt id de Motor"),
                () -> assertEquals(eventId, fields.get("eventId")),
                () -> assertEquals(entryId, fields.get("entryId"), "el asiento real"),
                () -> assertEquals("1", fields.get("livesAfter")));
    }

    @Test
    void aRolledBackRecoveryLeavesNoRecoveryLine() {
        Fixture account = account(0);
        String eventId = trackEvent(UUID.randomUUID().toString());

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            // La liquidacion se une a esta transaccion: acredita y audita, y despues falla el llamador.
            assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
                deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                        completedRecovery(account, UUID.randomUUID().toString(), "APPROVED"), eventId);
                throw new IllegalStateException("fallo despues de la recuperacion");
            }));
            lines = audit.lines(RECOVERY_CREDITED);
        }

        assertAll(
                () -> assertTrue(lines.isEmpty(), "sin linea: la recuperacion se revirtio"),
                () -> assertEquals(0, intColumn(account, "current_lives"), "sin la vida"),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT")));
    }
}
