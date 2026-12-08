package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Asks CoinsLedgerEntryEntity which sign each movement type admits, so a database test can check
 * that chk_coins_ledgers_amount_sign (a hand copy of validateSign, in the migration and in the H2
 * schema) agrees with it for every value of CoinMovementType. A movement type added to the enum
 * and to validateSign but not to the CHECK fails that test instead of every insert of that type.
 */
public final class CoinMovementSigns {

    /** Actor of the rows that need one: a manual grant and a reversal. */
    public static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
    /** Role stored with {@link #ACTOR}. */
    public static final ActorRole ROLE = ActorRole.ADMIN;
    /** Reason stored on the rows that require one. */
    public static final String NOTE = "sign check";

    private CoinMovementSigns() {
    }

    /**
     * Whether the entity accepts an amount of that sign for that movement type.
     * @param movement movement type
     * @param signum 1 for a positive amount, -1 for a negative one
     * @return true when CoinsLedgerEntryEntity.record builds the entry
     */
    public static boolean entityAccepts(CoinMovementType movement, int signum) {
        try {
            entry(UUID.randomUUID(), movement, signum, UUID.randomUUID());
            return true;
        } catch (InvalidLedgerAmountException rejected) {
            return false;
        }
    }

    /**
     * An entry of that type and sign with the fields its type requires: actor, role and reason on a
     * manual grant and a reversal, and the original only on a reversal.
     * @param account owner account
     * @param movement movement type
     * @param signum 1 or -1
     * @param original entry it reverses; used only by a COINS_REVERSAL
     * @return transient entry
     */
    public static CoinsLedgerEntryEntity entry(UUID account, CoinMovementType movement, int signum,
                                               UUID original) {
        BigDecimal amount = BigDecimal.valueOf(signum).setScale(2);
        boolean reversal = movement == CoinMovementType.COINS_REVERSAL;
        boolean withActor = reversal || movement.isManualGrant();
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), account, amount, amount, movement,
                UUID.randomUUID().toString(), reversal ? original : null, withActor ? ACTOR : null,
                withActor ? ROLE : null, withActor ? NOTE : null, "system");
    }
}
