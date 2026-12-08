package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Documents and verifies {@link StudentAccountFixtures} against real MySQL 8: every
 * other domain's integration test (coins, holds, items) should be able to copy this
 * usage as-is instead of reinventing account setup. Runs person 1's real
 * {@code AccountAccessService} — nothing here is a test double. Accounts are created
 * through the inherited {@code createAccount}, which delegates to the fixture under
 * test and deletes them afterwards.
 */
class StudentAccountFixturesIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    @Test
    void createAccountPersistsAZeroStateAccountWithARandomKey() {
        StudentAccountFixtures.CreatedAccount created = createAccount(account -> { });

        StudentAccount persisted = transactionTemplate.execute(status -> accountAccess.findByKey(created.key()));

        assertThat(persisted.getAccountId()).isEqualTo(created.accountId());
        assertThat(persisted.getTotalBalance()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(persisted.getCurrentLives()).isZero();
    }

    @Test
    void createAccountWithCustomizerPersistsTheRequestedState() {
        StudentAccountFixtures.CreatedAccount created = createAccount(account -> {
            entityOf(account).setTotalBalance(new BigDecimal("500.00"));
            entityOf(account).setCurrentLives(3);
        });

        StudentAccount persisted = transactionTemplate.execute(
                status -> accountAccess.findById(created.accountId()));

        assertThat(persisted.getTotalBalance()).isEqualByComparingTo(new BigDecimal("500.00"));
        assertThat(persisted.getCurrentLives()).isEqualTo(3);
    }

    @Test
    void createAccountWithAnExplicitKeyIsFindableByThatKey() {
        AccountKey key = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());

        StudentAccountFixtures.CreatedAccount created = createAccount(key, account -> { });

        assertThat(created.key()).isEqualTo(key);
        StudentAccount persisted = transactionTemplate.execute(status -> accountAccess.findByKey(key));
        assertThat(persisted.getAccountId()).isEqualTo(created.accountId());
    }
}
