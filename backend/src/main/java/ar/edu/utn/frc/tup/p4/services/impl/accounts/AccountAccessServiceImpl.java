package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Transactional facade for account-only reads and caller-owned pessimistic writes. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AccountAccessServiceImpl implements AccountAccessService {
    /** Maximum bounded batch for internal cohort traversal. */
    private static final int MAX_BATCH_SIZE = 500;
    /** Own persistence contract. */
    private final StudentAccountRepository repository;

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccount> findOptionalByKey(AccountKey key) {
        Objects.requireNonNull(key, "key");
        return repository.findByKey(key).map(entity -> new JpaAccountHandle(entity, repository, false));
    }

    /** {@inheritDoc} */
    @Override
    public StudentAccount findByKey(AccountKey key) {
        Objects.requireNonNull(key, "key");
        StudentAccountEntity entity = repository.findByKey(key)
                .orElseThrow(() -> new AccountNotFoundException(key.studentId(), key.courseCohortId()));
        return new JpaAccountHandle(entity, repository, false);
    }

    /** {@inheritDoc} */
    @Override
    public boolean isVisible(UUID accountId) {
        return repository.findById(Objects.requireNonNull(accountId, "accountId")).isPresent();
    }

    /** {@inheritDoc} */
    @Override
    public StudentAccount findById(UUID accountId) {
        return findOptionalById(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    /** {@inheritDoc} */
    @Override
    public Optional<StudentAccount> findOptionalById(UUID accountId) {
        Objects.requireNonNull(accountId, "accountId");
        return repository.findById(accountId).map(entity -> new JpaAccountHandle(entity, repository, false));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentAccount lockByKey(AccountKey key) {
        Objects.requireNonNull(key, "key");
        StudentAccountEntity entity = repository.lockByKey(key)
                .orElseThrow(() -> new AccountNotFoundException(key.studentId(), key.courseCohortId()));
        return new JpaAccountHandle(entity, repository, true);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentAccount lockById(UUID accountId) {
        Objects.requireNonNull(accountId, "accountId");
        StudentAccountEntity entity = repository.lockById(accountId).orElseThrow(() -> new AccountNotFoundException(accountId));
        return new JpaAccountHandle(entity, repository, true);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StudentAccount create(AccountKey key, String enrollmentId, String createdUser) {
        // The account belongs to the organization of the enrollment that opens it.
        StudentAccountEntity entity = StudentAccountEntity.create(OrganizationContext.require(), key, enrollmentId,
                createdUser);
        repository.insertAndLock(entity);
        return new JpaAccountHandle(entity, repository, true);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveLocked(StudentAccount lockedAccount) {
        if (!(lockedAccount instanceof JpaAccountHandle handle)) {
            throw new IllegalStateException("Account handle was not issued by account access");
        }
        repository.flushLocked(handle.writableEntity(repository));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void saveAllLocked(List<? extends StudentAccount> lockedAccounts) {
        List<StudentAccountEntity> entities = new ArrayList<>(lockedAccounts.size());
        for (StudentAccount lockedAccount : lockedAccounts) {
            if (!(lockedAccount instanceof JpaAccountHandle handle)) {
                throw new IllegalStateException("Account handle was not issued by account access");
            }
            entities.add(handle.writableEntity(repository));
        }
        repository.flushAllLocked(entities);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit) {
        if (BlankIdentifierException.isBlank(courseCohortId)) {
            throw BlankIdentifierException.forCohort();
        }
        if (limit < 1 || limit > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("A batch size between 1 and 500 is required");
        }
        return repository.findAccountIds(courseCohortId, afterAccountId, limit);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAccountIds(UUID afterAccountId, int limit) {
        if (limit < 1 || limit > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("A batch size between 1 and 500 is required");
        }
        return repository.findAllAccountIds(afterAccountId, limit);
    }

    /** {@inheritDoc} */
    @Override
    public List<AccountReconciliationSnapshot> findReconciliationSnapshots(List<UUID> accountIds) {
        if (accountIds == null || accountIds.isEmpty() || accountIds.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Between 1 and 500 accounts are required");
        }
        return repository.findReconciliationSnapshots(accountIds);
    }
}
