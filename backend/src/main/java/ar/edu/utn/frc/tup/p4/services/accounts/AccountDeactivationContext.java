package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;

import java.util.Objects;

/**
 * Why an account is being deactivated and who asked for it, so that each resource
 * owner can audit its own release with the right actor.
 * @param reason deletion reason the account gets once its resources are released
 * @param eventId eventId of the Courses event that asked for it, or null for the archive job
 * @param producer producer of that event, or null for the archive job
 */
public record AccountDeactivationContext(AccountDeletionReason reason, String eventId, String producer) {

    /**
     * Requires the reason.
     * @param reason deletion reason, never null
     * @param eventId eventId, or null
     * @param producer producer, or null
     */
    public AccountDeactivationContext {
        Objects.requireNonNull(reason, "reason");
    }

    /**
     * A STUDENT_UNENROLLED of Courses.
     * @param eventId eventId of the unenrollment
     * @param producer producer of the unenrollment
     * @return the context
     */
    public static AccountDeactivationContext unenrolled(String eventId, String producer) {
        return new AccountDeactivationContext(AccountDeletionReason.STUDENT_UNENROLLED, eventId, producer);
    }

    /**
     * The archive job of a cohort. It runs on its own (it also resumes after a
     * restart) and does not keep the producer of the archive event. It keeps
     * the eventId (cohort_archive_jobs), but does not pass it down yet.
     * @return the context
     */
    public static AccountDeactivationContext archived() {
        return new AccountDeactivationContext(AccountDeletionReason.COURSE_ARCHIVED, null, null);
    }
}
