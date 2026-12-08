package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Business rules of the life hold transitions, with person 1 and persistence as doubles. */
class LifeHoldTransactionServiceImplTest {
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final String CHALLENGE = "chl-450";
    private static final Instant NOW = Instant.parse("2026-09-27T12:00:00Z");

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeHoldRepository holds = mock(LifeHoldRepository.class);
    private final InventoryItemService inventory = mock(InventoryItemService.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final LivesLedgerWriteService livesLedger = mock(LivesLedgerWriteService.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().findAndRegisterModules();
    private LifeHoldTransactionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LifeHoldTransactionServiceImpl(accounts, holds, inventory,
                new LifeHoldEventWriter(outbox, mapper), livesLedger, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** Creating or releasing a hold never writes in the ledger, whatever the outcome. */
    @AfterEach
    void noHoldTransitionHereTouchesTheLedger() {
        verifyNoInteractions(livesLedger);
    }

    // ---------- createLifeHold ----------

    @Test
    void createLifeHoldReservesOneLifeWithoutTouchingCurrentLives() {
        LifeAccountStub account = openable(3, 1);

        LifeHoldEntity hold = service.createLifeHold(account, CHALLENGE);

        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertEquals(account.getAccountId(), hold.getAccountId());
        assertEquals(STUDENT, hold.getStudentId());
        assertEquals(COURSE, hold.getCourseId());
        assertEquals(CHALLENGE, hold.getChallengeId());
        assertEquals(1, hold.getQuantity());
        assertEquals(SystemActor.systemUserId(), hold.getCreatedUser());
        assertEquals(2, account.getReservedLives());
        assertEquals(3, account.getCurrentLives());
        InOrder order = inOrder(accounts, holds);
        order.verify(holds).insert(hold);
        order.verify(accounts).saveLocked(account);
        verify(accounts, never()).lockByKey(any());
        verify(accounts, never()).lockById(any());
    }

    @Test
    void createLifeHoldAcceptsTheLastAvailableLife() {
        LifeAccountStub account = openable(2, 1);

        service.createLifeHold(account, CHALLENGE);

        assertEquals(2, account.getReservedLives());
    }

    @Test
    void createLifeHoldRejectsWhenEveryLifeIsAlreadyReserved() {
        LifeAccountStub account = openable(2, 2);

        InsufficientLivesException error = assertThrows(InsufficientLivesException.class,
                () -> service.createLifeHold(account, CHALLENGE));

        assertEquals(0, error.getAvailableLives());
        assertUntouched(account, 2);
    }

    @Test
    void createLifeHoldRejectsAnAccountWithoutLives() {
        LifeAccountStub account = openable(0, 0);

        assertThrows(InsufficientLivesException.class,
                () -> service.createLifeHold(account, CHALLENGE));

        assertUntouched(account, 0);
    }

    @Test
    void createLifeHoldRejectsAnInactiveAccount() {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, false, 3, 0);

        assertThrows(AccountInactiveException.class,
                () -> service.createLifeHold(account, CHALLENGE));

        assertUntouched(account, 0);
    }

    @Test
    void createLifeHoldRejectsASecondHoldForTheSameChallengeInAnyStatus() {
        LifeAccountStub account = openable(3, 0);
        LifeHoldEntity existing = LifeHoldEntity.open(UUID.randomUUID(), account.getAccountId(), STUDENT, COURSE,
                CHALLENGE, SystemActor.systemUserId());
        existing.commit(SystemActor.systemUserId());
        when(holds.findByAccountAndChallenge(account.getAccountId(), CHALLENGE)).thenReturn(Optional.of(existing));

        LifeHoldAlreadyExistsException error = assertThrows(LifeHoldAlreadyExistsException.class,
                () -> service.createLifeHold(account, CHALLENGE));

        assertEquals(CHALLENGE, error.getChallengeId());
        assertUntouched(account, 0);
    }

    @Test
    void createLifeHoldRejectsAMissingLockedAccount() {
        assertThrows(NullPointerException.class, () -> service.createLifeHold(null, CHALLENGE));
        verifyNoInteractions(holds, accounts);
    }

    // ---------- releaseForChallengeCancellation ----------

    @Test
    void cancellationReleasesTheHoldItsItemsAndPublishesTheEvent() throws Exception {
        LifeAccountStub account = lockedById(3, 1);
        LifeHoldEntity hold = pendingHold(account);

        LifeHoldEntity released = service.releaseForChallengeCancellation(account.getAccountId(), CHALLENGE);

        assertEquals(LifeHoldReleaseReason.CHALLENGE_ABORTED, released.getReleaseReason());
        assertEquals(LifeHoldStatus.RELEASED, hold.getStatus());
        assertEquals(0, account.getReservedLives());
        InOrder order = inOrder(accounts, holds, inventory, outbox);
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockByAccountAndChallenge(account.getAccountId(), CHALLENGE);
        order.verify(accounts).saveLocked(account);
        order.verify(inventory).releaseReservedItemsForChallenge(account.getAccountId(), CHALLENGE);
        ArgumentCaptor<OutboxMessage> event = ArgumentCaptor.forClass(OutboxMessage.class);
        order.verify(outbox).append(event.capture());
        OutboxMessage message = event.getValue();
        assertEquals(LifeHoldEventType.LIFE_HOLD_RELEASED.name(), message.getEventType());
        assertEquals(AggregateTopicResolver.AGGREGATE_LIFE_HOLD, message.getAggregateType());
        assertEquals(hold.getId().toString(), message.getAggregateId());
        assertEquals(STUDENT + ":" + COURSE, message.getPartitionKey());
        LifeHoldReleasedPayload payload = mapper.readValue(message.getPayload(), LifeHoldReleasedPayload.class);
        assertEquals(hold.getId(), payload.lifeHoldId());
        assertEquals(STUDENT, payload.studentId());
        assertEquals(COURSE, payload.courseId());
        assertEquals(CHALLENGE, payload.challengeId());
        assertEquals(LifeHoldStatus.RELEASED, payload.status());
        assertEquals(LifeHoldReleaseReason.CHALLENGE_ABORTED, payload.releaseReason());
        assertEquals(NOW, payload.releasedAt());
    }

    @Test
    void cancellationOfAChallengeWithoutHoldIsNotFound() {
        LifeAccountStub account = lockedById(3, 0);
        when(holds.lockByAccountAndChallenge(account.getAccountId(), CHALLENGE)).thenReturn(Optional.empty());

        assertThrows(LifeHoldNotFoundException.class,
                () -> service.releaseForChallengeCancellation(account.getAccountId(), CHALLENGE));

        assertNothingReleased();
    }

    @Test
    void cancellationOfAResolvedHoldIsInvalidStateAndChangesNothing() {
        LifeAccountStub account = lockedById(3, 0);
        pendingHold(account).commit(SystemActor.systemUserId());

        assertThrows(LifeHoldInvalidStateException.class,
                () -> service.releaseForChallengeCancellation(account.getAccountId(), CHALLENGE));

        assertEquals(0, account.getReservedLives());
        assertNothingReleased();
    }

    @Test
    void cancellationWithReservedLivesThatDoNotCoverTheHoldIsCritical() {
        LifeAccountStub account = lockedById(3, 0);
        LifeHoldEntity hold = pendingHold(account);

        assertThrows(IllegalStateException.class,
                () -> service.releaseForChallengeCancellation(account.getAccountId(), CHALLENGE));

        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertNothingReleased();
    }

    @Test
    void findLifeHoldReturnsTheHoldOfTheChallengeInAnyStatusWithoutLockingAnything() {
        UUID accountId = UUID.randomUUID();
        LifeHoldEntity hold = LifeHoldEntity.open(UUID.randomUUID(), accountId, STUDENT, COURSE, CHALLENGE, SystemActor.systemUserId());
        hold.release(LifeHoldReleaseReason.CHALLENGE_APPROVED, SystemActor.systemUserId());
        when(holds.findByAccountAndChallenge(accountId, CHALLENGE)).thenReturn(Optional.of(hold));

        assertEquals(Optional.of(hold), service.findLifeHold(accountId, CHALLENGE));

        verify(holds, never()).lockByAccountAndChallenge(any(), any());
        verifyNoInteractions(accounts, inventory, outbox, livesLedger);
    }

    @Test
    void findLifeHoldIsEmptyWhenTheChallengeNeverHadAHold() {
        UUID accountId = UUID.randomUUID();
        when(holds.findByAccountAndChallenge(accountId, CHALLENGE)).thenReturn(Optional.empty());

        assertEquals(Optional.empty(), service.findLifeHold(accountId, CHALLENGE));
    }

    private LifeAccountStub lockedById(int currentLives, int reservedLives) {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, currentLives, reservedLives);
        when(accounts.lockById(account.getAccountId())).thenReturn(account);
        return account;
    }

    private LifeHoldEntity pendingHold(LifeAccountStub account) {
        LifeHoldEntity hold = LifeHoldEntity.open(UUID.randomUUID(), account.getAccountId(), STUDENT, COURSE,
                CHALLENGE, SystemActor.systemUserId());
        when(holds.lockByAccountAndChallenge(account.getAccountId(), CHALLENGE)).thenReturn(Optional.of(hold));
        return hold;
    }

    private void assertNothingReleased() {
        verify(accounts, never()).saveLocked(any());
        verify(inventory, never()).releaseReservedItemsForChallenge(any(), anyString());
        verify(outbox, never()).append(any());
    }

    /** Account the caller already locked: createLifeHold receives it, it never locks it again. */
    private LifeAccountStub openable(int currentLives, int reservedLives) {
        when(holds.findByAccountAndChallenge(any(), any())).thenReturn(Optional.empty());
        return new LifeAccountStub(STUDENT, COURSE, true, currentLives, reservedLives);
    }

    private void assertUntouched(LifeAccountStub account, int reservedLives) {
        assertEquals(reservedLives, account.getReservedLives());
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }
}
