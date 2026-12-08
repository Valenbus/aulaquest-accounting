package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static ar.edu.utn.frc.tup.p4.shared.TransactionPhase.ATTEMPT;
import static ar.edu.utn.frc.tup.p4.shared.TransactionPhase.FIX;
import static ar.edu.utn.frc.tup.p4.shared.TransactionPhase.ORDER;
import static ar.edu.utn.frc.tup.p4.shared.TransactionPhase.STANDALONE;
import static ar.edu.utn.frc.tup.p4.shared.TransactionPhase.UNDO;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Phase of every coins, lives and item movement (tpi-accounting#456). The table is the one of the
 * professor's movements in the front ({@code movement-transactions.ts}, {@code PHASES}), except the
 * chest prize, which is the minigame of Roadmap and joins no order (decision of 2026-11-07). A new
 * movement does not compile until it states its phase; this test also asks for its row here.
 */
class TransactionPhaseTest {

    private static final Map<String, TransactionPhase> COINS = Map.ofEntries(
            Map.entry("DIRECT_PURCHASE_DEBIT", ORDER),
            Map.entry("AUCTION_WIN_DEBIT", ORDER),
            Map.entry("AUCTION_LOSING_BID_DEBIT", ORDER),
            Map.entry("COLLECTIVE_PURCHASE_DEBIT", ORDER),
            Map.entry("COLLECTIVE_FORFEIT_DEBIT", ORDER),
            Map.entry("CHEST_COIN_PRIZE_CREDIT", ORDER),
            Map.entry("CASINO_BUY_IN_DEBIT", ORDER),
            Map.entry("CASINO_PAYOUT_CREDIT", ORDER),
            Map.entry("CHALLENGE_CREDIT", ATTEMPT),
            Map.entry("CHALLENGE_BONUS_CREDIT", ATTEMPT),
            Map.entry("CHALLENGE_ADJUSTMENT_CREDIT", FIX),
            Map.entry("CHALLENGE_ADJUSTMENT_DEBIT", FIX),
            Map.entry("COINS_REVERSAL", UNDO),
            Map.entry("CHEST_REWARD_CREDIT", STANDALONE),
            Map.entry("MANUAL_GRANT_CREDIT", STANDALONE),
            Map.entry("MANUAL_GRANT_DEBIT", STANDALONE));

    private static final Map<String, TransactionPhase> LIVES = Map.of(
            "LIFE_PURCHASE_CREDIT", ORDER,
            "CHALLENGE_DEDUCT", ATTEMPT,
            "CHALLENGE_RECOVERY_CREDIT", ATTEMPT,
            "CHALLENGE_LOSS_ADJUSTMENT_DEBIT", FIX,
            "CHALLENGE_LOSS_ADJUSTMENT_CREDIT", FIX,
            "CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT", FIX,
            "CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT", FIX,
            "LIFE_REVERSAL", UNDO,
            "INITIAL_CREDIT", STANDALONE);

    private static final Map<String, TransactionPhase> ITEMS = Map.of(
            "ACQUIRED", ORDER,
            "RESERVED", ATTEMPT,
            "RELEASED", ATTEMPT,
            "RESOLVED", ATTEMPT,
            "RECTIFICATION_SPENT", FIX,
            "RECTIFICATION_RESTORED", FIX,
            "REVOKED", UNDO,
            "CHARGE_RESTORED", UNDO,
            "EXPIRED", STANDALONE);

    @Test
    void everyCoinsMovementHasThePhaseOfTheProfessorTable() {
        for (CoinMovementType type : CoinMovementType.values()) {
            assertEquals(COINS.get(type.name()), type.transactionPhase(), type.name());
        }
        assertEquals(COINS.size(), CoinMovementType.values().length, "one row per movement");
    }

    @Test
    void everyLivesMovementHasThePhaseOfTheProfessorTable() {
        for (LifeMovementType type : LifeMovementType.values()) {
            assertEquals(LIVES.get(type.name()), type.transactionPhase(), type.name());
        }
        assertEquals(LIVES.size(), LifeMovementType.values().length, "one row per movement");
    }

    @Test
    void everyItemTransitionHasThePhaseOfTheProfessorTable() {
        for (ItemTransitionType type : ItemTransitionType.values()) {
            assertEquals(ITEMS.get(type.name()), type.transactionPhase(), type.name());
        }
        assertEquals(ITEMS.size(), ItemTransitionType.values().length, "one row per transition");
    }
}
