package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.InOrder;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of the reservation orchestrator, with every collaborator mocked. It only decides
 * whether a life is at stake and delegates: the hold to life holds, the items (which ones apply,
 * and recognizing a retry without a hold) to inventory. What the retry path returns is the part
 * that is not straightforward delegation, so it gets the most coverage.
 */
class ChallengeReservationServiceImplTest {

    private static final String STUDENT_ID = "stu-1";
    private static final String COURSE_ID = "crs-1";
    private static final String CHALLENGE_ID = "chl-1";
    private static final String CONTENT_TYPE_PRACTICAL = "PRACTICAL";
    private static final String TEST_USER = "test-user";

    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final ChallengeSettlementService settlementService = mock(ChallengeSettlementService.class);
    private final LifeHoldTransactionService lifeHoldTransactionService = mock(LifeHoldTransactionService.class);
    private final InventoryItemService inventoryItemService = mock(InventoryItemService.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private ChallengeReservationServiceImpl service;
    private UUID accountId;
    private StudentAccount account;

    @BeforeEach
    void setUp() {
        service = new ChallengeReservationServiceImpl(accountAccessService, settlementService,
                lifeHoldTransactionService, inventoryItemService, new ChallengeReservationMetrics(meters));
        accountId = UUID.randomUUID();
        account = mock(StudentAccount.class);
        when(account.getOrganizationId()).thenReturn(TestOrganizations.TEST_ORGANIZATION_ID);
        when(account.getAccountId()).thenReturn(accountId);
        when(account.isActive()).thenReturn(true);
        when(accountAccessService.lockByKey(new AccountKey(STUDENT_ID, COURSE_ID))).thenReturn(account);
    }

    // ---- life at stake: the hold is created and the items are reserved ----------------------

    @Test
    void createsTheHoldAndReservesTheApplicableItemsWhenALifeIsAtStake() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        LifeHoldEntity hold = openHold();
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any()))
                .thenReturn(hold);
        List<ReservedItem> reserved = List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null));
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, ItemSelectionFilter.none(), false)).thenReturn(reserved);

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isEqualTo(hold.getId().toString());
        assertThat(response.studentId()).isEqualTo(STUDENT_ID);
        assertThat(response.courseId()).isEqualTo(COURSE_ID);
        assertThat(response.challengeId()).isEqualTo(CHALLENGE_ID);
        assertThat(response.reservedItems()).isEqualTo(reserved);
        verify(lifeHoldTransactionService).createLifeHold(any(StudentAccount.class), any());
    }

    @Test
    void createsTheHoldAndAnEmptyItemListWhenNoItemApplies() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        LifeHoldEntity hold = openHold();
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any()))
                .thenReturn(hold);
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, ItemSelectionFilter.none(), false)).thenReturn(List.of());

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isEqualTo(hold.getId().toString());
        assertThat(response.reservedItems()).isEmpty();
    }

    // ---- no life at stake: only the items ---------------------------------------------------

    @Test
    void createsNoHoldAndOnlyReservesTheItemsWithoutALifeAtStake() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        List<ReservedItem> reserved = List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null));
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, ItemSelectionFilter.none(), false)).thenReturn(reserved);

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isNull();
        assertThat(response.studentId()).isEqualTo(STUDENT_ID);
        assertThat(response.courseId()).isEqualTo(COURSE_ID);
        assertThat(response.challengeId()).isEqualTo(CHALLENGE_ID);
        assertThat(response.reservedItems()).isEqualTo(reserved);
        verify(lifeHoldTransactionService, never()).createLifeHold(any(StudentAccount.class), any());
    }

    @Test
    void withoutALifeAtStakeAndWithoutApplicableItemsTheResultIsEmptyButNotAnError() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, ItemSelectionFilter.none(), false)).thenReturn(List.of());

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isNull();
        assertThat(response.reservedItems()).isEmpty();
    }

    // ---- item filter (issue #188) -----------------------------------------------------------

    @Test
    void passesTheItemFilterUntouchedToInventory() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        ItemSelectionFilter filter = new ItemSelectionFilter(true, List.of("ABSORB_FAILURE"), 1);
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, filter, false)).thenReturn(List.of());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false,
                filter, false);

        verify(inventoryItemService).reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, filter, false);
    }

    @Test
    void passesIsExamUntouchedToInventory() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        ItemSelectionFilter none = ItemSelectionFilter.none();
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, none, true)).thenReturn(List.of());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false,
                none, true);

        verify(inventoryItemService).reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, none, true);
    }

    @Test
    void theHoldIsStillCreatedWhenTheFilterAllowsNoItems() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        LifeHoldEntity hold = openHold();
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any())).thenReturn(hold);
        ItemSelectionFilter noItems = new ItemSelectionFilter(false, null, null);
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, noItems, false)).thenReturn(List.of());

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true, noItems, false);

        assertThat(response.lifeHoldId()).isEqualTo(hold.getId().toString());
        assertThat(response.reservedItems()).isEmpty();
    }

    @Test
    void aRetryWithAHoldNeverAppliesTheNewFilterAgain() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.of(openHold()));
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID)).thenReturn(List.of());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true,
                new ItemSelectionFilter(false, null, 0), false);

        verify(inventoryItemService, never()).reserveApplicableItemsForChallenge(any(), any(), any(), any(),
                anyBoolean());
    }

    // ---- retry ------------------------------------------------------------------------------

    @Test
    void returnsTheExistingHoldWithoutCreatingANewOneOnARetry() {
        LifeHoldEntity existingHold = openHold();
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID))
                .thenReturn(Optional.of(existingHold));
        List<ReservedItem> alreadyReserved = List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null));
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID))
                .thenReturn(alreadyReserved);

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isEqualTo(existingHold.getId().toString());
        assertThat(response.reservedItems()).isEqualTo(alreadyReserved);
        verify(lifeHoldTransactionService, never()).createLifeHold(any(StudentAccount.class), any());
        verify(inventoryItemService, never()).reserveApplicableItemsForChallenge(any(), any(), any(), any(),
                anyBoolean());
    }

    @Test
    void aRetryAnswersWithTheOriginalHoldEvenIfLifeAtStakeIsDifferentNow() {
        LifeHoldEntity existingHold = openHold();
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID))
                .thenReturn(Optional.of(existingHold));
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID)).thenReturn(List.of());

        ChallengeReservationResponse response = service.createChallengeReservation(STUDENT_ID, COURSE_ID,
                CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false, ItemSelectionFilter.none(), false);

        assertThat(response.lifeHoldId()).isEqualTo(existingHold.getId().toString());
        verify(lifeHoldTransactionService, never()).createLifeHold(any(StudentAccount.class), any());
    }

    @Test
    void rejectsARetryWhenTheExistingHoldIsNoLongerPending() {
        LifeHoldEntity resolvedHold = openHold();
        resolvedHold.release(LifeHoldReleaseReason.CHALLENGE_APPROVED, TEST_USER);
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID))
                .thenReturn(Optional.of(resolvedHold));

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false))
                .isInstanceOf(LifeHoldInvalidStateException.class);

        verify(lifeHoldTransactionService, never()).createLifeHold(any(StudentAccount.class), any());
        verify(inventoryItemService, never()).reserveApplicableItemsForChallenge(any(), any(), any(), any(),
                anyBoolean());
    }

    // ---- an attempt that already has a closure is never reserved again ----------------------

    @ParameterizedTest
    @CsvSource({"SETTLED, true", "SETTLED, false", "ABORTED, true", "ABORTED, false"})
    void anAttemptWithAClosureIsRejectedBeforeTheHoldAndTheItemsAreTouched(String firstClosure,
            boolean lifeAtStake) {
        RuntimeException closed = "SETTLED".equals(firstClosure)
                ? new AttemptAlreadySettledException(accountId, CHALLENGE_ID)
                : new AttemptAlreadyAbortedException(accountId, CHALLENGE_ID);
        doThrow(closed).when(settlementService).requireNotClosed(accountId, CHALLENGE_ID);

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, lifeAtStake, ItemSelectionFilter.none(), false)).isSameAs(closed);

        verifyNoInteractions(lifeHoldTransactionService, inventoryItemService);
        assertThat(reservations("created") + reservations("retried")).isZero();
    }

    @Test
    void theRegistryIsReadAfterLockingTheAccountAndBeforeLookingForTheHold() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any())).thenReturn(openHold());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true,
                ItemSelectionFilter.none(), false);

        InOrder order = inOrder(accountAccessService, account, settlementService, lifeHoldTransactionService);
        order.verify(accountAccessService).lockByKey(new AccountKey(STUDENT_ID, COURSE_ID));
        order.verify(account).requireActive();
        order.verify(settlementService).requireNotClosed(accountId, CHALLENGE_ID);
        order.verify(lifeHoldTransactionService).findLifeHold(accountId, CHALLENGE_ID);
    }

    // ---- failures ---------------------------------------------------------------------------

    @Test
    void propagatesAccountNotFoundWithoutTouchingAnyCollaborator() {
        AccountKey key = new AccountKey("ghost", COURSE_ID);
        when(accountAccessService.lockByKey(key)).thenThrow(new AccountNotFoundException("ghost", COURSE_ID));

        assertThatThrownBy(() -> service.createChallengeReservation("ghost", COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false))
                .isInstanceOf(AccountNotFoundException.class);

        verifyNoInteractions(settlementService, lifeHoldTransactionService, inventoryItemService);
    }

    @Test
    void rejectsAnInactiveAccountRightAfterLockingItBeforeTheRegistryTheHoldAndTheItems() {
        doThrow(new AccountInactiveException(accountId)).when(account).requireActive();

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, false, ItemSelectionFilter.none(), false))
                .isInstanceOf(AccountInactiveException.class);

        verifyNoInteractions(settlementService, lifeHoldTransactionService, inventoryItemService);
        assertThat(reservations("created") + reservations("retried")).isZero();
    }

    @Test
    void propagatesInsufficientLivesFromCreateLifeHoldAndReservesNoItem() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any()))
                .thenThrow(new InsufficientLivesException(accountId, 0));

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false))
                .isInstanceOf(InsufficientLivesException.class);

        verify(inventoryItemService, never()).reserveApplicableItemsForChallenge(any(), any(), any(), any(),
                anyBoolean());
    }

    @Test
    void propagatesAnItemThatStoppedBeingAvailable() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(inventoryItemService.reserveApplicableItemsForChallenge(accountId, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL,
                        ItemSelectionFilter.none(), false))
                .thenThrow(new ItemNotAvailableException(List.of(UUID.randomUUID())));

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, false, ItemSelectionFilter.none(), false))
                .isInstanceOf(ItemNotAvailableException.class);
    }

    // ---- metric (G12-HU32 T19) ------------------------------------------------------------------

    @Test
    void aNewReservationCountsAsCreated() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any())).thenReturn(openHold());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true,
                ItemSelectionFilter.none(), false);

        assertThat(reservations("created")).isEqualTo(1);
        assertThat(reservations("retried")).isZero();
    }

    @Test
    void aRetryOfAPendingHoldCountsAsRetriedNotCreated() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.of(openHold()));
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID)).thenReturn(List.of());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, true,
                ItemSelectionFilter.none(), false);

        assertThat(reservations("retried")).isEqualTo(1);
        assertThat(reservations("created")).isZero();
    }

    // HOLD-07 (#515): without a hold only the reserved items tell a retry.
    @Test
    void aRetryWithoutLifeAtStakeCountsAsRetriedNotCreated() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID))
                .thenReturn(List.of(new ReservedItem(UUID.randomUUID(), "ABSORB_FAILURE", null)));

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false,
                ItemSelectionFilter.none(), false);

        assertThat(reservations("retried")).isEqualTo(1);
        assertThat(reservations("created")).isZero();
    }

    @Test
    void aNewReservationWithoutLifeAtStakeCountsAsCreated() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(inventoryItemService.findReservedItemsForChallenge(accountId, CHALLENGE_ID)).thenReturn(List.of());

        service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID, CONTENT_TYPE_PRACTICAL, false,
                ItemSelectionFilter.none(), false);

        assertThat(reservations("created")).isEqualTo(1);
        assertThat(reservations("retried")).isZero();
    }

    @Test
    void aFailedReservationIsNotCountedByTheService() {
        when(lifeHoldTransactionService.findLifeHold(accountId, CHALLENGE_ID)).thenReturn(Optional.empty());
        when(lifeHoldTransactionService.createLifeHold(any(StudentAccount.class), any()))
                .thenThrow(new InsufficientLivesException(accountId, 0));

        assertThatThrownBy(() -> service.createChallengeReservation(STUDENT_ID, COURSE_ID, CHALLENGE_ID,
                CONTENT_TYPE_PRACTICAL, true, ItemSelectionFilter.none(), false))
                .isInstanceOf(InsufficientLivesException.class);

        assertThat(reservations("created") + reservations("retried"))
                .as("the rejection is counted by the handler, with its reason").isZero();
    }

    private double reservations(String result) {
        return meters.get(ChallengeReservationMetrics.RESERVATIONS).tag("result", result).tag("reason", "none")
                .counter().count();
    }

    private LifeHoldEntity openHold() {
        return LifeHoldEntity.open(UUID.randomUUID(), accountId, STUDENT_ID, COURSE_ID, CHALLENGE_ID, TEST_USER);
    }
}
