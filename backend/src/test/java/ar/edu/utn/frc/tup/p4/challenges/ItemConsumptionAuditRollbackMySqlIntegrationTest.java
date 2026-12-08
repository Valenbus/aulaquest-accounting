package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;
import org.mockito.stubbing.Answer;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The audit lines of the item resolution leave with the commit of the attempt: if the settlement
 * fails after the items were resolved, the lines are not written, and the retry writes each one once.
 * <p>With {@code recordNow} the unit tests would still pass, since they run without a transaction.
 * This one runs the real flow against MySQL, so it tells {@code record} from {@code recordNow}.
 */
class ItemConsumptionAuditRollbackMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String CONSUMED = "ITEM_CONSUMED";
    private static final String NOT_RESERVED = "ACTIVE_ITEM_NOT_RESERVED";

    @Test
    void aFailureAfterTheItemResolutionLeavesNoConsumptionLineAndTheRetryLeavesOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        UUID foreign = UUID.randomUUID();
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        // Motor lists the reserved item and, by mistake, an id that was never reserved.
        String payload = completed(account, attempt, "APPROVED", "50.00", item)
                .replace("\"" + item + "\"", "\"" + item + "\", \"" + foreign + "\"");
        doAnswer(doItAndThenFail()).when(inventorySpy)
                .resolveReservedItemsForChallenge(any(), any(), any(), any(), any());

        List<String> consumedAfterFailure;
        List<String> notReservedAfterFailure;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED",
                    MOTOR, account, payload, eventId));
            consumedAfterFailure = audit.lines(CONSUMED);
            notReservedAfterFailure = audit.lines(NOT_RESERVED);
        }

        // The failing step did its real work first (the item was consumed), so a line written with
        // recordNow would be here. With record it was dropped with the rollback.
        assertAll(
                () -> assertTrue(consumedAfterFailure.isEmpty(), "ITEM_CONSUMED must roll back"),
                () -> assertTrue(notReservedAfterFailure.isEmpty(), "ACTIVE_ITEM_NOT_RESERVED must roll back"),
                () -> assertEquals("RESERVED", itemStatus(item)));

        reset(inventorySpy);
        List<String> consumed;
        List<String> notReserved;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
            consumed = audit.lines(CONSUMED);
            notReserved = audit.lines(NOT_RESERVED);
        }

        assertAll(
                () -> assertEquals(1, consumed.size(), "the retry leaves one ITEM_CONSUMED"),
                () -> assertEquals(1, notReserved.size(), "the retry leaves one ACTIVE_ITEM_NOT_RESERVED"),
                () -> assertEquals("CONSUMED", itemStatus(item)));
    }

    /** The collaborator does its real work and then fails, so its own writes have to roll back as well. */
    private static Answer<Object> doItAndThenFail() {
        return invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("forced failure");
        };
    }
}
