package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldLookupImpl;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesLedgerLookupImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsLedgerLookupImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryAttemptLookupImpl;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeLifeOutcomeEntity;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeLifeOutcomeRepository;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeSettlementRepository;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link ChallengeLifeOutcomeServiceImpl}: atomic recording of initial settlements,
 * rectifications, reversals, and consistent reads including historical attempts and NOT_SETTLED.
 */
class ChallengeLifeOutcomeServiceImplTest {

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String STUDENT_ID = "stu-1";
    private static final String COURSE_ID = "crs-1";
    private static final String ATTEMPT_ID = "att-1";
    private static final String EVENT_ID = "11111111-1111-1111-1111-111111111111";
    private static final String RECT_EVENT_ID = "22222222-2222-2222-2222-222222222222";
    private static final String REV_EVENT_ID = "33333333-3333-3333-3333-333333333333";
    private static final AccountKey KEY = new AccountKey(STUDENT_ID, COURSE_ID);

    private final ChallengeLifeOutcomeRepository outcomeRepository = mock(ChallengeLifeOutcomeRepository.class);
    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final ChallengeSettlementRepository settlementRepository = mock(ChallengeSettlementRepository.class);
    private final ChallengeResultRevisionRepository revisionRepository = mock(ChallengeResultRevisionRepository.class);
    private final LifeHoldRepository lifeHoldRepository = mock(LifeHoldRepository.class);
    private final LivesLedgerRepository livesLedgerRepository = mock(LivesLedgerRepository.class);
    private final CoinsLedgerRepository coinsLedgerRepository = mock(CoinsLedgerRepository.class);
    private final InventoryItemTransitionRepository itemTransitionRepository =
            mock(InventoryItemTransitionRepository.class);

    private ChallengeLifeOutcomeServiceImpl service;

