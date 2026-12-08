package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.RevisionConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.StaleRevisionException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalOfReversalNotAllowedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Per flow, what each exception that a closure can throw must become: a
 * reason of Motor if it is a business failure, or null if it is technical
 * (it is rethrown, retried and sent to the DLT). A business exception that
 * is not translated would end in the DLT with no answer to Motor.
 */
@SuppressWarnings("PMD.CommentSize")
class LiquidationRejectionReasonsCoverageTest {

    private static final UUID ID = UUID.randomUUID();
    private static final String ATT = "att-1";

    /** An exception and the reason it must be translated to, null if technical. */
    private record Expected(RuntimeException exception, String reason) {
    }

    private static Expected expect(RuntimeException exception, String reason) {
        return new Expected(exception, reason);
    }

    // Collects every mismatch so one failure names all the exceptions.
    private static void assertFlow(Function<RuntimeException, String> flow, List<Expected> cases) {
        List<String> mismatches = new ArrayList<>();
        for (Expected expected : cases) {
            String actual = flow.apply(expected.exception());
            if (!Objects.equals(actual, expected.reason())) {
                mismatches.add(expected.exception().getClass().getSimpleName() + " -> " + actual
                        + " (expected " + expected.reason() + ")");
            }
        }
        assertThat(mismatches).as("exceptions translated to the wrong reason").isEmpty();
    }

    // The same technical failures can come out of any flow.
    private static List<Expected> technicalFailures() {
        return List.of(
                expect(new LifeParametersUnavailableException(), null),
                expect(new IllegalStateException("broken invariant"), null),
                expect(new InvalidLedgerAmountException("amount"), null),
                expect(new InvalidLivesLedgerEntryException("entry"), null));
    }

    private static List<Expected> accountFailures() {
        return List.of(
                expect(new AccountNotFoundException(ID), "ACCOUNT_NOT_FOUND"),
                expect(new AccountInactiveException(ID), "ACCOUNT_INACTIVE"));
    }

    // Why an exception has no reason of Motor: it is a technical failure, or a
    // business one that no closure, reversal or rectification can throw.
    private static final String HTTP_ONLY = "answered over HTTP by GlobalExceptionHandler; a closure never throws it";
    private static final String HOLD_COMMAND = "coin holds flow: answered to Market, not to Motor";
    private static final String COIN_COMMAND = "coins command of Market or a person: answered with its own rejection";
    private static final String BROKEN_DATA = "data of Accounting itself is broken: retried, then the DLT";
    private static final String TRANSPORT = "messaging infrastructure: retried, then the DLT";
    private static final String LIFE_FLOW = "life holds or purchases flow, which a closure does not run";
    private static final String COURSES_FLOW = "account lifecycle events of Courses, not a closure";
    private static final String INVENTORY_FLOW = "inventory flow of Market or Roadmap, not a closure";

