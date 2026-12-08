package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * One CHALLENGE_CREDIT per attempt and per account, against MySQL: the guard of the
 * credit service and, below it, the unique index uq_coins_ledgers_challenge_credit.
 * The index is a functional one, so it has no equivalent in the H2 mirror.
 */
@TestPropertySource(properties = "app.coins.writer.enabled=true")
class CoinsChallengeCreditOnceMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final String ATTEMPT = "attempt-once";

    @Autowired
    private CoinsCreditService creditService;

    @Autowired
    private CoinsLedgerRepository ledgerRepository;

    @Test
    @DisplayName("a second credit of the same attempt with another eventId is rejected and changes nothing")
    void secondCreditOfTheSameAttemptIsRejected() {
        UUID accountId = newAccount();
        credit(accountId, ATTEMPT);

        assertThrows(ChallengeCreditAlreadyAppliedException.class, () -> credit(accountId, ATTEMPT));

        assertEquals(1, ledgerRows(accountId));
        assertEquals(0, new BigDecimal("30.00").compareTo(persistedBalance(accountId)));
        assertEquals(1, outboxRows(accountId));
    }

    @Test
    @DisplayName("two different attempts of the same account both credit")
    void differentAttemptsBothCredit() {
        UUID accountId = newAccount();
        credit(accountId, ATTEMPT);
        credit(accountId, "attempt-other");

        assertEquals(2, ledgerRows(accountId));
        assertEquals(0, new BigDecimal("60.00").compareTo(persistedBalance(accountId)));
    }

    @Test
    @DisplayName("the unique index rejects two CHALLENGE_CREDIT of the same attempt in the same account")
    void indexRejectsTheSameAttemptTwiceInTheSameAccount() {
        UUID accountId = newAccount();
        insert(entry(accountId, CoinMovementType.CHALLENGE_CREDIT, "30.00", ATTEMPT, null));

        assertThrows(DataIntegrityViolationException.class,
                () -> insert(entry(accountId, CoinMovementType.CHALLENGE_CREDIT, "30.00", ATTEMPT, null)));
        assertEquals(1, ledgerRows(accountId));
    }

    @Test
    @DisplayName("the same attempt in another account, or with another movement type, does not collide")
    void indexIgnoresOtherAccountsAndOtherMovementTypes() {
        UUID first = newAccount();
        UUID second = newAccount();
        UUID original = UUID.randomUUID();
        insert(entry(first, CoinMovementType.CHALLENGE_CREDIT, "30.00", ATTEMPT, null, original));
        insert(entry(second, CoinMovementType.CHALLENGE_CREDIT, "30.00", ATTEMPT, null));
        insert(entry(first, CoinMovementType.DIRECT_PURCHASE_DEBIT, "-5.00", ATTEMPT, null));
        insert(entry(first, CoinMovementType.COINS_REVERSAL, "-30.00", ATTEMPT, original));

        assertEquals(3, ledgerRows(first));
        assertEquals(1, ledgerRows(second));
    }

    private UUID newAccount() {
        return createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private void credit(UUID accountId, String attempt) {
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), accountId, attempt, new BigDecimal("30.00")));
    }

    private void insert(CoinsLedgerEntryEntity entry) {
        transactionTemplate.executeWithoutResult(status -> ledgerRepository.insert(entry));
    }

    private CoinsLedgerEntryEntity entry(UUID accountId, CoinMovementType type, String amount, String reference,
                                         UUID reversionOf) {
        return entry(accountId, type, amount, reference, reversionOf, UUID.randomUUID());
    }

    private CoinsLedgerEntryEntity entry(UUID accountId, CoinMovementType type, String amount, String reference,
                                         UUID reversionOf, UUID id) {
        BigDecimal value = new BigDecimal(amount);
        boolean reversal = type == CoinMovementType.COINS_REVERSAL;
        UUID actor = reversal ? UUID.fromString(USER) : null;
        return CoinsLedgerEntryEntity.record(id, accountId, value, value, type, reference,
                reversionOf, actor, reversal ? ActorRole.ADMIN : null, reversal ? "audit reason" : null,
                "system");
    }
}
