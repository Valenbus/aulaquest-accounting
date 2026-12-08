package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;

/** Coins a professor or an admin moves by hand in a cohort. */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public interface CoinGrantService {

    /**
     * Authorizes, validates and runs one operation. A retry with the same grant id answers the
     * first result and writes nothing.
     * @param courseId cohort of the operation
     * @param request what was asked
     * @return the result and whether it comes from an earlier request
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException if refused: nothing written
     */
    CoinGrantOutcome grant(String courseId, CoinGrantRequest request);

    /**
     * Tells an authorized caller what is enabled.
     * @param courseId cohort to ask about
     * @return the configuration in force
     */
    CoinGrantPolicyResponse policy(String courseId);
}
