package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A CHALLENGE_COMPLETED as read by {@link ChallengeClosurePayloadReader}: valid
 * when {@code invalidFields} is empty.
 * @param identity identity of the closure
 * @param invalidFields invalid fields in the fixed order, never repeated
 * @param challengeType type, null when invalid
 * @param verdict verdict, null when invalid
 * @param coins amount to hand to the settlement, zero by default; null in an approved
 *              attempt without an amount
 * @param subtractLive flag read, false when absent or not a boolean
 * @param addLive flag read, false when absent or not a boolean
 * @param itemIds items spent, empty by default
 * @param unreadableFlags names of the flags that came with a type that is not boolean
 * @param bonusCoins part of the coins that came from bonuses, zero when absent or unreadable
 * @param bonusesUnreadable whether resources.bonuses came but could not be read
 */
@SuppressWarnings("PMD.CommentSize")
record ChallengeClosure(ChallengeClosurePayloadReader.Identity identity, List<String> invalidFields,
                        ChallengeType challengeType, AttemptStatus verdict, BigDecimal coins,
                        boolean subtractLive, boolean addLive, List<UUID> itemIds,
                        List<String> unreadableFlags, BigDecimal bonusCoins, boolean bonusesUnreadable) {

    boolean isValid() {
        return invalidFields.isEmpty();
    }
}
