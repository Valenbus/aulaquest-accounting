package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end verification of the per-attempt authoritative life outcome against MySQL 8:
 * atomic persistence with settlement, rectification and reversal, outbound Kafka payloads
 * ({@code LIQUIDATION_APPLIED}, {@code LIQUIDATION_ADJUSTED}, {@code LIQUIDATION_REVERSED}),
 * internal reconciliation read endpoint, rollback safety, idempotency, audit triggers,
 * and historical reconstruction vs {@code UNKNOWN}.
 */
@TestPropertySource(properties = "app.challenges.rectification.enabled=true")
class ChallengeLifeOutcomeMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static String lifeOutcomeRoute(Fixture account, String attempt) {
        return "/api/accounting/courses/" + account.course()
                + "/accounts/" + account.student()
                + "/challenges/" + attempt + "/life-outcome";
    }

    private ResultActions getLifeOutcomeAsService(Fixture account, String attempt) throws Exception {
        return getLifeOutcomeAsService(account, attempt, TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private ResultActions getLifeOutcomeAsService(Fixture account, String attempt, String organizationId)
            throws Exception {
        return mvc.perform(get(lifeOutcomeRoute(account, attempt))
                .header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-engine")
                .header("X-Organization-Id", organizationId)
                .header("X-Service-Scopes", "MS,accounting.account.read"));
    }

    @Test
    void disapproveWithoutHoldPersistsConfirmedZeroOutcomeWithNoLedgerEntry() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        String payload = """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "NORMAL", "content_type": "PRACTICAL",
                 "resources": {"coins": 0, "add_live": false, "subtract_live": false, "active_item": []},
                 "result": {"status": "DISAPPROVE"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);

        assertEquals(0, ledgerRows("lives_ledgers", account), "zero delta without hold writes no ledger row");
        assertEquals(0, holdCount(account), "life_at_stake=false creates no life hold");

        JsonNode applied = outboxPayload(account, "LIQUIDATION_APPLIED");
        assertAll(
                () -> assertEquals(eventId, applied.get("correlation_id").asText()),
                () -> assertEquals(attempt, applied.get("attempt_id").asText()),
                () -> assertEquals(0, applied.get("life_delta").asInt()),
                () -> assertEquals(0, applied.get("net_life_delta").asInt()),
                () -> assertEquals("NO_LIFE_AT_STAKE", applied.get("life_reason").asText()),
                () -> assertEquals(0, applied.get("result_revision").asInt()),
                () -> assertEquals(1, applied.get("outcome_version").asInt()),
                () -> assertEquals("SETTLED", applied.get("settlement_status").asText()));

        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.student_id").value(account.student()))
                .andExpect(jsonPath("$.course_id").value(account.course()))
                .andExpect(jsonPath("$.attempt_id").value(attempt))
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.closure_type").value("COMPLETED"))
                .andExpect(jsonPath("$.reversed").value(false))
                .andExpect(jsonPath("$.outcome_version").value(1))
                .andExpect(jsonPath("$.result_revision").value(0))
                .andExpect(jsonPath("$.correlation_id").value(eventId))
                .andExpect(jsonPath("$.initial_correlation_id").value(eventId))
                .andExpect(jsonPath("$.initial_life_delta").value(0))
                .andExpect(jsonPath("$.initial_life_reason").value("NO_LIFE_AT_STAKE"))
                .andExpect(jsonPath("$.last_life_delta").value(0))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("NO_LIFE_AT_STAKE"));
    }

    @Test
    void shieldAbsorptionAndLifeDeductionPublishAndExposeAuthoritativeOutcomes() throws Exception {
        Fixture shieldedAccount = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(shieldedAccount, SHIELD, ABSORB_FAILURE);
        String shieldedAttempt = UUID.randomUUID().toString();
        reserve(shieldedAccount, shieldedAttempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, shieldedAccount,
                completed(shieldedAccount, shieldedAttempt, "DISAPPROVE", "0", shield));

        JsonNode shieldedApplied = outboxPayload(shieldedAccount, "LIQUIDATION_APPLIED");
        assertAll(
                () -> assertEquals(0, shieldedApplied.get("life_delta").asInt()),
                () -> assertEquals(0, shieldedApplied.get("net_life_delta").asInt()),
                () -> assertEquals("SHIELD_APPLIED", shieldedApplied.get("life_reason").asText()),
                () -> assertEquals("SETTLED", shieldedApplied.get("settlement_status").asText()),
                () -> assertEquals(1, shieldedApplied.get("outcome_version").asInt()));

        getLifeOutcomeAsService(shieldedAccount, shieldedAttempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("SHIELD_APPLIED"));

        Fixture deductedAccount = account(INITIAL_LIVES);
        String deductedAttempt = UUID.randomUUID().toString();
        reserve(deductedAccount, deductedAttempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, deductedAccount,
                completed(deductedAccount, deductedAttempt, "DISAPPROVE", "0", null));

        JsonNode deductedApplied = outboxPayload(deductedAccount, "LIQUIDATION_APPLIED");
        assertAll(
                () -> assertEquals(-1, deductedApplied.get("life_delta").asInt()),
                () -> assertEquals(-1, deductedApplied.get("net_life_delta").asInt()),
                () -> assertEquals("LIFE_DEDUCTED", deductedApplied.get("life_reason").asText()),
                () -> assertEquals("SETTLED", deductedApplied.get("settlement_status").asText()),
                () -> assertEquals(1, deductedApplied.get("outcome_version").asInt()));

        getLifeOutcomeAsService(deductedAccount, deductedAttempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.initial_life_delta").value(-1))
                .andExpect(jsonPath("$.net_life_delta").value(-1))
                .andExpect(jsonPath("$.life_reason").value("LIFE_DEDUCTED"));
    }

    @Test
    void recoveryChallengeCoversRecoveredAtMaximumAndFailed() throws Exception {
        Fixture recoveredAccount = account(INITIAL_LIVES - 1);
        String recoveredAttempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, recoveredAccount,
                completedRecovery(recoveredAccount, recoveredAttempt, "APPROVED"));

        JsonNode recoveredApplied = outboxPayload(recoveredAccount, "LIQUIDATION_APPLIED");
        assertEquals(1, recoveredApplied.get("life_delta").asInt());
        assertEquals(1, recoveredApplied.get("net_life_delta").asInt());
        assertEquals("LIFE_RECOVERED", recoveredApplied.get("life_reason").asText());

        Fixture atMaxAccount = account(INITIAL_LIVES);
        String atMaxAttempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, atMaxAccount,
                completedRecovery(atMaxAccount, atMaxAttempt, "APPROVED"));

        JsonNode atMaxApplied = outboxPayload(atMaxAccount, "LIQUIDATION_APPLIED");
        assertEquals(0, atMaxApplied.get("life_delta").asInt());
        assertEquals(0, atMaxApplied.get("net_life_delta").asInt());
        assertEquals("RECOVERY_AT_MAXIMUM", atMaxApplied.get("life_reason").asText());

        getLifeOutcomeAsService(atMaxAccount, atMaxAttempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("RECOVERY_AT_MAXIMUM"));

        Fixture failedAccount = account(INITIAL_LIVES - 1);
        String failedAttempt = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, failedAccount,
                completedRecovery(failedAccount, failedAttempt, "DISAPPROVE"));

        JsonNode failedApplied = outboxPayload(failedAccount, "LIQUIDATION_APPLIED");
        assertEquals(0, failedApplied.get("life_delta").asInt());
        assertEquals(0, failedApplied.get("net_life_delta").asInt());
        assertEquals("RECOVERY_FAILED", failedApplied.get("life_reason").asText());
    }

    @Test
    void challengeAbortedPersistsAbortedSettlementStatusAndZeroDelta() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        JsonNode applied = outboxPayload(account, "LIQUIDATION_APPLIED");
        assertAll(
                () -> assertEquals(0, applied.get("life_delta").asInt()),
                () -> assertEquals(0, applied.get("net_life_delta").asInt()),
                () -> assertEquals("CHALLENGE_ABORTED", applied.get("life_reason").asText()),
                () -> assertEquals("ABORTED", applied.get("settlement_status").asText()),
                () -> assertEquals(1, applied.get("outcome_version").asInt()));

        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("ABORTED"))
                .andExpect(jsonPath("$.closure_type").value("ABORTED"))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("CHALLENGE_ABORTED"));
    }

    @Test
    void rollbackLeavesAttemptNotSettledAndRetryPersistsSingleVersionWithIdempotentRedelivery() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        reserve(account, attempt, true).andExpect(status().isCreated());

        // While the hold is still PENDING, the reconciliation read endpoint must report NOT_SETTLED, never 0.
        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("NOT_SETTLED"))
                .andExpect(jsonPath("$.net_life_delta").doesNotExist());

        doThrow(new IllegalStateException("simulated failure during coins credit"))
                .when(coinsCreditSpy).applyChallengeCredit(any(), any(), any(), any());

        String raw = """
                {"event_id": "%s", "event_type": "CHALLENGE_COMPLETED", "event_version": 1,
                 "timestamp": "2026-09-28T12:00:00Z", "producer": "%s", "payload": %s}
                """.formatted(eventId, MOTOR, completed(account, attempt, "APPROVED", "25.00", null));

        try {
            assertThrows(RuntimeException.class,
                    () -> dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw,
                            TestOrganizations.TEST_ORGANIZATION_ID));
        } finally {
            reset(coinsCreditSpy);
        }

        assertFalse(isRegistered(eventId));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM challenge_life_outcomes WHERE account_id = ? AND challenge_id = ?",
                Integer.class, account.id().toString(), attempt));

        // Retry succeeds
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);
        assertTrue(isRegistered(eventId));

        // Duplicate delivery is ignored and does not bump outcome_version
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);

        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.outcome_version").value(1))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("APPROVED_NO_LIFE_CHANGE"));
    }

    @Test
    void rectificationUpdatesVersionAndNetDeltaWhilePreservingInitialOutcomeAndAuditTrail() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String initialEventId = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null), initialEventId);

        String rectEventId = UUID.randomUUID().toString();
        String rectPayload = """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "content_type": "PRACTICAL", "result_revision": 2, "status": "APPROVED", "target_coins": 40.00,
                 "target_experience": 80, "experience_delta": 10, "previous_status": "DISAPPROVE",
                 "performed_by_user_id": "%s", "reason": "grade corrected by the professor"}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, CORRECTING_PROFESSOR);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account, rectPayload, rectEventId);

        JsonNode adjusted = outboxPayload(account, "LIQUIDATION_ADJUSTED");
        assertAll(
                () -> assertEquals(rectEventId, adjusted.get("correlation_id").asText()),
                () -> assertEquals(2, adjusted.get("result_revision").asInt()),
                () -> assertEquals(1, adjusted.get("life_delta").asInt()),
                () -> assertEquals(0, adjusted.get("net_life_delta").asInt()),
                () -> assertEquals("APPROVED_NO_LIFE_CHANGE", adjusted.get("life_reason").asText()),
                () -> assertEquals(2, adjusted.get("outcome_version").asInt()),
                () -> assertEquals("RECTIFIED", adjusted.get("settlement_status").asText()));

        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("RECTIFIED"))
                .andExpect(jsonPath("$.outcome_version").value(2))
                .andExpect(jsonPath("$.result_revision").value(2))
                .andExpect(jsonPath("$.initial_correlation_id").value(initialEventId))
                .andExpect(jsonPath("$.correlation_id").value(rectEventId))
                .andExpect(jsonPath("$.initial_life_delta").value(-1))
                .andExpect(jsonPath("$.initial_life_reason").value("LIFE_DEDUCTED"))
                .andExpect(jsonPath("$.last_life_delta").value(1))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("APPROVED_NO_LIFE_CHANGE"));

        // Resend same revision with a different event_id to verify domain idempotency does not bump outcome_version
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account, rectPayload,
                UUID.randomUUID().toString());

        getLifeOutcomeAsService(account, attempt)
                .andExpect(jsonPath("$.outcome_version").value(2))
                .andExpect(jsonPath("$.result_revision").value(2))
                .andExpect(jsonPath("$.correlation_id").value(rectEventId));

        List<Integer> versions = jdbcTemplate.queryForList(
                "SELECT outcome_version FROM challenge_life_outcomes_audit WHERE account_id = ? AND challenge_id = ? ORDER BY version",
                Integer.class, account.id().toString(), attempt);
        assertEquals(List.of(1, 2), versions);

        String reversalEventId = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account,
                reversalOf(completed(account, attempt, "DISAPPROVE", "0", null)), reversalEventId);
        JsonNode reversed = outboxPayload(account, "LIQUIDATION_REVERSED");
        assertEquals(reversalEventId, reversed.get("correlation_id").asText());
        assertEquals(2, reversed.get("result_revision").asInt());
        assertEquals(3, reversed.get("outcome_version").asInt());
        getLifeOutcomeAsService(account, attempt)
                .andExpect(jsonPath("$.settlement_status").value("REVERSED"))
                .andExpect(jsonPath("$.correlation_id").value(reversalEventId))
                .andExpect(jsonPath("$.result_revision").value(2))
                .andExpect(jsonPath("$.outcome_version").value(3));
    }

    @Test
    void reversalRecordsEffectiveIncrementalAndCumulativeLifeDeltaIncludingMaxCapAndRecoveryAtMaximum()
            throws Exception {
        // 1. Reversal of LIFE_DEDUCTED (-1) when below maxLives -> life_delta = +1, net_life_delta = 0
        Fixture belowMax = account(INITIAL_LIVES);
        String attemptBelowMax = UUID.randomUUID().toString();
        reserve(belowMax, attemptBelowMax, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, belowMax,
                completed(belowMax, attemptBelowMax, "DISAPPROVE", "0", null));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, belowMax,
                reversalOf(completed(belowMax, attemptBelowMax, "DISAPPROVE", "0", null)));

        JsonNode reversedBelowMax = outboxPayload(belowMax, "LIQUIDATION_REVERSED");
        assertAll(
                () -> assertEquals(1, reversedBelowMax.get("life_delta").asInt()),
                () -> assertEquals(0, reversedBelowMax.get("net_life_delta").asInt()),
                () -> assertEquals("REVERSED", reversedBelowMax.get("life_reason").asText()),
                () -> assertEquals(0, reversedBelowMax.get("result_revision").asInt()),
                () -> assertEquals(2, reversedBelowMax.get("outcome_version").asInt()),
                () -> assertEquals("REVERSED", reversedBelowMax.get("settlement_status").asText()));

        getLifeOutcomeAsService(belowMax, attemptBelowMax)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("REVERSED"))
                .andExpect(jsonPath("$.reversed").value(true))
                .andExpect(jsonPath("$.initial_life_delta").value(-1))
                .andExpect(jsonPath("$.last_life_delta").value(1))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("REVERSED"));

        // 2. Reversal of LIFE_DEDUCTED (-1) when account already recovered to maxLives -> life_delta = 0, net_life_delta = -1
        Fixture atMax = account(INITIAL_LIVES);
        String attemptAtMax = UUID.randomUUID().toString();
        reserve(atMax, attemptAtMax, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, atMax,
                completed(atMax, attemptAtMax, "DISAPPROVE", "0", null));
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = ? WHERE id = ?",
                INITIAL_LIVES, atMax.id().toString());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, atMax,
                reversalOf(completed(atMax, attemptAtMax, "DISAPPROVE", "0", null)));

        JsonNode reversedAtMax = outboxPayload(atMax, "LIQUIDATION_REVERSED");
        assertAll(
                () -> assertEquals(0, reversedAtMax.get("life_delta").asInt()),
                () -> assertEquals(-1, reversedAtMax.get("net_life_delta").asInt()),
                () -> assertEquals("REVERSED_AT_MAXIMUM", reversedAtMax.get("life_reason").asText()),
                () -> assertEquals("REVERSED", reversedAtMax.get("settlement_status").asText()));

        // 3. Reversal of RECOVERY_AT_MAXIMUM (0): the recovery won no life, so there is nothing to
        // reverse (#478). The student keeps the lives and Motor gets NOTHING_TO_REVERSE.
        Fixture recAtMax = account(INITIAL_LIVES);
        String attemptRecAtMax = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, recAtMax,
                completedRecovery(recAtMax, attemptRecAtMax, "APPROVED"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, recAtMax,
                reversalOf(completedRecovery(recAtMax, attemptRecAtMax, "APPROVED")));

        JsonNode rejectedRecAtMax = outboxPayload(recAtMax, "LIQUIDATION_REVERSAL_REJECTED");
        assertAll(
                () -> assertEquals("NOTHING_TO_REVERSE", rejectedRecAtMax.get("reason").asText()),
                () -> assertEquals(INITIAL_LIVES, intColumn(recAtMax, "current_lives")),
                () -> assertEquals(0, ledgerRows("lives_ledgers", recAtMax)));
    }

    // #479: an approved attempt with its life at stake is rectified to disapproved, with no shield and the
    // student at 0 lives. The entry is worth 0 but the loss counts, so the reason is LIFE_DEDUCTED with
    // life_delta 0, never NO_LIFE_AT_STAKE.
    @Test
    void aRectificationToDisapprovedAtZeroLivesIsALifeDeductedWorthZero() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "25.00", null));
        // Fixture only: the student lost every life elsewhere after the closure.
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 0 WHERE id = ?", account.id().toString());
        int lostBefore = intColumn(account, "total_lives_lost");

        String rectEventId = UUID.randomUUID().toString();
        String rectPayload = """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "content_type": "PRACTICAL", "result_revision": 2, "status": "DISAPPROVE", "target_coins": 0,
                 "target_experience": 0, "experience_delta": -50, "previous_status": "APPROVED",
                 "performed_by_user_id": "%s", "reason": "grade corrected by the professor"}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, CORRECTING_PROFESSOR);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account, rectPayload, rectEventId);

        JsonNode adjusted = outboxPayload(account, "LIQUIDATION_ADJUSTED");
        assertAll(
                () -> assertEquals(0, adjusted.get("life_delta").asInt()),
                () -> assertEquals(0, adjusted.get("net_life_delta").asInt()),
                () -> assertEquals("LIFE_DEDUCTED", adjusted.get("life_reason").asText()),
                () -> assertEquals(0, intColumn(account, "current_lives")),
                () -> assertEquals(lostBefore + 1, intColumn(account, "total_lives_lost"),
                        "the loss counts for the ranking"));

        getLifeOutcomeAsService(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("RECTIFIED"))
                .andExpect(jsonPath("$.initial_life_reason").value("APPROVED_NO_LIFE_CHANGE"))
                .andExpect(jsonPath("$.last_life_delta").value(0))
                .andExpect(jsonPath("$.net_life_delta").value(0))
                .andExpect(jsonPath("$.life_reason").value("LIFE_DEDUCTED"));
    }

    @Test
    void historicalAttemptsDistinguishVerifiableEvidenceFromAmbiguousUnknownAndEnforceOrgIsolation()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);

        // Case A: Historical attempt with COMMITTED hold + CHALLENGE_DEDUCT(-1) but no challenge_life_outcomes row
        String verifiableAttempt = UUID.randomUUID().toString();
        reserve(account, verifiableAttempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, verifiableAttempt, "DISAPPROVE", "0", null));
        jdbcTemplate.update("DELETE FROM challenge_life_outcomes WHERE account_id = ? AND challenge_id = ?",
                account.id().toString(), verifiableAttempt);

        getLifeOutcomeAsService(account, verifiableAttempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.net_life_delta").value(-1))
                .andExpect(jsonPath("$.life_reason").value("LIFE_DEDUCTED"))
                .andExpect(jsonPath("$.outcome_version").value(1));

        // Case B: Historical attempt with DISAPPROVE without hold and no challenge_life_outcomes row -> UNKNOWN (not 0)
        String ambiguousAttempt = UUID.randomUUID().toString();
        reserve(account, ambiguousAttempt, false).andExpect(status().isCreated());
        String payload = """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "NORMAL", "content_type": "PRACTICAL",
                 "resources": {"coins": 0, "add_live": false, "subtract_live": false, "active_item": []},
                 "result": {"status": "DISAPPROVE"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, ambiguousAttempt);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload);
        jdbcTemplate.update("DELETE FROM challenge_life_outcomes WHERE account_id = ? AND challenge_id = ?",
                account.id().toString(), ambiguousAttempt);

        getLifeOutcomeAsService(account, ambiguousAttempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("UNKNOWN"))
                .andExpect(jsonPath("$.net_life_delta").doesNotExist())
                .andExpect(jsonPath("$.life_reason").doesNotExist());

        // Case C: Cross-organization request is rejected with 404 ACCOUNT_NOT_FOUND
        getLifeOutcomeAsService(account, verifiableAttempt, "99999999-9999-9999-9999-999999999999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }
}
