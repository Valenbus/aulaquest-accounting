package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import java.math.BigDecimal;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.RevisionConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.StaleRevisionException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Motor keeps the reason of a rejection in a VARCHAR(64): a longer one
 * would not fit there.
 */
class LiquidationRejectionReasonsLengthTest {

    /** Longest reason that Motor can store. */
    private static final int MOTOR_REASON_LENGTH = 64;

    @Test
    @DisplayName("Todo motivo de LIQUIDATION_REJECTED mide 64 caracteres o menos")
    void everyReasonFitsInMotorsColumn() {
        UUID id = UUID.randomUUID();
        List<RuntimeException> mapped = List.of(
                new LifeHoldNotFoundException(id), new LifeHoldInvalidStateException(id, LifeHoldStatus.RELEASED),
                new AccountNotFoundException(id), new AccountInactiveException(id),
                new InvalidChallengeCreditAmountException("amount"),
                new ChallengeCreditAlreadyAppliedException(id, "att-1"),
                new AttemptAlreadySettledException(id, "att-1"),
                new AttemptAlreadyAbortedException(id, "att-1"));

        List<String> reasons = mapped.stream().map(LiquidationRejectionReasons::forLiquidation).toList();

        assertThat(reasons).doesNotContainNull().hasSameSizeAs(mapped);
        // INVALID_PAYLOAD is published by ChallengeResolutionServiceImpl, not mapped from an exception.
        assertThat(reasons).allSatisfy(reason -> assertThat(reason.length()).isLessThanOrEqualTo(MOTOR_REASON_LENGTH));
        assertThat(ChallengeClosureTransactions.INVALID_PAYLOAD_REASON.length())
                .isLessThanOrEqualTo(MOTOR_REASON_LENGTH);
        // Also published by the service, for a closure that ran out of retries.
        assertThat(ChallengeClosureTransactions.TECHNICAL_FAILURE_REASON.length())
                .isLessThanOrEqualTo(MOTOR_REASON_LENGTH);
    }

    @Test
    @DisplayName("Una anulación se rechaza por la cuenta o por un cierre previo, y el motivo dice cómo terminó")
    void anAbortIsRejectedForTheAccountOrForAPreviousClosure() {
        UUID id = UUID.randomUUID();

        assertThat(LiquidationRejectionReasons.forAbort(new AccountNotFoundException(id)))
                .isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(LiquidationRejectionReasons.forAbort(new AccountInactiveException(id)))
                .isEqualTo("ACCOUNT_INACTIVE");
        assertThat(LiquidationRejectionReasons.forAbort(new AttemptAlreadySettledException(id, "att-1")))
                .isEqualTo("ATTEMPT_ALREADY_SETTLED");
        assertThat(LiquidationRejectionReasons.forAbort(new AttemptAlreadyAbortedException(id, "att-1")))
                .isEqualTo("ATTEMPT_ALREADY_ABORTED");
        // The other reasons belong to a liquidation: in an abort they are a technical failure.
        assertThat(LiquidationRejectionReasons.forAbort(
                new LifeHoldInvalidStateException(id, LifeHoldStatus.RELEASED))).isNull();
        assertThat(LiquidationRejectionReasons.forAbort(new InvalidChallengeCreditAmountException("amount")))
                .isNull();
        assertThat(LiquidationRejectionReasons.forAbort(new ChallengeCreditAlreadyAppliedException(id, "att-1")))
                .isNull();
    }

    @Test
    @DisplayName("Un cierre de un intento ya anulado se rechaza con ATTEMPT_ALREADY_ABORTED")
    void aClosureOfAnAbortedAttemptIsRejectedAsAlreadyAborted() {
        assertThat(LiquidationRejectionReasons.forLiquidation(
                new AttemptAlreadyAbortedException(UUID.randomUUID(), "att-1"))).isEqualTo("ATTEMPT_ALREADY_ABORTED");
    }

    @Test
    @DisplayName("Los 11 motivos de LIQUIDATION_REVERSAL_REJECTED miden 64 caracteres o menos")
    void everyReasonOfAReversalFitsInMotorsColumn() {
        List<String> reasons = List.of("REVERSAL_BLOCKED_BY_PENDING_HOLDS", "REVERSAL_DATA_MISMATCH",
                "NOTHING_TO_REVERSE", "ATTEMPT_NOT_SETTLED", "ATTEMPT_ALREADY_REVERSED", "REASON_REQUIRED",
                "REASON_TOO_LONG", "UNAUTHORIZED_ACTOR", "ACCOUNT_NOT_FOUND", "ACCOUNT_INACTIVE",
                "TECHNICAL_FAILURE");

        assertThat(reasons).hasSize(11).doesNotHaveDuplicates()
                .allSatisfy(reason -> assertThat(reason.length()).isLessThanOrEqualTo(MOTOR_REASON_LENGTH));
    }

