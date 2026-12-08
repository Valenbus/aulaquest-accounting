package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Low-cardinality outcomes and latency of account authorization through Courses. */
@Component
@RequiredArgsConstructor
public class CourseAuthorizationMetrics {
    /** One authorization decision for a requested Courses permission. */
    public static final String AUTHORIZATION = "accounting.accounts.authorization";
    /** Duration of one HTTP call to Courses, including Gateway and token acquisition. */
    public static final String COURSES_CALL = "accounting.accounts.authorization.courses";

    /** Result of checking one requested permission. */
    public enum Result {
        /** Courses confirmed the permission. */
        GRANTED,
        /** Courses or local validation denied the permission. */
        DENIED,
        /** Courses could not provide a trustworthy answer. */
        UNAVAILABLE
    }

    private final MeterRegistry registry;

    /** Creates the zero-valued series before the first decision. */
    @PostConstruct
    public void initializeMeters() {
        for (CourseAccessScope permission : CourseAccessScope.values()) {
            for (Result result : Result.values()) {
                decisionCounter(permission, result);
            }
            coursesTimer(permission);
        }
    }

    /** Counts an authorization decision. */
    public void decision(CourseAccessScope permission, Result result) {
        decisionCounter(permission, result).increment();
    }

    /** Starts timing one Gateway request to Courses. */
    public Timer.Sample startCoursesCall() {
        return Timer.start(registry);
    }

    /** Stops a call timer even if the call failed. */
    public void stopCoursesCall(Timer.Sample sample, CourseAccessScope permission) {
        sample.stop(coursesTimer(permission));
    }

    private Counter decisionCounter(CourseAccessScope permission, Result result) {
        return Counter.builder(AUTHORIZATION)
                .description("Account authorization decisions by Courses permission and result")
                .tag("permission", permission.name().toLowerCase(Locale.ROOT))
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Timer coursesTimer(CourseAccessScope permission) {
        return Timer.builder(COURSES_CALL)
                .description("Latency of authorization calls through the Gateway to Courses")
                .tag("permission", permission.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
