package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Reusable person 1 fixture: creates a real, persisted {@code StudentAccount} for
 * integration tests that need one before exercising another domain (coins, holds,
 * items). Always goes through {@link AccountAccessService#create} +
 * {@link AccountAccessService#saveLocked} — the same path
 * {@code AccountLifecycleServiceImpl} uses for {@code StudentEnrolledEvent}, never a raw
 * {@code INSERT} — so the fixture exercises the same invariants (UUID id, audit columns,
 * zero-state) as production.
 * <p><b>Not a faithful copy of enrollment.</b> It does not apply {@code initialLives.initialize}
 * (a fresh account starts with zero lives, not the configured initial ones), and the
 * customizer sets balance or lives directly on the account without writing any ledger entry.
 * An account built with a customized balance therefore does not reconcile against its
 * ledger: do not use this fixture in reconciliation tests. Give those a real credit
 * ({@link CoinsCreditFixtures}) instead.
 * <p>{@code create} requires an already-open, writable transaction (MANDATORY
 * propagation, see {@link AccountAccessService}). Call these methods from inside the
 * same {@code TransactionTemplate} block the test already opens for its own setup, the
 * same way {@code HoldCommandsMySqlIntegrationTest} does today. Tests extending
 * {@link AbstractDomainMySqlIntegrationTest} get this through its {@code createAccount}, which
 * also deletes the account afterwards.
 */
public final class StudentAccountFixtures {

    /** {@code created_user}/{@code last_updated_user} for fixture writes; no real person is behind them. */
    public static final String SYSTEM_USER = "11111111-1111-1111-1111-111111111111";

    private StudentAccountFixtures() {
    }

    /**
     * Creates a zero-state account with random student/cohort identifiers.
     * @param accounts real {@link AccountAccessService} bean, injected by the test
     * @return the created account's id and key
     */
    public static CreatedAccount createAccount(AccountAccessService accounts) {
        return createAccount(accounts, randomKey(), account -> { });
    }

    /**
     * Creates an account with random identifiers, applying {@code customizer} to the
     * locked handle before persisting it — for example
     * {@code entityOf(account).setTotalBalance(...)}, with {@link AccountState} —
     * so the test can start from a known non-zero state.
     * @param accounts real {@link AccountAccessService} bean, injected by the test
     * @param customizer mutation applied to the locked handle before {@code saveLocked}
     * @return the created account's id and key
     */
    public static CreatedAccount createAccount(AccountAccessService accounts, Consumer<StudentAccount> customizer) {
        return createAccount(accounts, randomKey(), customizer);
    }

    /**
     * Creates an account for a caller-chosen key, for tests that need to correlate
     * {@code studentId}/{@code courseCohortId} with another payload (for example a Kafka
     * event under test).
     * @param accounts real {@link AccountAccessService} bean, injected by the test
     * @param key exact student/cohort pair to use
     * @param customizer mutation applied to the locked handle before {@code saveLocked}
     * @return the created account's id and key
     */
    public static CreatedAccount createAccount(AccountAccessService accounts, AccountKey key,
                                                Consumer<StudentAccount> customizer) {
        StudentAccount account = accounts.create(key, UUID.randomUUID().toString(), SYSTEM_USER);
        customizer.accept(account);
        accounts.saveLocked(account);
        return new CreatedAccount(account.getAccountId(), key);
    }

    private static AccountKey randomKey() {
        return new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    /**
     * Identity of a fixture-created account: its internal id plus the external key used
     * to create it, for tests that need to correlate the two (for example to build a
     * command/event payload that carries {@code studentId}/{@code courseCohortId}).
     * @param accountId internal account identifier
     * @param key external student/cohort pair used to create the account
     */
    public record CreatedAccount(UUID accountId, AccountKey key) {
    }
}