    // Every exception of the exceptions package that has no reason, each with its why.
    // A new exception fails the discovery test until it is translated or listed here.
    private static final Map<String, String> UNTRANSLATED = Map.ofEntries(
            Map.entry("AccountAccessDeniedException", HTTP_ONLY),
            Map.entry("AccountArchivedException", COURSES_FLOW),
            Map.entry("AccountEnrollmentConflictException", COURSES_FLOW),
            Map.entry("AccountNotYetProvisionedException", HTTP_ONLY),
            Map.entry("AccountReservationsRemainException", "a deactivation checks it: not part of a closure"),
            Map.entry("AccountResourceUnavailableException", COURSES_FLOW),
            Map.entry("AnalyticReadBusyException",
                    "an analytic read over HTTP found no place: a 503, never a closure"),
            Map.entry("BlankIdentifierException", HTTP_ONLY),
            Map.entry("CohortArchiveIncompleteException", COURSES_FLOW),
            Map.entry("InvalidAccountLifecycleEventException", COURSES_FLOW),
            Map.entry("InvalidLifeParameterResponseException", "Courses answered PAR-12 badly: technical, retried"),
            Map.entry("InvalidRankingPageQueryException", HTTP_ONLY),
            Map.entry("LifeParametersUnavailableException", "no PAR-12 from Courses: technical, retried"),
            Map.entry("InvalidAuditTrailQueryException", HTTP_ONLY),
            Map.entry("InvalidRetentionParameterException", "audit retention job, not a closure"),
            Map.entry("HoldAlreadyExistsException", HOLD_COMMAND),
            Map.entry("HoldCommandRejectedException", HOLD_COMMAND),
            Map.entry("HoldExpiredException", HOLD_COMMAND),
            Map.entry("HoldNotFoundException", HOLD_COMMAND),
            Map.entry("HoldSyncRejectionException", HOLD_COMMAND),
            Map.entry("InsufficientBalanceException", HOLD_COMMAND),
            Map.entry("InvalidAmountException", HOLD_COMMAND),
            Map.entry("InvalidHoldExpirationException", HOLD_COMMAND),
            Map.entry("InvalidHoldOrderTypeException", HOLD_COMMAND),
            Map.entry("InvalidHoldStateException", HOLD_COMMAND),
            Map.entry("InvalidHoldTtlException", HOLD_COMMAND),
            Map.entry("MalformedCollectiveChargeException", HOLD_COMMAND),
            Map.entry("MalformedHoldCommandException", HOLD_COMMAND),
            Map.entry("UnprocessableHoldEnvelopeException", HOLD_COMMAND),
            Map.entry("ChestAttemptConflictException", COIN_COMMAND),
            Map.entry("ChestCoinPrizeWithoutPurchaseException", COIN_COMMAND),
            Map.entry("ChestRewardRejectedException", COIN_COMMAND),
            Map.entry("CoinGrantRejectedException", COIN_COMMAND),
            Map.entry("CoinReversalRejectedException", COIN_COMMAND),
            Map.entry("PurchaseRefundRejectedException", COIN_COMMAND),
            Map.entry("HistoryAccessDeniedException", HTTP_ONLY),
            Map.entry("InvalidCoinsReconciliationRequestException", HTTP_ONLY),
            Map.entry("InvalidHistoryQueryException", HTTP_ONLY),
            Map.entry("InvalidLedgerAmountException", BROKEN_DATA),
            Map.entry("InvalidReversalReasonException", "the reader refuses a bad reason before the database"),
            Map.entry("LedgerEntryNotFoundException",
                    "in the reversal of an attempt the ids come from the same locked query"),
            Map.entry("NegativeBalanceDebitException", COIN_COMMAND),
            Map.entry("ReversalOfReversalNotAllowedException", "the entries of an attempt are never reversals"),
            Map.entry("GatewayCallException", "a call to another service failed: technical, retried"),
            Map.entry("InvalidInventoryQueryException", HTTP_ONLY),
            Map.entry("InventoryAccessDeniedException", HTTP_ONLY),
            Map.entry("ItemNotAvailableException", INVENTORY_FLOW),
            Map.entry("OrderItemMismatchException", INVENTORY_FLOW),
            Map.entry("OrderRevokedException", INVENTORY_FLOW),
            Map.entry("InsufficientLivesException", LIFE_FLOW),
            Map.entry("LifeHoldAlreadyExistsException", LIFE_FLOW),
            Map.entry("InvalidLivePurchaseException", LIFE_FLOW),
            Map.entry("InvalidLivesHistoryQueryException", HTTP_ONLY),
            Map.entry("InvalidLivesLedgerEntryException", BROKEN_DATA),
            Map.entry("InvalidLivesReconciliationRequestException", HTTP_ONLY),
            Map.entry("LivesAlreadyInitializedException", COURSES_FLOW),
            Map.entry("BusinessException", "base of the HTTP business errors"),
            Map.entry("CommandRejectedException", "base of the rejections of a command"),
            Map.entry("HandlerDisabledException", "command of Accounting with its handler off: DLT, not Motor"),
            Map.entry("TypeRetiredException", "command of a retired feature: DLT, compensated by hand"),
            Map.entry("EventPublicationException", TRANSPORT),
            Map.entry("MalformedInboundEventException", TRANSPORT),
            Map.entry("RejectedInboundEventException", TRANSPORT),
            Map.entry("UnroutableEventException", TRANSPORT));

