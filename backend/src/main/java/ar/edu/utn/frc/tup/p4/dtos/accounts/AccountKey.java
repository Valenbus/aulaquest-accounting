package ar.edu.utn.frc.tup.p4.dtos.accounts;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;

/**
 * Identifies one student's account in one academic cohort.
 * External identifiers are opaque strings until the transport contract is agreed.
 * @param studentId exact external student identifier
 * @param courseCohortId exact external cohort identifier; courseId in HTTP routes
 */
public record AccountKey(String studentId, String courseCohortId) {

    /**
     * Rejects missing identifiers without normalizing or converting their values.
     * Over HTTP that is a 400; it is still an IllegalArgumentException for the
     * Kafka readers that build a key.
     * @param studentId exact external student identifier
     * @param courseCohortId exact external cohort identifier
     */
    public AccountKey {
        if (BlankIdentifierException.isBlank(studentId) || BlankIdentifierException.isBlank(courseCohortId)) {
            throw BlankIdentifierException.forAccount(studentId, courseCohortId);
        }
    }
}
