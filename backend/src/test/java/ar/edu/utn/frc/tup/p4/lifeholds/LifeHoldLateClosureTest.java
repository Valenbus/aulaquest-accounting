package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The life of a closure that arrived after the stale reservation job released the hold
 * (#588). Apart from LifeHoldTransactionServiceImplTest because that class checks that no
 * hold transition touches the ledger, and this one writes CHALLENGE_DEDUCT on purpose.
 */
class LifeHoldLateClosureTest {

    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final String CHALLENGE = "chl-588";

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeHoldRepository holds = mock(LifeHoldRepository.class);
    private final LivesLedgerWriteService livesLedger = mock(LivesLedgerWriteService.class);
    private LifeHoldTransactionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LifeHoldTransactionServiceImpl(accounts, holds, mock(InventoryItemService.class),
                new LifeHoldEventWriter(mock(OutboxEventPort.class), new MappersConfig().objectMapper()),
                livesLedger, Clock.fixed(Instant.parse("2026-11-23T12:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    @DisplayName("Toma una vida libre, cuenta la perdida y el hold sigue RELEASED")
    void aLateClosureTakesAFreeLifeAndLeavesTheHoldReleased() {
        LifeAccountStub account = lockedById(3, 0);
        LifeHoldEntity hold = staleReleasedHold(account);

        assertEquals(-1, service.chargeLifeAfterStaleRelease(account.getAccountId(), CHALLENGE));

        assertEquals(2, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
        assertEquals(LifeHoldStatus.RELEASED, hold.getStatus());
        verify(accounts).saveLocked(account);
        verify(livesLedger).recordLateChallengeDeduct(account.getAccountId(), -1, 2, CHALLENGE,
                SystemActor.systemUserId());
    }

    @Test
    @DisplayName("Con todas las vidas reservadas el asiento vale 0 y la perdida cuenta igual")
    void aLateClosureWithEveryLifeReservedWritesZeroAndCountsTheLoss() {
        LifeAccountStub account = lockedById(1, 1);
        staleReleasedHold(account);

        assertEquals(0, service.chargeLifeAfterStaleRelease(account.getAccountId(), CHALLENGE));

        assertEquals(1, account.getCurrentLives());
        assertEquals(1, account.getReservedLives());
        assertEquals(1, account.getTotalLivesLost());
        verify(livesLedger).recordLateChallengeDeduct(account.getAccountId(), 0, 1, CHALLENGE,
                SystemActor.systemUserId());
    }

    @Test
    @DisplayName("Sin vidas el asiento vale 0: nunca deja currentLives negativo")
    void aLateClosureAtZeroLivesNeverGoesNegative() {
        LifeAccountStub account = lockedById(0, 0);
        staleReleasedHold(account);

        assertEquals(0, service.chargeLifeAfterStaleRelease(account.getAccountId(), CHALLENGE));

        assertEquals(0, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
    }

    @Test
    @DisplayName("Un hold que no libero el job sigue siendo LIFE_HOLD_INVALID_STATE y no cambia nada")
    void aLateClosureOverAHoldTheJobDidNotReleaseIsInvalidState() {
        LifeAccountStub account = lockedById(3, 1);
        pendingHold(account).release(LifeHoldReleaseReason.CHALLENGE_APPROVED, SystemActor.systemUserId());

        assertThrows(LifeHoldInvalidStateException.class,
                () -> service.chargeLifeAfterStaleRelease(account.getAccountId(), CHALLENGE));

        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(accounts, never()).saveLocked(any());
        verify(livesLedger, never()).recordLateChallengeDeduct(any(), anyInt(), anyInt(), anyString(),
                anyString());
    }

    private LifeAccountStub lockedById(int currentLives, int reservedLives) {
        LifeAccountStub account = new LifeAccountStub(STUDENT, COURSE, true, currentLives, reservedLives)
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

    // The job released it: the reserved life already went back to the account.
    private LifeHoldEntity staleReleasedHold(LifeAccountStub account) {
        LifeHoldEntity hold = pendingHold(account);
        hold.release(LifeHoldReleaseReason.STALE_RESERVATION, SystemActor.systemUserId());
        return hold;
    }
}