    private static Set<String> translatedExceptions() {
        Set<String> names = new TreeSet<>();
        Stream.of(liquidationCases(), abortCases(), reversalCases(), adjustmentCases())
                .flatMap(List::stream)
                .filter(expected -> expected.reason() != null)
                .forEach(expected -> names.add(expected.exception().getClass().getSimpleName()));
        return names;
    }

    @Test
    @DisplayName("Toda excepción del servicio tiene un motivo o una razón de por qué no lo tiene")
    void everyExceptionIsTranslatedOrListedAsUntranslated() {
        JavaClasses imported = new ClassFileImporter()
                .importPackages("ar.edu.utn.frc.tup.p4.exceptions");
        Set<String> discovered = new TreeSet<>();
        for (JavaClass type : imported) {
            if (type.isTopLevelClass() && type.isAssignableTo(RuntimeException.class)) {
                discovered.add(type.getSimpleName());
            }
        }
        Set<String> translated = translatedExceptions();

        Set<String> withoutAnswer = new TreeSet<>(discovered);
        withoutAnswer.removeAll(translated);
        withoutAnswer.removeAll(UNTRANSLATED.keySet());
        assertThat(withoutAnswer)
                .as("new exceptions: translate them in LiquidationRejectionReasons (and list them in a flow"
                        + " above) or add them to UNTRANSLATED with their reason")
                .isEmpty();

        Set<String> stale = new TreeSet<>(UNTRANSLATED.keySet());
        stale.removeAll(discovered);
        assertThat(stale).as("listed as untranslated but not in the exceptions package").isEmpty();

        Set<String> both = new TreeSet<>(translated);
        both.retainAll(UNTRANSLATED.keySet());
        assertThat(both).as("translated in a flow and also listed as untranslated").isEmpty();

        assertThat(translated).as("translated but not in the exceptions package").isSubsetOf(discovered);
    }

    private static List<Expected> liquidationCases() {
        List<Expected> cases = new ArrayList<>(accountFailures());
        cases.addAll(technicalFailures());
        cases.add(expect(new AttemptAlreadySettledException(ID, ATT), "ATTEMPT_ALREADY_SETTLED"));
        cases.add(expect(new AttemptAlreadyAbortedException(ID, ATT), "ATTEMPT_ALREADY_ABORTED"));
        cases.add(expect(new ChallengeCreditAlreadyAppliedException(ID, ATT), "ATTEMPT_ALREADY_SETTLED"));
        cases.add(expect(new InvalidChallengeCreditAmountException("amount"), "INVALID_COINS_AWARDED"));
        cases.add(expect(new LifeHoldInvalidStateException(ID, LifeHoldStatus.RELEASED),
                "LIFE_HOLD_INVALID_STATE"));
        cases.add(expect(new LifeHoldNotFoundException(ID, ATT), "LIFE_HOLD_NOT_FOUND"));

        return cases;
    }

    @Test
    @DisplayName("Liquidación: cada excepción listada da su motivo (o null si es técnica)")
    void liquidationTranslatesTheListedFailures() {
        assertFlow(LiquidationRejectionReasons::forLiquidation, liquidationCases());
    }

