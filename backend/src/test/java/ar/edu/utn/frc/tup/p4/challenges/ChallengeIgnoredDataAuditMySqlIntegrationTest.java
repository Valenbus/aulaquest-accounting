package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What Motor sends and Accounting does not use is audited, and the settlement ends as it always did: an amount
 * of coins in a disapproved attempt and flags that are not booleans. The lines wait for the commit of the
 * attempt, so these tests go through real transactions.
 */
class ChallengeIgnoredDataAuditMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String ACTION = "CHALLENGE_FLAG_MISMATCH";

    /** A disapproved attempt with 50 coins credits nothing and leaves one line, once the attempt committed. */
    @Test
    void aDisapprovedAttemptWithCoinsCreditsNothingAndAuditsTheIgnoredAmountOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        String balanceBefore = totalBalance(account).toPlainString();

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "50.00", null));
            lines = audit.lines(ACTION);
        }

        assertEquals(1, lines.size(), "one line, written after the commit of the attempt");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("COINS_IGNORED_IN_DISAPPROVE", fields.get("reason"));
        assertEquals("50.00", fields.get("coins"));
        assertEquals(attempt, fields.get("reference"));
        assertEquals(account.id().toString(), fields.get("accountId"));
        assertEquals("SUCCESS", fields.get("result"));
        // Same result as a disapproved attempt without coins.
        assertBalance(account, balanceBefore);
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertEquals("EQUIPPED", itemStatus(item));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    /**
     * An LLM only gives XP: an approved one with an amount, positive or negative, credits nothing, consumes the
     * item and leaves one line with the amount, once the attempt committed.
     */
    @ParameterizedTest(name = "LLM aprobado con coins = {0}")
    @ValueSource(strings = {"50.00", "-5.00"})
    void anApprovedLlmWithCoinsCreditsNothingAndAuditsTheIgnoredAmountOnce(String coins) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completedLlm(account, attempt, "APPROVED", coins, item));
            lines = audit.lines(ACTION);
        }

        assertEquals(1, lines.size(), "one line, written after the commit of the attempt");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("COINS_IGNORED_IN_LLM", fields.get("reason"));
        assertEquals(coins, fields.get("coins"));
        assertEquals(attempt, fields.get("reference"));
        assertEquals("SUCCESS", fields.get("result"));
        assertBalance(account, "0.00");
        assertEquals(0, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
    }

    /** A flag that is not a boolean is read as false: it leaves a line and the attempt is settled the same. */
    @Test
    void aFlagThatIsNotABooleanLeavesALineAndTheAttemptIsSettledTheSame() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        Map<String, Integer> before = outboxEventTypes(account);
        String payload = completed(account, attempt, "APPROVED", "50.00", null)
                .replace("\"add_live\": false", "\"add_live\": \"no\"");

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload);
            lines = audit.lines(ACTION);
        }

        assertEquals(1, lines.size());
        assertEquals("ADD_LIVE_NOT_BOOLEAN", AuditLogCapture.fields(lines.get(0)).get("reason"));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "LIQUIDATION_APPLIED", 1));
    }

    /** An abort reads only the identity: whatever else it carries leaves no line. */
    @Test
    void anAbortDoesNotAuditFlagsOrAmounts() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = aborted(account, attempt).replace("\"challenge_type\": \"NORMAL\",",
                "\"challenge_type\": \"NORMAL\", \"resources\": {\"coins\": 50, \"add_live\": \"x\"},");

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, payload);
            lines = audit.lines(ACTION);
        }

        assertTrue(lines.isEmpty());
        assertEquals("RELEASED", holdStatus(account, attempt));
    }
}
