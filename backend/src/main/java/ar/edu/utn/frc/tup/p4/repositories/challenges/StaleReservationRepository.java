package ar.edu.utn.frc.tup.p4.repositories.challenges;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Read-only query of the reservations of challenge attempts that may be stuck.
 * It lists across accounts and organizations on purpose: the job that uses it
 * is not "the account of a student".
 */
public interface StaleReservationRepository {

    /**
     * An attempt with something reserved, in one account.
     * @param accountId account that holds the reservation
     * @param challengeId attempt id of the engine
     * @param organizationId organization of the account, from its row
     */
    record Candidate(UUID accountId, String challengeId, String organizationId) {
    }

    // Age: a PENDING life hold by created_datetime; RESERVED items without a
    // PENDING hold by their RESERVED transition. The limit is shared out
    // turn by turn between organizations, oldest first inside each one.
    /**
     * Attempts whose reservation is older than the cut, without repeats.
     * @param cut UTC instant; only reservations made before it
     * @param limit most candidates to return
     * @param offset candidates to skip, in the same order, to read the next page
     * @return the candidates
     */
    List<Candidate> findOlderThan(LocalDateTime cut, int limit, int offset);
}