    @Test
    @DisplayName("Cada excepción de negocio de la reversión se traduce a su motivo; las demás son fallos técnicos")
    void eachBusinessExceptionOfAReversalHasItsReason() {
        UUID id = UUID.randomUUID();

        assertThat(LiquidationRejectionReasons.forReversal(new AccountNotFoundException(id)))
                .isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(LiquidationRejectionReasons.forReversal(new AccountInactiveException(id)))
                .isEqualTo("ACCOUNT_INACTIVE");
        assertThat(LiquidationRejectionReasons.forReversal(new AttemptNotSettledException(id, "att-1")))
                .isEqualTo("ATTEMPT_NOT_SETTLED");
        assertThat(LiquidationRejectionReasons.forReversal(new AttemptAlreadyReversedException(id, "att-1")))
                .isEqualTo("ATTEMPT_ALREADY_REVERSED");
        assertThat(LiquidationRejectionReasons.forReversal(new DuplicateReversalException(id)))
                .isEqualTo("ATTEMPT_ALREADY_REVERSED");
        assertThat(LiquidationRejectionReasons.forReversal(new ReversalDataMismatchException(id, "att-1", "coins")))
                .isEqualTo("REVERSAL_DATA_MISMATCH");
        assertThat(LiquidationRejectionReasons.forReversal(
                new ExpectedAmountMismatchException(BigDecimal.ONE, BigDecimal.TEN)))
                .isEqualTo("REVERSAL_DATA_MISMATCH");
        assertThat(LiquidationRejectionReasons.forReversal(new NothingToReverseException(id, "att-1")))
                .isEqualTo("NOTHING_TO_REVERSE");
        assertThat(LiquidationRejectionReasons.forReversal(
                new ReversalBlockedByPendingHoldsException(id, BigDecimal.ZERO, BigDecimal.TEN)))
                .isEqualTo("REVERSAL_BLOCKED_BY_PENDING_HOLDS");
        assertThat(LiquidationRejectionReasons.forReversal(new LivesReversalBlockedByPendingHoldsException(id, 0, 1)))
                .isEqualTo("REVERSAL_BLOCKED_BY_PENDING_HOLDS");
        assertThat(LiquidationRejectionReasons.forReversal(new UnauthorizedReversalActorException("role")))
                .isEqualTo("UNAUTHORIZED_ACTOR");
        // What production emits has to fit the column of Motor, not a list copied here.
        List<RuntimeException> emitted = List.of(new AttemptNotSettledException(id, "att-1"),
                new AttemptAlreadyReversedException(id, "att-1"), new DuplicateReversalException(id),
                new ReversalDataMismatchException(id, "att-1", "resources.coins"),
                new NothingToReverseException(id, "att-1"),
                new ReversalBlockedByPendingHoldsException(id, BigDecimal.ZERO, BigDecimal.TEN),
                new LivesReversalBlockedByPendingHoldsException(id, 0, 1),
                new UnauthorizedReversalActorException("role"), new AccountNotFoundException(id),
                new AccountInactiveException(id));
        assertThat(emitted.stream().map(LiquidationRejectionReasons::forReversal))
                .doesNotContainNull()
                .allSatisfy(reason -> assertThat(reason.length()).isLessThanOrEqualTo(MOTOR_REASON_LENGTH));
        // A technical failure is not caught: the retries and the DLT act.
        assertThat(LiquidationRejectionReasons.forReversal(new IllegalStateException("boom"))).isNull();
        assertThat(LiquidationRejectionReasons.forReversal(new AttemptAlreadySettledException(id, "att-1"))).isNull();
    }
    @Test
    @DisplayName("Los 9 motivos de LIQUIDATION_ADJUSTMENT_REJECTED miden 64 caracteres o menos")
    void everyReasonOfAnAdjustmentFitsInMotorsColumn() {
        List<String> reasons = List.of("ACCOUNT_NOT_FOUND", "ACCOUNT_INACTIVE", "ATTEMPT_NOT_SETTLED",
                "ATTEMPT_ALREADY_REVERSED", "ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS", "NO_LIFE_TO_TAKE",
                "REVISION_CONFLICT", "STALE_REVISION", ChallengeClosureTransactions.INVALID_PAYLOAD_REASON);

        assertThat(reasons).hasSize(9).doesNotHaveDuplicates()
                .allSatisfy(reason -> assertThat(reason.length()).isLessThanOrEqualTo(MOTOR_REASON_LENGTH));
    }

    @Test
    @DisplayName("Cada excepción de negocio de la rectificación se traduce a su motivo; las demás son fallos técnicos")
    void eachBusinessExceptionOfAnAdjustmentHasItsReason() {
        UUID id = UUID.randomUUID();

        assertThat(LiquidationRejectionReasons.forAdjustment(new AccountNotFoundException(id)))
                .isEqualTo("ACCOUNT_NOT_FOUND");
        assertThat(LiquidationRejectionReasons.forAdjustment(new AccountInactiveException(id)))
                .isEqualTo("ACCOUNT_INACTIVE");
        assertThat(LiquidationRejectionReasons.forAdjustment(new AttemptNotSettledException(id, "att-1")))
                .isEqualTo("ATTEMPT_NOT_SETTLED");
        assertThat(LiquidationRejectionReasons.forAdjustment(new AttemptAlreadyReversedException(id, "att-1")))
                .isEqualTo("ATTEMPT_ALREADY_REVERSED");
        assertThat(LiquidationRejectionReasons.forAdjustment(
                new AdjustmentBlockedByPendingHoldsException(id, BigDecimal.ONE, BigDecimal.TEN)))
                .isEqualTo("ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS");
        assertThat(LiquidationRejectionReasons.forAdjustment(
                new LivesAdjustmentBlockedByPendingHoldsException(id, 0, 1)))
                .isEqualTo("ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS");
        assertThat(LiquidationRejectionReasons.forAdjustment(new NoLifeToTakeException(id)))
                .isEqualTo("NO_LIFE_TO_TAKE");
        assertThat(LiquidationRejectionReasons.forAdjustment(new RevisionConflictException(id, "att-1", 2)))
                .isEqualTo("REVISION_CONFLICT");
        assertThat(LiquidationRejectionReasons.forAdjustment(new StaleRevisionException(id, "att-1", 1, 2)))
                .isEqualTo("STALE_REVISION");
        assertThat(LiquidationRejectionReasons.forAdjustment(new IllegalStateException("technical"))).isNull();
        assertThat(LiquidationRejectionReasons.forAdjustment(new NothingToReverseException(id, "att-1"))).isNull();
    }
}
