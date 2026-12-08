package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import java.util.Collection;
import java.util.Map;

/**
 * Asks the Challenge Engine, through the Gateway, whether attempts ended.
 */
public interface EngineAttemptStatusClient {

    /**
     * Asks about the attempts in batches. A batch whose answer is invalid is
     * logged and left out, so its attempts are not in the result.
     * @param attemptIds attempt ids (Accounting's challengeId)
     * @return the rows by the id that was asked, only for valid batches
     * @throws ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException
     *         if the engine cannot be reached or refuses the call
     */
    Map<String, EngineAttemptStatus> statusOf(Collection<String> attemptIds);
}
