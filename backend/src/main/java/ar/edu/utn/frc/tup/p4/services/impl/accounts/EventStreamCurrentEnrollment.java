package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CurrentEnrollmentPort;
import lombok.NoArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Local CurrentEnrollmentPort (decision 2026-09-27): Courses has no endpoint to read one
 * enrollment, and STUDENT_ENROLLED already carries everything the account needs. The event is
 * trusted as current; what this adapter cannot see is still caught by the lifecycle service:
 * a different active enrollmentId raises AccountEnrollmentConflictException (and ends in the DLT),
 * and a closed cohort is rejected by CohortEnrollmentGuardPort.
 * Courses keys enrollment events by enrollmentId. Different enrollments of the same account
 * can therefore arrive out of order; the lifecycle checks above remain necessary.
 */
@Service
@NoArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class EventStreamCurrentEnrollment implements CurrentEnrollmentPort {

    @Override
    public void requireCurrent(AccountKey key, String enrollmentId) {
        // Nothing to verify locally: see class comment.
    }
}
