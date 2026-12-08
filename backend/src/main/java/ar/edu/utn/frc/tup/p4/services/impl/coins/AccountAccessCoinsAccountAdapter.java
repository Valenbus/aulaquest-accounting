package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsBalanceSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Real {@link CoinsAccountPort} over Persona 1's {@link AccountAccessService}.
 * Locking, the MANDATORY transaction rule and the canonical account
 * exceptions come from that service unchanged; only the handle is adapted.
 */
@Component
@RequiredArgsConstructor
public class AccountAccessCoinsAccountAdapter implements CoinsAccountPort {

    /** Persona 1's account access, the only owner of student_accounts. */
    private final AccountAccessService accountAccess;

    /** {@inheritDoc} */
    @Override
    public CoinsAccountHandle findById(UUID accountId) {
        return new StudentAccountCoinsHandle(accountAccess.findById(accountId));
    }

    /** {@inheritDoc} */
    @Override
    public CoinsAccountHandle lockById(UUID accountId) {
        return new StudentAccountCoinsHandle(accountAccess.lockById(accountId));
    }

    /** {@inheritDoc} */
    @Override
    public void saveLocked(CoinsAccountHandle lockedAccount) {
        if (!(lockedAccount instanceof StudentAccountCoinsHandle handle)) {
            throw new IllegalStateException("Coins account handle was not issued by this adapter");
        }
        accountAccess.saveLocked(handle.delegate());
    }

    /** {@inheritDoc} */
    @Override
    public void saveAllLocked(List<CoinsAccountHandle> lockedAccounts) {
        List<StudentAccount> delegates = new ArrayList<>(lockedAccounts.size());
        for (CoinsAccountHandle lockedAccount : lockedAccounts) {
            if (!(lockedAccount instanceof StudentAccountCoinsHandle handle)) {
                throw new IllegalStateException("Coins account handle was not issued by this adapter");
            }
            delegates.add(handle.delegate());
        }
        accountAccess.saveAllLocked(delegates);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit) {
        return accountAccess.findAccountIdsByCohort(courseCohortId, afterAccountId, limit);
    }

    /** {@inheritDoc} */
    @Override
    public List<UUID> findAccountIds(UUID afterAccountId, int limit) {
        return accountAccess.findAccountIds(afterAccountId, limit);
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsBalanceSnapshot> findBalanceSnapshots(List<UUID> accountIds) {
        return accountAccess.findReconciliationSnapshots(accountIds).stream()
                .map(snapshot -> new CoinsBalanceSnapshot(snapshot.accountId(), snapshot.studentId(),
                        snapshot.courseCohortId(), snapshot.totalBalance()))
                .toList();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<UUID> findAccountIdByKey(String studentId, String courseCohortId) {
        return accountAccess.findOptionalByKey(new AccountKey(studentId, courseCohortId))
                .map(StudentAccount::getAccountId);
    }
}
