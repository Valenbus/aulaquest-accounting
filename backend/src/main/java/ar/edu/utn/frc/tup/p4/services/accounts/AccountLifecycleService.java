package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;

/** Transport-independent application handler for Courses account lifecycle events. */
public interface AccountLifecycleService {
    AccountLifecycleResult enroll(StudentEnrolledEvent event);
    AccountLifecycleResult unenroll(StudentUnenrolledEvent event);
}
