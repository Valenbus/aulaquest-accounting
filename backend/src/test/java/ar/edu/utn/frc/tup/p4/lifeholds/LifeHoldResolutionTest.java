package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** resolveLifeHold: the outcome of a liquidated challenge, with persons 1 and 3 as doubles. */
class LifeHoldResolutionTest {
    private static final String EVENT = "evt-liquidation-1";
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final String CHALLENGE = "chl-450";
    private static final Instant NOW = Instant.parse("2026-09-27T12:00:00Z");

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeHoldRepository holds = mock(LifeHoldRepository.class);
    private final InventoryItemService inventory = mock(InventoryItemService.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final LivesLedgerWriteService livesLedger = mock(LivesLedgerWriteService.class);
    private LifeHoldTransactionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LifeHoldTransactionServiceImpl(accounts, holds, inventory,
                new LifeHoldEventWriter(outbox, new MappersConfig().objectMapper().findAndRegisterModules()), livesLedger,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @ParameterizedTest
    @EnumSource(value = LifeResolution.class, names = {"CHALLENGE_APPROVED", "SHIELD_APPLIED"})
    void anApprovalReleasesTheLifeAtNoCostAndWithoutLedgerEntry(LifeResolution resolution) {
        LifeAccountStub account = locked(true, 3, 1);
        LifeHoldEntity hold = pendingHold(account);

        LifeHoldEntity resolved = service.resolveLifeHold(EVENT, account.getAccountId(), CHALLENGE, resolution);

        assertEquals(LifeHoldStatus.RELEASED, resolved.getStatus());
        assertEquals(LifeHoldReleaseReason.valueOf(resolution.name()), hold.getReleaseReason());
        assertEquals(0, account.getReservedLives());
        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(accounts).saveLocked(account);
        verifyNoInteractions(livesLedger);
    }

    @Test
    void aFailureCommitsTheHoldTakesTheLifeAndWritesTheDeduct() {
        LifeAccountStub account = locked(true, 3, 2);
        LifeHoldEntity hold = pendingHold(account);

        service.resolveLifeHold(EVENT, account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED);

        assertEquals(LifeHoldStatus.COMMITTED, hold.getStatus());
        assertNull(hold.getReleaseReason());
        assertEquals(1, account.getReservedLives());
        assertEquals(2, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
        InOrder order = inOrder(accounts, livesLedger);
        order.verify(accounts).saveLocked(account);
        order.verify(livesLedger).recordChallengeDeduct(account.getAccountId(), 2, CHALLENGE,
                SystemActor.systemUserId());
    }

    @Test
    void theAccountIsLockedBeforeTheHold() {
        LifeAccountStub account = locked(true, 3, 1);
        pendingHold(account);

        service.resolveLifeHold(EVENT, account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_APPROVED);

        InOrder order = inOrder(accounts, holds);
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockByAccountAndChallenge(account.getAccountId(), CHALLENGE);
    }

    @Test
    void anAccountWithoutHoldForTheChallengeIsNotFoundAndNothingChanges() {
        LifeAccountStub account = locked(true, 3, 1);
        when(holds.lockByAccountAndChallenge(account.getAccountId(), CHALLENGE)).thenReturn(Optional.empty());

        assertThrows(LifeHoldNotFoundException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));

        assertUntouched(account, 3, 1);
    }

    @ParameterizedTest
    @EnumSource(LifeResolution.class)
    void anAlreadyResolvedHoldIsInvalidStateAndNothingChanges(LifeResolution resolution) {
        LifeAccountStub account = locked(true, 3, 0);
        pendingHold(account).release(LifeHoldReleaseReason.CHALLENGE_ABORTED, SystemActor.systemUserId());

        assertThrows(LifeHoldInvalidStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, resolution));

        assertUntouched(account, 3, 0);
    }

    @Test
    void aRedeliveredLiquidationDoesNotTakeASecondLife() {
        LifeAccountStub account = locked(true, 3, 1);
        pendingHold(account);
        service.resolveLifeHold(EVENT, account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED);

        assertThrows(LifeHoldInvalidStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));

        assertEquals(2, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
        verify(livesLedger).recordChallengeDeduct(any(), anyInt(), anyString(), anyString());
    }

    @Test
    void anInactiveAccountIsRejectedBeforeLockingTheHold() {
        LifeAccountStub account = locked(false, 3, 1);

        assertThrows(AccountInactiveException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));

        verify(holds, never()).lockByAccountAndChallenge(any(), anyString());
        assertUntouched(account, 3, 1);
    }

