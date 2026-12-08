package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every ledger movement is classified exactly once in the economy summary: a coins movement is
 * earned or spent, so that earned - spent stays the sum of totalBalance, and a lives movement is a
 * loss, undoes a loss or neither, so that lost_total follows totalLivesLost. A new movement type
 * fails here until it is classified. The reversals count on the side of the entry they reverse.
 */
class CourseEconomyMovementClassificationTest {

    @Test
    void everyCoinsMovementButTheReversalIsEitherEarnedOrSpent() {
        Set<CoinMovementType> classified = EnumSet.noneOf(CoinMovementType.class);
        List<Object> twice = new ArrayList<>();
        addAll(classified, JpaCourseEconomyRepository.COIN_EARNINGS, twice);
        addAll(classified, JpaCourseEconomyRepository.COIN_DEBITS, twice);

        assertEquals(List.of(), twice);
        assertEquals(EnumSet.complementOf(EnumSet.of(CoinMovementType.COINS_REVERSAL)), classified);
    }

    // #453: a losing bid that pays is coins spent in Market, like a won auction.
    @Test
    void aLosingBidDebitIsSpent() {
        assertTrue(JpaCourseEconomyRepository.COIN_DEBITS.contains(CoinMovementType.AUCTION_LOSING_BID_DEBIT));
    }

    @Test
    void everyLivesMovementButTheReversalIsALossAnUndoOrNeither() {
        Set<LifeMovementType> classified = EnumSet.noneOf(LifeMovementType.class);
        List<Object> twice = new ArrayList<>();
        addAll(classified, JpaCourseEconomyRepository.LIFE_LOSSES, twice);
        addAll(classified, JpaCourseEconomyRepository.LIFE_LOSS_UNDOS, twice);
        addAll(classified, JpaCourseEconomyRepository.LIFE_NOT_LOSSES, twice);

        assertEquals(List.of(), twice);
        assertEquals(EnumSet.complementOf(EnumSet.of(LifeMovementType.LIFE_REVERSAL)), classified);
    }

    private static <T> void addAll(Set<T> classified, List<T> types, List<Object> twice) {
        for (T type : types) {
            if (!classified.add(type)) {
                twice.add(type);
            }
        }
    }
}
