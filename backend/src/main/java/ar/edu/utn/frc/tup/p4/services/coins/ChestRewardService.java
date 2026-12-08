package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;

import java.math.BigDecimal;
import java.util.UUID;

/** Credits the reward of a chest win. Touches only the coins of the account. */
@SuppressWarnings("PMD.CommentSize")
public interface ChestRewardService {

    /**
     * Credits the reward once per attempt, in the account of the current organization.
     * @param studentId student who won
     * @param courseId cohort of the account
     * @param attemptId unique chest attempt
     * @param amount positive amount, already validated by the caller service
     * @param serviceId calling service, for the audit line
     * @return the credit, new or the one an earlier request wrote
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.ChestAttemptConflictException
     *         when the attempt was used with other data
     */
    ChestRewardResponse credit(String studentId, String courseId, UUID attemptId, BigDecimal amount,
                               String serviceId);
}
