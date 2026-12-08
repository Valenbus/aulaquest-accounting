package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.LifeHoldPersistenceConfiguration;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 tests for the life_holds mapping, constraints, locks and queries. */
@SpringJUnitConfig(LifeHoldPersistenceConfiguration.class)
class LifeHoldPersistenceTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    private final LifeHoldRepository repository;
    private final TransactionTemplate transaction;
    /** A second, independent transaction, to change a hold while another one holds a stale copy. */
    private final TransactionTemplate otherTransaction;
    private final JdbcTemplate jdbc;
    private final EntityManager entityManager;

    @Autowired
    LifeHoldPersistenceTest(LifeHoldRepository lifeHoldRepository, PlatformTransactionManager manager,
                            DataSource dataSource,
                            @Qualifier("entityManager") EntityManager sharedEntityManager) {
        repository = lifeHoldRepository;
        transaction = new TransactionTemplate(manager);
        otherTransaction = new TransactionTemplate(manager);
        otherTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        jdbc = new JdbcTemplate(dataSource);
        entityManager = sharedEntityManager;
    }

    /**
     * The H2 database is shared by every method of the class, so each test starts with an
     * empty table instead of relying on what the others create. Fixture-only DELETE: the
     * application never deletes holds.
     */
    @BeforeEach
    void startWithoutHolds() {
        jdbc.update("delete from life_holds");
    }

    @Test
    void roundTripKeepsEveryFieldAndFillsAudit() {
        UUID account = account();
        String challenge = id();
        LifeHoldEntity created = insert(hold(account, challenge));
        LifeHoldEntity read = repository.findById(created.getId()).orElseThrow();
        assertEquals(account, read.getAccountId());
        assertEquals(created.getStudentId(), read.getStudentId());
        assertEquals(created.getCourseId(), read.getCourseId());
        assertEquals(challenge, read.getChallengeId());
        assertEquals(1, read.getQuantity());
        assertEquals(LifeHoldStatus.PENDING, read.getStatus());
        assertNull(read.getReleaseReason());
        assertEquals(USER, read.getCreatedUser());
        assertEquals(USER, read.getLastUpdatedUser());
        assertNotNull(read.getCreatedDatetime());
        assertNotNull(read.getLastUpdatedDatetime());
        assertTrue(read.isActive());
    }

    @Test
    void foreignKeyRejectsAHoldWithoutAnExistingAccount() {
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(hold(UUID.randomUUID(), id())));
    }

    @Test
    void onlyOneHoldPerAccountAndChallengeEvenAfterItWasReleased() {
        UUID account = account();
        String challenge = id();
        insert(hold(account, challenge));
        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, challenge)
                .orElseThrow().release(LifeHoldReleaseReason.CHALLENGE_ABORTED, USER));
        assertThrows(DataIntegrityViolationException.class, () -> insert(hold(account, challenge)));
    }

    @Test
    void differentChallengesOfTheSameAccountCoexistAsPending() {
        UUID account = account();
        insert(hold(account, id()));
        insert(hold(account, id()));
        List<LifeHoldEntity> pending = transaction.execute(status -> repository.lockPendingByAccount(account));
        assertEquals(2, pending.size());
    }

    @Test
    void transitionsArePersistedInPlace() {
        UUID account = account();
        String released = id();
        String committed = id();
        insert(hold(account, released));
        insert(hold(account, committed));
        transaction.executeWithoutResult(status -> {
            repository.lockByAccountAndChallenge(account, released).orElseThrow()
                    .release(LifeHoldReleaseReason.SHIELD_APPLIED, USER);
            repository.lockByAccountAndChallenge(account, committed).orElseThrow().commit(USER);
        });
        LifeHoldEntity releasedHold = repository.findByAccountAndChallenge(account, released).orElseThrow();
        assertEquals(LifeHoldStatus.RELEASED, releasedHold.getStatus());
        assertEquals(LifeHoldReleaseReason.SHIELD_APPLIED, releasedHold.getReleaseReason());
        LifeHoldEntity committedHold = repository.findByAccountAndChallenge(account, committed).orElseThrow();
        assertEquals(LifeHoldStatus.COMMITTED, committedHold.getStatus());
        assertNull(committedHold.getReleaseReason());
        assertFalse(committedHold.getLastUpdatedDatetime().isBefore(committedHold.getCreatedDatetime()));
    }

    @Test
    void databaseRejectsAReleaseReasonThatDoesNotMatchTheStatus() {
        UUID account = account();
        LifeHoldEntity pending = insert(hold(account, id()));
        String id = pending.getId().toString();
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update life_holds set status = 'RELEASED' where id = ?", id));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update life_holds set release_reason = 'CHALLENGE_ABORTED' where id = ?", id));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update life_holds set quantity = 2 where id = ?", id));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update life_holds set status = 'DELETED' where id = ?", id));
    }

    @Test
    void lockMethodsTakePessimisticWriteLocks() {
        UUID account = account();
        String challenge = id();
        LifeHoldEntity created = insert(hold(account, challenge));
        transaction.executeWithoutResult(status -> {
            LifeHoldEntity byId = repository.lockById(created.getId()).orElseThrow();
            assertEquals(LockModeType.PESSIMISTIC_WRITE, entityManager.getLockMode(byId));
        });
        transaction.executeWithoutResult(status -> {
            LifeHoldEntity byKey = repository.lockByAccountAndChallenge(account, challenge).orElseThrow();
            assertEquals(LockModeType.PESSIMISTIC_WRITE, entityManager.getLockMode(byKey));
        });
        transaction.executeWithoutResult(status -> repository.lockPendingByAccount(account)
                .forEach(hold -> assertEquals(LockModeType.PESSIMISTIC_WRITE, entityManager.getLockMode(hold))));
    }

    // HOLD-06: a copy read without the lock is already managed, so the lock alone
    // would return its old values. The lock must refresh it with what was committed.
    @Test
    void lockByIdRefreshesACopyReadBeforeTheLock() {
        LifeHoldEntity created = insert(hold(account(), id()));

        transaction.executeWithoutResult(status -> {
            LifeHoldEntity stale = repository.findById(created.getId()).orElseThrow();
            assertEquals(LifeHoldStatus.PENDING, stale.getStatus());
            releaseInAnotherTransaction(created.getId());

            LifeHoldEntity locked = repository.lockById(created.getId()).orElseThrow();
            assertEquals(LifeHoldStatus.RELEASED, locked.getStatus());
            assertEquals(LifeHoldReleaseReason.CHALLENGE_ABORTED, locked.getReleaseReason());
        });
    }

    @Test
    void lockByAccountAndChallengeRefreshesACopyReadBeforeTheLock() {
        UUID account = account();
        String challenge = id();
        LifeHoldEntity created = insert(hold(account, challenge));

        transaction.executeWithoutResult(status -> {
            LifeHoldEntity stale = repository.findByAccountAndChallenge(account, challenge).orElseThrow();
            assertEquals(LifeHoldStatus.PENDING, stale.getStatus());
            releaseInAnotherTransaction(created.getId());

            LifeHoldEntity locked = repository.lockByAccountAndChallenge(account, challenge).orElseThrow();
            assertEquals(LifeHoldStatus.RELEASED, locked.getStatus());
        });
    }

    // The status filter cannot show a stale copy (the hold would just not match),
    // so the change here is one that leaves the hold PENDING.
    @Test
    void lockPendingByAccountRefreshesACopyReadBeforeTheLock() {
        UUID account = account();
        String challenge = id();
        LifeHoldEntity created = insert(hold(account, challenge));
        String other = "22222222-2222-2222-2222-222222222222";

        transaction.executeWithoutResult(status -> {
            LifeHoldEntity stale = repository.findByAccountAndChallenge(account, challenge).orElseThrow();
            assertEquals(USER, stale.getLastUpdatedUser());
            otherTransaction.executeWithoutResult(inner -> jdbc.update(
                    "update life_holds set last_updated_user = ? where id = ?", other, created.getId().toString()));

            List<LifeHoldEntity> locked = repository.lockPendingByAccount(account);
            assertEquals(1, locked.size());
            assertEquals(other, locked.get(0).getLastUpdatedUser());
        });
    }

    private void releaseInAnotherTransaction(UUID holdId) {
        otherTransaction.executeWithoutResult(inner -> repository.lockById(holdId).orElseThrow()
                .release(LifeHoldReleaseReason.CHALLENGE_ABORTED, USER));
    }

    @Test
    void writesAndLocksRequireAnActiveTransaction() {
        UUID account = account();
        assertThrows(IllegalStateException.class, () -> repository.insert(hold(account, id())));
        assertThrows(IllegalStateException.class, () -> repository.lockById(UUID.randomUUID()));
        assertThrows(IllegalStateException.class, () -> repository.lockByAccountAndChallenge(account, id()));
        assertThrows(IllegalStateException.class, () -> repository.lockPendingByAccount(account));
    }

    @Test
    void lockPendingByAccountIgnoresResolvedHoldsAndOtherAccounts() {
        UUID account = account();
        UUID other = account();
        LifeHoldEntity pending = insert(hold(account, id()));
        String resolved = id();
        insert(hold(account, resolved));
        insert(hold(other, id()));
        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, resolved)
                .orElseThrow().commit(USER));
        List<LifeHoldEntity> locked = transaction.execute(status -> repository.lockPendingByAccount(account));
        assertEquals(1, locked.size());
        assertEquals(pending.getId(), locked.get(0).getId());
    }

    @Test
    void findByAccountAndChallengeIsScopedToTheAccount() {
        UUID account = account();
        String challenge = id();
        insert(hold(account, challenge));
        assertTrue(repository.findByAccountAndChallenge(account, challenge).isPresent());
        assertTrue(repository.findByAccountAndChallenge(account(), challenge).isEmpty());
        assertTrue(repository.findById(UUID.randomUUID()).isEmpty());
    }

    @Test
    void repositoryExposesNoDeleteOperation() {
        Method[] methods = LifeHoldRepository.class.getMethods();
        assertTrue(Arrays.stream(methods).map(Method::getName)
                .noneMatch(name -> name.startsWith("delete") || name.startsWith("remove")));
    }

    private LifeHoldEntity insert(LifeHoldEntity hold) {
        transaction.executeWithoutResult(status -> repository.insert(hold));
        return hold;
    }

    private UUID account() {
        UUID account = UUID.randomUUID();
        jdbc.update("insert into student_accounts (id) values (?)", account.toString());
        return account;
    }

    private static LifeHoldEntity hold(UUID account, String challenge) {
        return LifeHoldEntity.open(UUID.randomUUID(), account, id(), id(), challenge, USER);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