    @Test
    void aMissingAccountPropagatesPersonOnesException() {
        UUID accountId = UUID.randomUUID();
        when(accounts.lockById(accountId)).thenThrow(new AccountNotFoundException(accountId));

        assertThrows(AccountNotFoundException.class, () -> service.resolveLifeHold(EVENT, accountId, CHALLENGE,
                LifeResolution.CHALLENGE_APPROVED));

        verify(holds, never()).lockByAccountAndChallenge(any(), anyString());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " "})
    void aMissingChallengeIdIsAnInputErrorBeforeAnyLock(String challengeId) {
        UUID accountId = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class, () -> service.resolveLifeHold(EVENT, accountId, challengeId,
                LifeResolution.CHALLENGE_FAILED));

        verifyNoInteractions(accounts, holds, livesLedger);
    }

    /** The rollback of the caller's transaction is proven against MySQL in LifeHoldServicesMySqlIntegrationTest. */
    @Test
    void aLedgerFailurePropagatesToTheCaller() {
        LifeAccountStub account = locked(true, 3, 1);
        pendingHold(account);
        doThrow(new IllegalStateException("ledger down")).when(livesLedger)
                .recordChallengeDeduct(any(), anyInt(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));
    }

    @Test
    void reservedLivesThatDoNotCoverTheHoldAreCriticalAndNothingChanges() {
        LifeAccountStub account = locked(true, 3, 0);
        LifeHoldEntity hold = pendingHold(account);

        assertThrows(IllegalStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_APPROVED));

        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertUntouched(account, 3, 0);
    }

    @Test
    void currentLivesThatDoNotCoverAFailureAreCriticalAndNothingChanges() {
        LifeAccountStub account = locked(true, 0, 1);
        LifeHoldEntity hold = pendingHold(account);

        assertThrows(IllegalStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));

        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertUntouched(account, 0, 1);
    }

    @Test
    void livesThatDoNotCoverTheOtherReservationsAfterAFailureAreCriticalAndNothingChanges() {
        // Two PENDING holds backed by a single life: taking it would leave a hold without a life.
        LifeAccountStub account = locked(true, 1, 2);
        LifeHoldEntity hold = pendingHold(account);

        assertThrows(IllegalStateException.class, () -> service.resolveLifeHold(EVENT,
                account.getAccountId(), CHALLENGE, LifeResolution.CHALLENGE_FAILED));

        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertUntouched(account, 1, 2);
    }

    @Test
    void aResolutionWritesNoEventOfItsOwnAndLeavesTheItemsToTheLiquidation() {
        LifeAccountStub account = locked(true, 3, 1);
        pendingHold(account);

        service.resolveLifeHold(EVENT, account.getAccountId(), CHALLENGE, LifeResolution.SHIELD_APPLIED);

        verifyNoInteractions(outbox, inventory);
    }

    private LifeAccountStub locked(boolean active, int currentLives, int reservedLives) {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, active, currentLives, reservedLives)
                .allowLifeLoss();
        when(accounts.lockById(account.getAccountId())).thenReturn(account);
        return account;
    }

    private LifeHoldEntity pendingHold(LifeAccountStub account) {
        LifeHoldEntity hold = LifeHoldEntity.open(UUID.randomUUID(), account.getAccountId(), STUDENT, COURSE,
                CHALLENGE, SystemActor.systemUserId());
        when(holds.lockByAccountAndChallenge(account.getAccountId(), CHALLENGE)).thenReturn(Optional.of(hold));
        return hold;
    }

    private void assertUntouched(LifeAccountStub account, int currentLives, int reservedLives) {
        assertEquals(currentLives, account.getCurrentLives());
        assertEquals(reservedLives, account.getReservedLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(accounts, never()).saveLocked(any());
        verifyNoInteractions(livesLedger);
    }
}
