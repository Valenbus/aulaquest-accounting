package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Data carried by the life hold exceptions and their mandatory fields. */
class LifeHoldExceptionsTest {
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String CHALLENGE = "chl-450";

    @Test
    void notFoundByIdCarriesOnlyTheId() {
        UUID holdId = UUID.randomUUID();
        LifeHoldNotFoundException error = new LifeHoldNotFoundException(holdId);
        assertEquals(holdId, error.getLifeHoldId());
        assertNull(error.getAccountId());
        assertNull(error.getChallengeId());
    }

    @Test
    void notFoundByAccountAndChallengeCarriesBoth() {
        LifeHoldNotFoundException error = new LifeHoldNotFoundException(ACCOUNT, CHALLENGE);
        assertNull(error.getLifeHoldId());
        assertEquals(ACCOUNT, error.getAccountId());
        assertEquals(CHALLENGE, error.getChallengeId());
    }

    @Test
    void alreadyExistsCarriesAccountAndChallenge() {
        LifeHoldAlreadyExistsException error = new LifeHoldAlreadyExistsException(ACCOUNT, CHALLENGE);
        assertEquals(ACCOUNT, error.getAccountId());
        assertEquals(CHALLENGE, error.getChallengeId());
    }

    @Test
    void insufficientLivesCarriesTheAvailableLives() {
        InsufficientLivesException error = new InsufficientLivesException(ACCOUNT, 0);
        assertEquals(ACCOUNT, error.getAccountId());
        assertEquals(0, error.getAvailableLives());
    }

    @Test
    void mandatoryFieldsRejectNull() {
        assertThrows(NullPointerException.class, () -> new LifeHoldNotFoundException(null));
        assertThrows(NullPointerException.class, () -> new LifeHoldNotFoundException(ACCOUNT, null));
        assertThrows(NullPointerException.class, () -> new LifeHoldAlreadyExistsException(null, CHALLENGE));
        assertThrows(NullPointerException.class, () -> new InsufficientLivesException(null, 0));
    }
}
