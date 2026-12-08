package ar.edu.utn.frc.tup.p4.services.gateway;

import java.util.List;

/**
 * A service Accounting calls through the Gateway with its own identity.
 * The audience is the serviceId of the target and the scope is the one the
 * platform registry lists in Accounting's needs. One token per target.
 * @param audience serviceId of the target, as the registry names it
 * @param scope scope Accounting asks for, as the registry names it
 * @param displayName human name used in error messages
 */
public record ServiceTarget(String audience, String scope, String displayName) {

    /** Courses: participation and teaching of a cohort. */
    public static final ServiceTarget COURSES =
            new ServiceTarget("course-service", "course.enrollment.read", "Courses");

    /** Courses: effective parameters of a cohort (override or global), such as PAR-12. */
    public static final ServiceTarget COURSE_PARAMETERS =
            new ServiceTarget("course-service", "course.parameters.read", "Courses");

    /** Backoffice: global parameters such as PAR-12. */
    public static final ServiceTarget BACKOFFICE_PARAMETERS =
            new ServiceTarget("backoffice-service", "backoffice.parameters.read", "Backoffice");

    /** Challenge engine (Motor): whether attempts have closed, by batch. */
    public static final ServiceTarget ENGINE_ATTEMPT_STATUS = new ServiceTarget("engine-challenge-service",
            "engine-challenge.attempt.status.read", "Challenge engine");

    /**
     * Every target above, so the client protects and measures each service
     * from startup. A new target is added here too.
     * @return the known targets
     */
    public static List<ServiceTarget> knownTargets() {
        return List.of(COURSES, COURSE_PARAMETERS, BACKOFFICE_PARAMETERS, ENGINE_ATTEMPT_STATUS);
    }
}
