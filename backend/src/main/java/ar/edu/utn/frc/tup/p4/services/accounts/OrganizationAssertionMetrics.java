package ar.edu.utn.frc.tup.p4.services.accounts;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// The organization of a service call is the Gateway header (signed claim); the
// organization_id a service may still send in the query is only compared with it.
// This count says how each service call fared. Never the caller, the route or the
// value as a tag.
/** How service calls to private routes fare against the organization rule. */
@Component
@RequiredArgsConstructor
public class OrganizationAssertionMetrics {

    /** One service call to a private route, by how it asserted the organization. */
    public static final String ORGANIZATION_ASSERTION = "accounting.accounts.organization.assertion";

    /** How a service call asserted the organization. */
    public enum Result {
        /** It sent a valid organization_id equal to the header's. */
        PRESENT,
        /** It sent none: the header decides. */
        ABSENT,
        /** A query that is not a UUID (400), or a malformed header (403 organization-required). */
        INVALID,
        /** It sent an organization_id different from the header's: 403 organization-mismatch. */
        MISMATCH,
        /** It arrived without the organization header: 403 organization-required. */
        REQUIRED
    }

    private final MeterRegistry registry;

    /** Creates the zero-valued series before the first call. */
    @PostConstruct
    public void initializeMeters() {
        for (Result result : Result.values()) {
            counter(result);
        }
    }

    /**
     * Counts one service call.
     * @param result how it asserted the organization
     */
    public void assertion(Result result) {
        counter(result).increment();
    }

    private Counter counter(Result result) {
        return Counter.builder(ORGANIZATION_ASSERTION)
                .description("Service calls to private routes by how they asserted the organization")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
