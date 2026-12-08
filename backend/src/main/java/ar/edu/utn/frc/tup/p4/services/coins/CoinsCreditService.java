package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Coins credit service invoked by person 7 inside the challenge liquidation.
 * The caller owns the transaction and idempotency; this service joins them and
 * never performs its own commit.
 */
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: @throws are Persona 7's contract
public interface CoinsCreditService {

    /**
     * Adds one challenge credit to totalBalance and records CHALLENGE_CREDIT.
     * Joins the orchestrator's transaction, which owns idempotency.
     * @param eventId ATTEMPT_CORRECTED liquidation, for correlation only
     * @param accountId owner account, resolved by the orchestrator
     * @param challengeId business reference stored as sourceReferenceId
     * @param coinsAwarded positive exact magnitude to award
     * @return the persisted credit entry
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException
     *         when coinsAwarded is not positive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when the account does not exist
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is inactive
     */
    CoinsLedgerEntryEntity applyChallengeCredit(String eventId, UUID accountId, String challengeId,
                                                BigDecimal coinsAwarded);

    /**
     * Same as the credit without bonuses, but splits it in two entries of the same
     * attempt (#585): CHALLENGE_CREDIT for what is left and CHALLENGE_BONUS_CREDIT for the
     * bonuses, which are a part of the total, never added on top. Zero bonuses is the
     * plain credit; bonuses equal to the total leave only the bonus entry.
     * @param eventId liquidation event, for correlation only
     * @param accountId owner account, resolved by the orchestrator
     * @param challengeId business reference stored as sourceReferenceId
     * @param coinsAwarded positive exact total to award, bonuses included
     * @param bonusCoins part of the total that came from bonuses, zero to the total
     * @return the first persisted entry: the credit, or the bonus when it is the only one
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException
     *         when the total is not positive or the bonuses are negative or above it
     */
    CoinsLedgerEntryEntity applyChallengeCredit(String eventId, UUID accountId, String challengeId,
                                                BigDecimal coinsAwarded, BigDecimal bonusCoins);
}
