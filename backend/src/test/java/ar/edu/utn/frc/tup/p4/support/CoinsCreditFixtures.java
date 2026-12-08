package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Reusable person 2 fixture: credits real coins for a challenge on an existing
 * account, for integration tests that need a genuine {@code CHALLENGE_CREDIT}
 * ledger entry (and its outbox event) before exercising another domain
 * (reversal, history, challenge resolution).
 * <p>Goes through the real {@link CoinsCreditService#applyChallengeCredit} —
 * the same entry point person 7's liquidation uses — never a raw {@code INSERT}
 * into {@code coins_ledgers}, so the fixture exercises the same invariants
 * (account locked and validated first, balance and ledger updated together)
 * as production. Requires {@code app.coins.writer.enabled=true} on the test,
 * and an already-open, writable transaction (this service joins the caller's,
 * it never opens its own): call this from inside the same
 * {@code TransactionTemplate} block the test already opens for its own setup,
 * the same way {@link StudentAccountFixtures} works.
 */
public final class CoinsCreditFixtures {

    private CoinsCreditFixtures() {
    }

    /**
     * Credits {@code coinsAwarded} for {@code challengeId}, with a random eventId.
     * @param service real {@link CoinsCreditService} bean, injected by the test
     * @param accountId account to credit, not yet locked by the caller
     * @param challengeId challenge the credit is attributed to
     * @param coinsAwarded positive exact magnitude to award
     * @return the persisted {@code CHALLENGE_CREDIT} entry
     */
    public static CoinsLedgerEntryEntity creditChallengeCoins(CoinsCreditService service, UUID accountId,
                                                              String challengeId, BigDecimal coinsAwarded) {
        return creditChallengeCoins(service, UUID.randomUUID().toString(), accountId, challengeId, coinsAwarded);
    }

    /**
     * Same as {@link #creditChallengeCoins(CoinsCreditService, UUID, String, BigDecimal)},
     * with a caller-chosen {@code eventId} — for tests that need to correlate the credit
     * with a specific liquidation event.
     * @param service real {@link CoinsCreditService} bean, injected by the test
     * @param eventId liquidation event this credit is attributed to
     * @param accountId account to credit, not yet locked by the caller
     * @param challengeId challenge the credit is attributed to
     * @param coinsAwarded positive exact magnitude to award
     * @return the persisted {@code CHALLENGE_CREDIT} entry
     */
    public static CoinsLedgerEntryEntity creditChallengeCoins(CoinsCreditService service, String eventId,
                                                              UUID accountId, String challengeId,
                                                              BigDecimal coinsAwarded) {
        return service.applyChallengeCredit(eventId, accountId, challengeId, coinsAwarded);
    }
}
