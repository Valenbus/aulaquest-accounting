package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * Registry of the closures of Motor that Accounting processed: one per
 * account and attempt. A second closure of the attempt, with another eventId,
 * throws AttemptAlreadySettledException or AttemptAlreadyAbortedException,
 * according to how the first one ended. It joins the transaction of the
 * closure (MANDATORY), called with the account already locked.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface ChallengeSettlementService {

    /**
     * Registers a CHALLENGE_COMPLETED of the attempt.
     * @param accountId account already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param challengeType challenge type informed by Motor
     * @param verdict verdict of the attempt
     * @param eventId eventId of the closure
     */
    void registerCompleted(UUID accountId, String challengeId, ChallengeType challengeType,
                           AttemptStatus verdict, String eventId);

    /**
     * Registers a CHALLENGE_ABORTED of the attempt.
     * @param accountId account already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param eventId eventId of the closure
     */
    void registerAborted(UUID accountId, String challengeId, String eventId);

    /**
     * Fails if the attempt already has a closure; does nothing if it has none.
     * Read only: it never writes the registry.
     * @param accountId account already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException
     *         when the first closure was a settlement
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException
     *         when the first closure was an abort
     */
    void requireNotClosed(UUID accountId, String challengeId);

    /**
     * Reads how the attempt was settled, with a locking read. Read only: it never writes.
     * @param accountId account already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the type and the verdict of the original CHALLENGE_COMPLETED
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException
     *         when the attempt has no closure, or its closure was an abort
     */
    SettledClosure requireSettled(UUID accountId, String challengeId);

    /**
     * Reads when the attempt was closed, without a lock. Read only: it never writes.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the creation instant of the closure row, empty if the attempt has none
     */
    Optional<LocalDateTime> findClosureDatetime(UUID accountId, String challengeId);
}