    private static List<Expected> abortCases() {
        List<Expected> cases = new ArrayList<>(accountFailures());
        cases.addAll(technicalFailures());
        cases.add(expect(new AttemptAlreadySettledException(ID, ATT), "ATTEMPT_ALREADY_SETTLED"));
        cases.add(expect(new AttemptAlreadyAbortedException(ID, ATT), "ATTEMPT_ALREADY_ABORTED"));
        // The hold is read before it is released, so these cannot happen in an abort.
        cases.add(expect(new LifeHoldInvalidStateException(ID, LifeHoldStatus.RELEASED), null));
        cases.add(expect(new LifeHoldNotFoundException(ID, ATT), null));

        return cases;
    }

    @Test
    @DisplayName("Anulación: solo la cuenta y un cierre previo son de negocio")
    void abortTranslatesTheListedFailures() {
        assertFlow(LiquidationRejectionReasons::forAbort, abortCases());
    }

    private static List<Expected> reversalCases() {
        List<Expected> cases = new ArrayList<>(accountFailures());
        cases.addAll(technicalFailures());
        cases.add(expect(new AttemptNotSettledException(ID, ATT), "ATTEMPT_NOT_SETTLED"));
        cases.add(expect(new AttemptAlreadyReversedException(ID, ATT), "ATTEMPT_ALREADY_REVERSED"));
        cases.add(expect(new DuplicateReversalException(ID), "ATTEMPT_ALREADY_REVERSED"));
        cases.add(expect(new ReversalDataMismatchException(ID, ATT, "resources.coins"),
                "REVERSAL_DATA_MISMATCH"));
        cases.add(expect(new ExpectedAmountMismatchException(BigDecimal.ONE, BigDecimal.TEN),
                "REVERSAL_DATA_MISMATCH"));
        cases.add(expect(new NothingToReverseException(ID, ATT), "NOTHING_TO_REVERSE"));
        cases.add(expect(new ReversalBlockedByPendingHoldsException(ID, BigDecimal.ZERO, BigDecimal.ONE),
                "REVERSAL_BLOCKED_BY_PENDING_HOLDS"));
        cases.add(expect(new LivesReversalBlockedByPendingHoldsException(ID, 0, 1),
                "REVERSAL_BLOCKED_BY_PENDING_HOLDS"));
        cases.add(expect(new UnauthorizedReversalActorException("actor"), "UNAUTHORIZED_ACTOR"));
        // The reader refuses a blank or long reason before the database, and the
        // attempt entries are never reversals: these two cannot come from a closure.
        cases.add(expect(new InvalidReversalReasonException("reason"), null));
        cases.add(expect(new ReversalOfReversalNotAllowedException(ID), null));

        return cases;
    }

    @Test
    @DisplayName("Reversión: cada excepción listada da su motivo (o null si es técnica)")
    void reversalTranslatesTheListedFailures() {
        assertFlow(LiquidationRejectionReasons::forReversal, reversalCases());
    }

    private static List<Expected> adjustmentCases() {
        List<Expected> cases = new ArrayList<>(accountFailures());
        cases.addAll(technicalFailures());
        cases.add(expect(new AttemptNotSettledException(ID, ATT), "ATTEMPT_NOT_SETTLED"));
        cases.add(expect(new AttemptAlreadyReversedException(ID, ATT), "ATTEMPT_ALREADY_REVERSED"));
        cases.add(expect(new AdjustmentBlockedByPendingHoldsException(ID, BigDecimal.ZERO, BigDecimal.ONE),
                "ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS"));
        cases.add(expect(new LivesAdjustmentBlockedByPendingHoldsException(ID, 0, 1),
                "ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS"));
        cases.add(expect(new NoLifeToTakeException(ID), "NO_LIFE_TO_TAKE"));
        cases.add(expect(new RevisionConflictException(ID, ATT, 2), "REVISION_CONFLICT"));
        cases.add(expect(new StaleRevisionException(ID, ATT, 1, 2), "STALE_REVISION"));

        return cases;
    }

    @Test
    @DisplayName("Rectificación: cada excepción listada da su motivo (o null si es técnica)")
    void adjustmentTranslatesTheListedFailures() {
        assertFlow(LiquidationRejectionReasons::forAdjustment, adjustmentCases());
    }
}
