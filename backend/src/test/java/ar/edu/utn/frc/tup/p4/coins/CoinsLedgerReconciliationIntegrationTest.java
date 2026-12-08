package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.CoinsWriteIntegrationConfiguration;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 reconciliation: consistent accounts, a drifted cache, and cohort batching. */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinsLedgerReconciliationIntegrationTest {

    private final CoinsCreditService creditService;
    private final BalanceReconciliationService reconciliationService;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    CoinsLedgerReconciliationIntegrationTest(CoinsCreditService credit, BalanceReconciliationService reconciliation,
                                             CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                             PlatformTransactionManager manager, DataSource dataSource) {
        this.creditService = credit;
        this.reconciliationService = reconciliation;
        this.accounts = portDoubles;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void resetDoubles() {
        accounts.clear();
    }

    @Test
    void reconcileAccountMatchesRealBalanceAndLedgerSum() {
        UUID account = seededActiveAccount(BigDecimal.ZERO, "cohort-1");
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1", new BigDecimal("25.50")));

        AccountReconciliationResult result = reconciliationService.reconcileAccount(account);

        assertEquals(0, new BigDecimal("25.50").compareTo(result.observedBalance()));
        assertEquals(0, new BigDecimal("25.50").compareTo(result.reconstructedBalance()));
        assertTrue(result.isConsistent());
    }

    @Test
    void reconcileAccountDetectsADriftedCachedBalanceWithoutCorrectingIt() {
        UUID account = seededActiveAccount(BigDecimal.ZERO, "cohort-1");
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1", new BigDecimal("25.50")));
        accounts.seed(account, "student-1", "cohort-1", true, new BigDecimal("999.99"));

        AccountReconciliationResult result = reconciliationService.reconcileAccount(account);

        assertFalse(result.isConsistent());
        assertEquals(0, new BigDecimal("999.99").compareTo(result.observedBalance()));
        assertEquals(0, new BigDecimal("25.50").compareTo(result.reconstructedBalance()));
        assertEquals(0, new BigDecimal("974.49").compareTo(result.difference()));
        assertEquals(0, new BigDecimal("999.99").compareTo(accounts.balanceOf(account)));
    }

    @Test
    void reconcileCohortPagesThroughEveryAccountOfTheCohortOnly() {
        UUID accountA = seededActiveAccount(BigDecimal.ZERO, "cohort-1");
        UUID accountB = seededActiveAccount(BigDecimal.ZERO, "cohort-1");
        UUID otherCohortAccount = seededActiveAccount(BigDecimal.ZERO, "cohort-2");
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-1", accountA, "challenge-1", new BigDecimal("10.00")));
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-2", accountB, "challenge-2", new BigDecimal("20.00")));
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-3", otherCohortAccount, "challenge-3",
                        new BigDecimal("30.00")));

        CohortReconciliationReport report = reconciliationService.reconcileCohort("cohort-1", 1);

        assertEquals("cohort-1", report.courseCohortId());
        assertEquals(2, report.results().size());
        assertEquals(0, report.failures().size());
        assertTrue(report.results().stream().allMatch(AccountReconciliationResult::isConsistent));
        assertTrue(report.results().stream().noneMatch(r -> r.accountId().equals(otherCohortAccount)));
    }

    @Test
    void reconcileAllVisitsTheAccountsOfEveryCohort() {
        UUID accountA = seededActiveAccount(BigDecimal.ZERO, "cohort-1");
        UUID accountB = seededActiveAccount(BigDecimal.ZERO, "cohort-2");
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-1", accountA, "challenge-1", new BigDecimal("10.00")));
        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-2", accountB, "challenge-2", new BigDecimal("20.00")));
        accounts.seed(accountB, "student-1", "cohort-2", true, new BigDecimal("25.00"));

        CoinsReconciliationRunSummary summary = reconciliationService.reconcileAll(1);

        assertEquals(2, summary.checkedAccounts());
        assertEquals(1, summary.consistentAccounts());
        assertEquals(1, summary.discrepancyAccounts());
        assertEquals(List.of(accountB), summary.flaggedAccountIds());
        assertEquals(0, new BigDecimal("25.00").compareTo(accounts.balanceOf(accountB)), "nothing is corrected");
    }

    private UUID seededActiveAccount(BigDecimal balance, String cohort) {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", cohort, true, balance);
        jdbc.update("insert into student_accounts (id) values (?)", account);
        return account;
    }
}