    @BeforeEach
    void setUp() {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        when(accountAccessService.findByKey(KEY)).thenReturn(account);
        when(outcomeRepository.lockByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());
        when(outcomeRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());
        when(livesLedgerRepository.findAllByAccountAndReference(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(List.of());
        when(coinsLedgerRepository.findMovementTypesByReference(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(List.of());
        when(revisionRepository.findLatest(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());
        when(itemTransitionRepository.findRestoredItemIds(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(List.of());
        when(itemTransitionRepository.findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(List.of());
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());

        service = new ChallengeLifeOutcomeServiceImpl(
                outcomeRepository,
                accountAccessService,
                new HistoricalLifeOutcomeResolver(
                        settlementRepository,
                        revisionRepository,
                        new LifeHoldLookupImpl(lifeHoldRepository),
                        new LivesLedgerLookupImpl(livesLedgerRepository),
                        new CoinsLedgerLookupImpl(coinsLedgerRepository),
                        new InventoryAttemptLookupImpl(mock(InventoryItemRepository.class), itemTransitionRepository)));
    }

    @Test
    @DisplayName("Persists initial settlement with zero delta when no life was at stake")
    void recordsSettledZeroWithoutHold() {
        ChallengeLifeOutcomeSnapshot snapshot = service.recordSettledOutcome(
                ACCOUNT_ID,
                ATTEMPT_ID,
                ChallengeClosureType.COMPLETED,
                0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE,
                EVENT_ID);

        ArgumentCaptor<ChallengeLifeOutcomeEntity> captor = ArgumentCaptor.forClass(ChallengeLifeOutcomeEntity.class);
        verify(outcomeRepository).insert(captor.capture());
        assertEquals(ChallengeLifeSettlementStatus.SETTLED, snapshot.settlementStatus());
        assertEquals(ChallengeClosureType.COMPLETED, snapshot.closureType());
        assertFalse(snapshot.reversed());
        assertEquals(1, snapshot.outcomeVersion());
        assertEquals(0, snapshot.resultRevision());
        assertEquals(0, snapshot.initialLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE, snapshot.initialLifeReason());
        assertEquals(0, snapshot.lastLifeDelta());
        assertEquals(0, snapshot.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE, snapshot.lifeReason());
        assertEquals(EVENT_ID, snapshot.correlationId());
        assertEquals(EVENT_ID, snapshot.initialCorrelationId());
        assertEquals(ACCOUNT_ID, captor.getValue().getAccountId());
    }

    @Test
    @DisplayName("Persists initial settlement for shield, deduction, recovery, recovery at max, and abort")
    void recordsAllInitialSettlementVariants() {
        ChallengeLifeOutcomeSnapshot shield = service.recordSettledOutcome(
                ACCOUNT_ID, "att-shield", ChallengeClosureType.COMPLETED, 0,
                ChallengeLifeOutcomeReason.SHIELD_APPLIED, EVENT_ID);
        assertEquals(0, shield.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.SHIELD_APPLIED, shield.lifeReason());

        ChallengeLifeOutcomeSnapshot deducted = service.recordSettledOutcome(
                ACCOUNT_ID, "att-deduct", ChallengeClosureType.COMPLETED, -1,
                ChallengeLifeOutcomeReason.LIFE_DEDUCTED, EVENT_ID);
        assertEquals(-1, deducted.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, deducted.lifeReason());

        ChallengeLifeOutcomeSnapshot recovered = service.recordSettledOutcome(
                ACCOUNT_ID, "att-rec", ChallengeClosureType.COMPLETED, 1,
                ChallengeLifeOutcomeReason.LIFE_RECOVERED, EVENT_ID);
        assertEquals(1, recovered.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_RECOVERED, recovered.lifeReason());

        ChallengeLifeOutcomeSnapshot recoveryMax = service.recordSettledOutcome(
                ACCOUNT_ID, "att-rec-max", ChallengeClosureType.COMPLETED, 0,
                ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM, EVENT_ID);
        assertEquals(0, recoveryMax.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM, recoveryMax.lifeReason());

        ChallengeLifeOutcomeSnapshot aborted = service.recordSettledOutcome(
                ACCOUNT_ID, "att-abort", ChallengeClosureType.ABORTED, 0,
                ChallengeLifeOutcomeReason.CHALLENGE_ABORTED, EVENT_ID);
        assertEquals(ChallengeLifeSettlementStatus.ABORTED, aborted.settlementStatus());
        assertEquals(0, aborted.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.CHALLENGE_ABORTED, aborted.lifeReason());
    }

    @Test
    @DisplayName("Rectification increments outcome_version, preserves initial audit fields, and updates net_life_delta")
    void rectificationAdvancesVersionAndPreservesInitialAudit() {
        ChallengeLifeOutcomeEntity existing = ChallengeLifeOutcomeEntity.settled(
                ACCOUNT_ID,
                ATTEMPT_ID,
                ChallengeClosureType.COMPLETED,
                -1,
                ChallengeLifeOutcomeReason.LIFE_DEDUCTED,
                EVENT_ID);
        when(outcomeRepository.lockByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(existing));

        ChallengeLifeOutcomeSnapshot rectified = service.recordRectifiedOutcome(
                ACCOUNT_ID,
                ATTEMPT_ID,
                2,
                1,
                ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE,
                RECT_EVENT_ID);

        verify(outcomeRepository).save(existing);
        assertEquals(ChallengeLifeSettlementStatus.RECTIFIED, rectified.settlementStatus());
        assertEquals(2, rectified.outcomeVersion());
        assertEquals(2, rectified.resultRevision());
        assertEquals(-1, rectified.initialLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, rectified.initialLifeReason());
        assertEquals(EVENT_ID, rectified.initialCorrelationId());
        assertEquals(1, rectified.lastLifeDelta());
        assertEquals(0, rectified.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE, rectified.lifeReason());
        assertEquals(RECT_EVENT_ID, rectified.correlationId());
    }

    @Test
    @DisplayName("Reversal capped at maxLives keeps net_life_delta = -1 and reports REVERSED_AT_MAXIMUM")
    void reversalCappedAtMaximumKeepsNetLifeDeltaNegativeOne() {
        ChallengeLifeOutcomeEntity existing = ChallengeLifeOutcomeEntity.settled(
                ACCOUNT_ID,
                ATTEMPT_ID,
                ChallengeClosureType.COMPLETED,
                -1,
                ChallengeLifeOutcomeReason.LIFE_DEDUCTED,
                EVENT_ID);
        when(outcomeRepository.lockByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(existing));

        ChallengeLifeOutcomeSnapshot reversed = service.recordReversedOutcome(
                ACCOUNT_ID,
                ATTEMPT_ID,
                0,
                ChallengeLifeOutcomeReason.REVERSED_AT_MAXIMUM,
                REV_EVENT_ID);

        verify(outcomeRepository).save(existing);
        assertEquals(ChallengeLifeSettlementStatus.REVERSED, reversed.settlementStatus());
        assertTrue(reversed.reversed());
        assertEquals(2, reversed.outcomeVersion());
        assertEquals(0, reversed.resultRevision());
        assertEquals(-1, reversed.initialLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, reversed.initialLifeReason());
        assertEquals(0, reversed.lastLifeDelta());
        assertEquals(-1, reversed.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.REVERSED_AT_MAXIMUM, reversed.lifeReason());
        assertEquals(REV_EVENT_ID, reversed.correlationId());
    }

    @Test
    @DisplayName("Reversal of recovery at maximum debits 1 life and reports net_life_delta = -1")
    void reversalOfRecoveryAtMaximumReportsNetLifeDeltaNegativeOne() {
        ChallengeLifeOutcomeEntity existing = ChallengeLifeOutcomeEntity.settled(
                ACCOUNT_ID,
                ATTEMPT_ID,
                ChallengeClosureType.COMPLETED,
                0,
                ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM,
                EVENT_ID);
        when(outcomeRepository.lockByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(existing));

        ChallengeLifeOutcomeSnapshot reversed = service.recordReversedOutcome(
                ACCOUNT_ID,
                ATTEMPT_ID,
                -1,
                ChallengeLifeOutcomeReason.REVERSED,
                REV_EVENT_ID);

        assertEquals(ChallengeLifeSettlementStatus.REVERSED, reversed.settlementStatus());
        assertTrue(reversed.reversed());
        assertEquals(2, reversed.outcomeVersion());
        assertEquals(0, reversed.initialLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.RECOVERY_AT_MAXIMUM, reversed.initialLifeReason());
        assertEquals(-1, reversed.lastLifeDelta());
        assertEquals(-1, reversed.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.REVERSED, reversed.lifeReason());
    }

    @Test
    @DisplayName("Unsettled attempt with no trace or with PENDING hold returns NOT_SETTLED and null net_life_delta")
    void unsettledAttemptReturnsNotSettled() {
        LifeHoldEntity pendingHold = LifeHoldEntity.open(
                UUID.randomUUID(), ACCOUNT_ID, STUDENT_ID, COURSE_ID, ATTEMPT_ID,
                ChallengeLifeOutcomeEntity.SYSTEM_USER);
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(pendingHold));

        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);

        assertEquals(ChallengeLifeSettlementStatus.NOT_SETTLED, response.settlementStatus());
        assertNull(response.closureType());
        assertFalse(response.reversed());
        assertNull(response.outcomeVersion());
        assertNull(response.resultRevision());
        assertNull(response.netLifeDelta());
        assertNull(response.lifeReason());
    }

    @Test
    @DisplayName("Historical attempt without challenge_life_outcomes row and without hold/ledger returns UNKNOWN")
    void historicalAttemptWithoutHoldOrLedgerReturnsUnknownNeverZero() {
        ChallengeSettlementEntity settlement = ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, EVENT_ID);
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));

        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);

        assertEquals(ChallengeLifeSettlementStatus.UNKNOWN, response.settlementStatus());
        assertEquals(ChallengeClosureType.COMPLETED, response.closureType());
        assertNull(response.outcomeVersion());
        assertEquals(0, response.resultRevision());
        assertNull(response.netLifeDelta());
        assertNull(response.lifeReason());
        assertEquals(EVENT_ID, response.correlationId());
    }

    @Test
    @DisplayName("Historical attempt with verifiable COMMITTED hold and CHALLENGE_DEDUCT(-1) reconstructs -1")
    void historicalAttemptWithVerifiableDeductReconstructsSettled() {
        ChallengeSettlementEntity settlement = ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, EVENT_ID);
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));
        LifeHoldEntity committedHold = LifeHoldEntity.open(
                UUID.randomUUID(), ACCOUNT_ID, STUDENT_ID, COURSE_ID, ATTEMPT_ID,
                ChallengeLifeOutcomeEntity.SYSTEM_USER);
        committedHold.commit(ChallengeLifeOutcomeEntity.SYSTEM_USER);
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(committedHold));
        LivesLedgerEntryEntity deduct = mock(LivesLedgerEntryEntity.class);
        when(deduct.getMovementType()).thenReturn(LifeMovementType.CHALLENGE_DEDUCT);
        when(deduct.getQuantity()).thenReturn(-1);
        when(livesLedgerRepository.findAllByAccountAndReference(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(List.of(deduct));

        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);

        assertEquals(ChallengeLifeSettlementStatus.SETTLED, response.settlementStatus());
        assertEquals(1, response.outcomeVersion());
        assertEquals(0, response.resultRevision());
        assertEquals(-1, response.initialLifeDelta());
        assertEquals(-1, response.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, response.lifeReason());
    }

    @Test
    @DisplayName("Historical attempt with SHIELD_APPLIED hold and spent item transition reconstructs 0")
    void historicalAttemptWithVerifiableShieldReconstructsSettled() {
        ChallengeSettlementEntity settlement = ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, EVENT_ID);
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));
        LifeHoldEntity shieldHold = LifeHoldEntity.open(
                UUID.randomUUID(), ACCOUNT_ID, STUDENT_ID, COURSE_ID, ATTEMPT_ID,
                ChallengeLifeOutcomeEntity.SYSTEM_USER);
        shieldHold.release(LifeHoldReleaseReason.SHIELD_APPLIED, ChallengeLifeOutcomeEntity.SYSTEM_USER);
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(shieldHold));
        when(itemTransitionRepository.findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(List.of(UUID.randomUUID()));

        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);

        assertEquals(ChallengeLifeSettlementStatus.SETTLED, response.settlementStatus());
        assertEquals(0, response.netLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.SHIELD_APPLIED, response.lifeReason());
    }

    @Test
    void reversalOfAmbiguousHistoricalOutcomePreservesLastMotorRevision() {
        ChallengeSettlementEntity settlement = ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, ChallengeType.NORMAL, AttemptStatus.APPROVED, EVENT_ID);
        ChallengeResultRevisionEntity revision = ChallengeResultRevisionEntity.applied(
                ACCOUNT_ID, ATTEMPT_ID, 7, BigDecimal.ZERO, BigDecimal.ZERO,
                AttemptStatus.DISAPPROVE, RECT_EVENT_ID);
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));
        when(revisionRepository.findLatest(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(revision));

        service.ensureBaseline(ACCOUNT_ID, ATTEMPT_ID, EVENT_ID);
        ArgumentCaptor<ChallengeLifeOutcomeEntity> baseline = ArgumentCaptor.forClass(ChallengeLifeOutcomeEntity.class);
        verify(outcomeRepository).insert(baseline.capture());
        when(outcomeRepository.lockByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(baseline.getValue()));
        ChallengeLifeOutcomeSnapshot snapshot = service.recordReversedOutcome(
                ACCOUNT_ID, ATTEMPT_ID, 0, ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE, EVENT_ID);

        assertEquals(ChallengeLifeSettlementStatus.UNKNOWN, snapshot.settlementStatus());
        assertEquals(7, snapshot.resultRevision());
        assertNull(snapshot.outcomeVersion());
        assertNull(snapshot.netLifeDelta());
    }

    @Test
    @DisplayName("Historical attempt with pre-existing revisions or reversals returns UNKNOWN")
    void historicalAttemptWithRevisionsReturnsUnknown() {
        ChallengeSettlementEntity settlement = ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, ChallengeType.NORMAL, AttemptStatus.APPROVED, EVENT_ID);
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));
        ChallengeResultRevisionEntity revision = ChallengeResultRevisionEntity.applied(
                ACCOUNT_ID, ATTEMPT_ID, 2, BigDecimal.ZERO, new BigDecimal("-50.00"),
                AttemptStatus.DISAPPROVE, RECT_EVENT_ID);
        when(revisionRepository.findLatest(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(revision));
        when(coinsLedgerRepository.findMovementTypesByReference(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(List.of(CoinMovementType.CHALLENGE_CREDIT, CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT));

        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);

        assertEquals(ChallengeLifeSettlementStatus.UNKNOWN, response.settlementStatus());
        assertNull(response.netLifeDelta());
        assertNull(response.outcomeVersion());
        assertEquals(2, response.resultRevision());
        assertEquals(RECT_EVENT_ID, response.correlationId());
    }

    @Test
    @DisplayName("Rejects blank or overly long attemptId with INVALID_PARAMETER")
    void rejectsInvalidAttemptId() {
        BusinessException blank = assertThrows(
                BusinessException.class, () -> service.getAttemptLifeOutcome(KEY, "   "));
        assertEquals(ApiErrorCode.INVALID_PARAMETER, blank.getErrorCode());

        BusinessException tooLong = assertThrows(
                BusinessException.class, () -> service.getAttemptLifeOutcome(KEY, "x".repeat(37)));
        assertEquals(ApiErrorCode.INVALID_PARAMETER, tooLong.getErrorCode());
        verify(accountAccessService, never()).findByKey(any());
    }

    // Historical reconstruction: one test per rule and per way a rule must refuse.

    private void closedBy(ChallengeSettlementEntity settlement) {
        when(settlementRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(Optional.of(settlement));
    }

    private void completedAs(ChallengeType type, AttemptStatus verdict) {
        closedBy(ChallengeSettlementEntity.completed(
                UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, type, verdict, EVENT_ID));
    }

    private void abortedClosure() {
        closedBy(ChallengeSettlementEntity.aborted(UUID.randomUUID(), ACCOUNT_ID, ATTEMPT_ID, EVENT_ID));
    }

    private LifeHoldEntity openHold() {
        return LifeHoldEntity.open(UUID.randomUUID(), ACCOUNT_ID, STUDENT_ID, COURSE_ID,
                ATTEMPT_ID, ChallengeLifeOutcomeEntity.SYSTEM_USER);
    }

    private void holdIs(LifeHoldEntity hold) {
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.of(hold));
    }

    private void holdReleasedWith(LifeHoldReleaseReason reason) {
        LifeHoldEntity hold = openHold();
        hold.release(reason, ChallengeLifeOutcomeEntity.SYSTEM_USER);
        holdIs(hold);
    }

    private void holdCommitted() {
        LifeHoldEntity hold = openHold();
        hold.commit(ChallengeLifeOutcomeEntity.SYSTEM_USER);
        holdIs(hold);
    }

    private void holdPending() {
        holdIs(openHold());
    }

    private void noHold() {
        when(lifeHoldRepository.findByAccountAndChallenge(ACCOUNT_ID, ATTEMPT_ID)).thenReturn(Optional.empty());
    }

    private LivesLedgerEntryEntity lifeEntry(LifeMovementType type, int quantity) {
        LivesLedgerEntryEntity entry = mock(LivesLedgerEntryEntity.class);
        when(entry.getMovementType()).thenReturn(type);
        when(entry.getQuantity()).thenReturn(quantity);
        return entry;
    }

    private void lifeEntries(LivesLedgerEntryEntity... entries) {
        when(livesLedgerRepository.findAllByAccountAndReference(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(List.of(entries));
    }

    private void coinEntries(CoinMovementType... types) {
        when(coinsLedgerRepository.findMovementTypesByReference(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(List.of(types));
    }

    private void spentItems(int count) {
        when(itemTransitionRepository.findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(java.util.stream.Stream.generate(UUID::randomUUID).limit(count).toList());
    }

    private void assertReconstructed(ChallengeLifeSettlementStatus status, ChallengeClosureType closure,
                                     int delta, ChallengeLifeOutcomeReason reason) {
        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);
        assertEquals(status, response.settlementStatus());
        assertEquals(closure, response.closureType());
        assertFalse(response.reversed());
        assertEquals(1, response.outcomeVersion());
        assertEquals(0, response.resultRevision());
        assertEquals(delta, response.initialLifeDelta());
        assertEquals(delta, response.netLifeDelta());
        assertEquals(reason, response.lifeReason());
        assertEquals(EVENT_ID, response.correlationId());
    }

    private ChallengeLifeOutcomeResponse assertUnknown(ChallengeClosureType closure) {
        ChallengeLifeOutcomeResponse response = service.getAttemptLifeOutcome(KEY, ATTEMPT_ID);
        assertEquals(ChallengeLifeSettlementStatus.UNKNOWN, response.settlementStatus());
        assertEquals(closure, response.closureType());
        assertNull(response.outcomeVersion());
        assertNull(response.netLifeDelta());
        assertNull(response.lifeReason());
        return response;
    }

    @Test
    @DisplayName("Historical abort with its hold released as CHALLENGE_ABORTED and no ledger entry reconstructs 0")
    void historicalAbortWithReleasedHoldReconstructsAborted() {
        abortedClosure();
        holdReleasedWith(LifeHoldReleaseReason.CHALLENGE_ABORTED);

        assertReconstructed(ChallengeLifeSettlementStatus.ABORTED, ChallengeClosureType.ABORTED, 0,
                ChallengeLifeOutcomeReason.CHALLENGE_ABORTED);
    }

    @Test
    @DisplayName("Historical abort without a hold, with another release reason or with a ledger entry is UNKNOWN")
    void historicalAbortWithoutConclusiveEvidenceIsUnknown() {
        abortedClosure();
        assertUnknown(ChallengeClosureType.ABORTED);

        holdReleasedWith(LifeHoldReleaseReason.SHIELD_APPLIED);
        assertUnknown(ChallengeClosureType.ABORTED);

        holdReleasedWith(LifeHoldReleaseReason.CHALLENGE_ABORTED);
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));
        assertUnknown(ChallengeClosureType.ABORTED);
    }

    @Test
    @DisplayName("Historical NORMAL approval without hold and ledger reconstructs NO_LIFE_AT_STAKE")
    void historicalApprovalWithoutHoldReconstructsNoLifeAtStake() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);

        assertReconstructed(ChallengeLifeSettlementStatus.SETTLED, ChallengeClosureType.COMPLETED, 0,
                ChallengeLifeOutcomeReason.NO_LIFE_AT_STAKE);
    }

    @Test
    @DisplayName("Historical NORMAL approval with its hold released as CHALLENGE_APPROVED reconstructs 0")
    void historicalApprovalWithReleasedHoldReconstructsNoLifeChange() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        holdReleasedWith(LifeHoldReleaseReason.CHALLENGE_APPROVED);

        assertReconstructed(ChallengeLifeSettlementStatus.SETTLED, ChallengeClosureType.COMPLETED, 0,
                ChallengeLifeOutcomeReason.APPROVED_NO_LIFE_CHANGE);
    }

    @Test
    @DisplayName("Historical NORMAL approval with a pending hold, another reason or a ledger entry is UNKNOWN")
    void historicalApprovalWithoutConclusiveEvidenceIsUnknown() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        holdPending();
        assertUnknown(ChallengeClosureType.COMPLETED);

        holdReleasedWith(LifeHoldReleaseReason.SHIELD_APPLIED);
        assertUnknown(ChallengeClosureType.COMPLETED);

        noHold();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));
        assertUnknown(ChallengeClosureType.COMPLETED);
    }

    @Test
    @DisplayName("Historical LIVES approval with one CHALLENGE_RECOVERY_CREDIT of 1 reconstructs +1")
    void historicalRecoveryReconstructsLifeRecovered() {
        completedAs(ChallengeType.LIVES, AttemptStatus.APPROVED);
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1));

        assertReconstructed(ChallengeLifeSettlementStatus.SETTLED, ChallengeClosureType.COMPLETED, 1,
                ChallengeLifeOutcomeReason.LIFE_RECOVERED);
    }

    @Test
    @DisplayName("Historical LIVES approval without that single entry, and any LIVES disapproval, is UNKNOWN")
    void historicalRecoveryWithoutConclusiveEvidenceIsUnknown() {
        completedAs(ChallengeType.LIVES, AttemptStatus.APPROVED);
        assertUnknown(ChallengeClosureType.COMPLETED);

        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 2));
        assertUnknown(ChallengeClosureType.COMPLETED);

        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, 1));
        assertUnknown(ChallengeClosureType.COMPLETED);

        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1),
                lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1));
        assertUnknown(ChallengeClosureType.COMPLETED);

        completedAs(ChallengeType.LIVES, AttemptStatus.DISAPPROVE);
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1));
        assertUnknown(ChallengeClosureType.COMPLETED);
    }

    @Test
    @DisplayName("Historical NORMAL disapproval is UNKNOWN unless the deduct and the committed hold both match")
    void historicalDisapprovalRefusesWhatDoesNotMatch() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdCommitted();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -2));
        assertUnknown(ChallengeClosureType.COMPLETED);

        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, -1));
        assertUnknown(ChallengeClosureType.COMPLETED);

        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1),
                lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));
        assertUnknown(ChallengeClosureType.COMPLETED);

        holdPending();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));
        assertUnknown(ChallengeClosureType.COMPLETED);

        noHold();
        assertUnknown(ChallengeClosureType.COMPLETED);
    }

    @Test
    @DisplayName("Historical NORMAL disapproval with a shield hold and no spent item is UNKNOWN")
    void historicalShieldWithoutSpentItemIsUnknown() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdReleasedWith(LifeHoldReleaseReason.SHIELD_APPLIED);

        assertUnknown(ChallengeClosureType.COMPLETED);
        verify(itemTransitionRepository).findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID);
    }

    @Test
    @DisplayName("Historical NORMAL disapproval with a shield hold and a spent item but a deduct is UNKNOWN")
    void historicalShieldWithADeductIsUnknown() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdReleasedWith(LifeHoldReleaseReason.SHIELD_APPLIED);
        spentItems(1);
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));

        assertUnknown(ChallengeClosureType.COMPLETED);
        verify(itemTransitionRepository, never()).findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID);
    }

    @Test
    @DisplayName("Historical NORMAL disapproval with an approval hold and no entries is UNKNOWN")
    void historicalDisapprovalWithAnApprovalHoldIsUnknown() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdReleasedWith(LifeHoldReleaseReason.CHALLENGE_APPROVED);
        spentItems(1);

        assertUnknown(ChallengeClosureType.COMPLETED);
    }

    @Test
    @DisplayName("A rule that is not the shield never asks whether the closure spent an item")
    void spentItemsAreOnlyAskedByTheShieldRule() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdCommitted();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));

        assertReconstructed(ChallengeLifeSettlementStatus.SETTLED, ChallengeClosureType.COMPLETED, -1,
                ChallengeLifeOutcomeReason.LIFE_DEDUCTED);
        verify(itemTransitionRepository, never()).findClosureSpentItemIds(ACCOUNT_ID, ATTEMPT_ID);
    }

    @Test
    @DisplayName("A life adjustment, even without revision row, makes the historical closure UNKNOWN")
    void historicalLifeAdjustmentIsUnknown() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdCommitted();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1),
                lifeEntry(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, 1));

        ChallengeLifeOutcomeResponse response = assertUnknown(ChallengeClosureType.COMPLETED);

        assertFalse(response.reversed());
        assertEquals(0, response.resultRevision());
        assertEquals(EVENT_ID, response.correlationId());
    }

    @Test
    @DisplayName("Any reversal trace (life, coins or restored items) makes the historical closure UNKNOWN reversed")
    void historicalReversalTraceIsUnknownAndReversed() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        lifeEntries(lifeEntry(LifeMovementType.LIFE_REVERSAL, 1));
        assertTrue(assertUnknown(ChallengeClosureType.COMPLETED).reversed());

        lifeEntries();
        coinEntries(CoinMovementType.COINS_REVERSAL);
        assertTrue(assertUnknown(ChallengeClosureType.COMPLETED).reversed());

        coinEntries();
        when(itemTransitionRepository.findRestoredItemIds(ACCOUNT_ID, ATTEMPT_ID))
                .thenReturn(List.of(UUID.randomUUID()));
        assertTrue(assertUnknown(ChallengeClosureType.COMPLETED).reversed());
    }

    @Test
    @DisplayName("Without a settlement row, any historical trace is UNKNOWN with no closure type; none is NOT_SETTLED")
    void withoutSettlementAnyTraceIsUnknownWithoutClosureType() {
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));
        assertUnknown(null);

        lifeEntries();
        coinEntries(CoinMovementType.CHALLENGE_CREDIT);
        assertUnknown(null);

        coinEntries();
        spentItems(1);
        assertUnknown(null);

        spentItems(0);
        holdCommitted();
        assertUnknown(null);

        holdReleasedWith(LifeHoldReleaseReason.CHALLENGE_ABORTED);
        assertUnknown(null);
    }

    @Test
    @DisplayName("Baseline of a verifiable historical closure keeps its initial delta")
    void baselineKeepsTheVerifiedInitialDelta() {
        completedAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        holdCommitted();
        lifeEntries(lifeEntry(LifeMovementType.CHALLENGE_DEDUCT, -1));

        service.ensureBaseline(ACCOUNT_ID, ATTEMPT_ID, RECT_EVENT_ID);

        ArgumentCaptor<ChallengeLifeOutcomeEntity> inserted = ArgumentCaptor.forClass(ChallengeLifeOutcomeEntity.class);
        verify(outcomeRepository).insert(inserted.capture());
        ChallengeLifeOutcomeSnapshot snapshot = inserted.getValue().toSnapshot();
        assertEquals(ChallengeLifeSettlementStatus.SETTLED, snapshot.settlementStatus());
        assertEquals(-1, snapshot.initialLifeDelta());
        assertEquals(ChallengeLifeOutcomeReason.LIFE_DEDUCTED, snapshot.initialLifeReason());
        assertEquals(EVENT_ID, snapshot.initialCorrelationId());
    }

    @Test
    @DisplayName("Baseline without a settlement row is COMPLETED, unknown, and takes the fallback event id")
    void baselineWithoutSettlementUsesTheFallbackEvent() {
        service.ensureBaseline(ACCOUNT_ID, ATTEMPT_ID, RECT_EVENT_ID);

        ArgumentCaptor<ChallengeLifeOutcomeEntity> inserted = ArgumentCaptor.forClass(ChallengeLifeOutcomeEntity.class);
        verify(outcomeRepository).insert(inserted.capture());
        ChallengeLifeOutcomeSnapshot snapshot = inserted.getValue().toSnapshot();
        assertEquals(ChallengeLifeSettlementStatus.UNKNOWN, snapshot.settlementStatus());
        assertEquals(ChallengeClosureType.COMPLETED, snapshot.closureType());
        assertNull(snapshot.initialLifeDelta());
        assertEquals(RECT_EVENT_ID, snapshot.initialCorrelationId());
    }
}
