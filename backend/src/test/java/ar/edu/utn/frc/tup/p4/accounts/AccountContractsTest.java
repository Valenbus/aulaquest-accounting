package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Tests local contract boundaries, not persistence, HTTP, locking or collaborator behavior. */
class AccountContractsTest {

    @Test
    void sameStudentInDifferentCohortsHasDifferentAccountKeys() {
        assertNotEquals(new AccountKey("452", "125"), new AccountKey("452", "126"));
    }

    @Test
    void externalIdentifiersAreNotConvertedOrNormalized() {
        AccountKey key = new AccountKey("00452", "cohort-125");
        assertEquals("00452", key.studentId());
        assertEquals("cohort-125", key.courseCohortId());
        assertNotEquals(key, new AccountKey("452", "cohort-125"));
    }

    @ParameterizedTest
    @CsvSource({",125", "452,", "' ',125", "452,' '"})
    void missingAccountIdentifiersAreRejected(String studentId, String cohortId) {
        assertThrows(IllegalArgumentException.class, () -> new AccountKey(studentId, cohortId));
    }

    @ParameterizedTest
    @CsvSource({"-1,3,3", "1,-1,3", "1,0,-1", "1,4,3"})
    void inconsistentParameterSnapshotsAreRejected(long version, int initialLives, int maxLives) {
        assertThrows(IllegalArgumentException.class, () -> new LifeParameters(version, initialLives, maxLives));
    }

    @Test
    void zeroLivesAreAnExplicitValidConfiguration() {
        assertDoesNotThrow(() -> new LifeParameters(1, 0, 0));
    }

    @Test
    void authenticatedRolesCannotChangeThroughTheSourceCollection() {
        Set<String> roles = new HashSet<>(Set.of("STUDENT"));
        AuthenticatedActor actor = new AuthenticatedActor("452", roles);
        roles.add("ADMIN");
        assertEquals(Set.of("STUDENT"), actor.roles());
        assertThrows(UnsupportedOperationException.class, () -> actor.roles().add("ADMIN"));
    }

    @Test
    void missingIdentityIsRejectedInsteadOfCreatingAnAnonymousActor() {
        assertThrows(IllegalArgumentException.class, () -> new AuthenticatedActor(" ", Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new AuthenticatedActor(null, Set.of()));
        assertThrows(NullPointerException.class, () -> new AuthenticatedActor("452", null));
    }

    @Test
    void canonicalErrorsRetainTheLookupIdentityForConsumers() {
        UUID accountId = UUID.fromString("199fa3c2-ddf5-4cf2-8754-45589fe40b55");
        AccountNotFoundException byId = new AccountNotFoundException(accountId);
        AccountNotFoundException byKey = new AccountNotFoundException("452", "125");
        assertEquals(accountId, byId.getAccountId());
        assertNull(byId.getStudentId());
        assertEquals("452", byKey.getStudentId());
        assertEquals("125", byKey.getCourseCohortId());
        assertNull(byKey.getAccountId());
        assertEquals(accountId, new AccountInactiveException(accountId).getAccountId());
    }
}
