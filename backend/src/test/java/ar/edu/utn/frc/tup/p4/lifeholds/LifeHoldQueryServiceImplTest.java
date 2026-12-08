package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldQueryServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Mapping of a life hold to the contingency lookup response. */
class LifeHoldQueryServiceImplTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final UUID HOLD = UUID.fromString("22222222-2222-2222-2222-222222222222");

    private final LifeHoldRepository holds = mock(LifeHoldRepository.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeHoldQueryServiceImpl service = new LifeHoldQueryServiceImpl(holds, accounts);

    @BeforeEach
    void everyAccountIsOfTheCallersOrganization() {
        when(accounts.isVisible(any())).thenReturn(true);
    }

    @Test
    void aHoldOfAnAccountOfAnotherOrganizationIsNotFound() {
        when(holds.findById(HOLD)).thenReturn(Optional.of(open()));
        when(accounts.isVisible(any())).thenReturn(false);

        assertThrows(LifeHoldNotFoundException.class, () -> service.getLifeHold(HOLD));
    }

    @Test
    void aPendingHoldHasNoReleaseReason() {
        when(holds.findById(HOLD)).thenReturn(Optional.of(open()));

        LifeHoldStatusResponse response = service.getLifeHold(HOLD);

        assertEquals(HOLD, response.lifeHoldId());
        assertEquals("chl-450", response.challengeId());
        assertEquals(LifeHoldStatus.PENDING, response.status());
        assertNull(response.releaseReason());
    }

    @Test
    void aReleasedHoldCarriesItsReleaseReason() {
        LifeHoldEntity hold = open();
        hold.release(LifeHoldReleaseReason.CHALLENGE_ABORTED, USER);
        when(holds.findById(HOLD)).thenReturn(Optional.of(hold));

        LifeHoldStatusResponse response = service.getLifeHold(HOLD);

        assertEquals(LifeHoldStatus.RELEASED, response.status());
        assertEquals(LifeHoldReleaseReason.CHALLENGE_ABORTED, response.releaseReason());
    }

    @Test
    void aMissingHoldIsNotFound() {
        when(holds.findById(HOLD)).thenReturn(Optional.empty());

        LifeHoldNotFoundException error = assertThrows(LifeHoldNotFoundException.class,
                () -> service.getLifeHold(HOLD));
        assertEquals(HOLD, error.getLifeHoldId());
    }

    private static LifeHoldEntity open() {
        return LifeHoldEntity.open(HOLD, UUID.randomUUID(), "stu-1", "course-1", "chl-450", USER);
    }
}
