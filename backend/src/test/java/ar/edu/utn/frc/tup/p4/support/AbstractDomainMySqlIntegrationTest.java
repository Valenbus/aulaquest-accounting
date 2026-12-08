package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Shared fixture for domain tests that run their real adapters against MySQL.
 * Accounts are created through {@link StudentAccountFixtures}, the one way to
 * build a test account (Persona 1's own contract, never SQL). The
 * container is shared across every subclass in the whole test run, so each
 * test deletes what it created; those DELETEs are exclusive to the fixture,
 * never something the application itself does.
 * <p>Nothing here is specific to any one domain: account creation and event
 * tracking are generic, and {@link #deleteDomainData} is a no-op by default.
 * A domain that writes its own rows tied to the account (a ledger, holds, an
 * inventory) overrides it to clean those up before the account itself is
 * deleted; one that only uses the account and the shared outbox/idempotency
 * tables needs no override at all.
 */
public abstract class AbstractDomainMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    protected AccountAccessService accountAccess;

    @Autowired
    protected TransactionTemplate transactionTemplate;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> registeredEvents = new ArrayList<>();

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : registeredEvents) {
            jdbcTemplate.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        for (UUID account : createdAccounts) {
            jdbcTemplate.update("DELETE FROM challenge_life_outcomes WHERE account_id = ?", account.toString());
            deleteDomainData(account);
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        registeredEvents.clear();
        createdAccounts.clear();
    }

    /**
     * Deletes this domain's own rows for an account this test created, called
     * before the account row itself is deleted (FKs are RESTRICT). No-op by
     * default.
     * @param accountId account created by {@link #createAccount}, about to be deleted
     */
    protected void deleteDomainData(UUID accountId) {
    }

    /**
     * @param studentId external student id, at most 36 characters
     * @param cohort external cohort id, at most 36 characters
     * @return the id of a new active account
     */
    protected UUID createAccount(String studentId, String cohort) {
        return createAccount(new AccountKey(studentId, cohort), account -> { }).accountId();
    }

    /**
     * Creates an account with random identifiers, applying {@code customizer} to it before
     * it is persisted. See {@link StudentAccountFixtures} for what that does and does not
     * write to the ledgers.
     * @param customizer mutation applied to the locked handle before it is saved
     * @return the created account's id and key
     */
    protected StudentAccountFixtures.CreatedAccount createAccount(Consumer<StudentAccount> customizer) {
        return createAccount(new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString()), customizer);
    }

    /**
     * @param key exact student/cohort pair to use
     * @param customizer mutation applied to the locked handle before it is saved
     * @return the created account's id and key
     */
    protected StudentAccountFixtures.CreatedAccount createAccount(AccountKey key,
                                                                  Consumer<StudentAccount> customizer) {
        StudentAccountFixtures.CreatedAccount created = transactionTemplate.execute(status ->
                StudentAccountFixtures.createAccount(accountAccess, key, customizer));
        createdAccounts.add(created.accountId());
        return created;
    }

    /**
     * @param eventId an event id the test registers in processed_events, deleted afterwards
     * @return the same event id
     */
    protected String trackEvent(String eventId) {
        registeredEvents.add(eventId);
        return eventId;
    }
}
