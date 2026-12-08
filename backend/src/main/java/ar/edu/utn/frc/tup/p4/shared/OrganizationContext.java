package ar.edu.utn.frc.tup.p4.shared;

import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

// Identity's multi-organization base: the Gateway injects X-Organization-Id
// from the signed org_id claim, and a Kafka message names the organization
// of its aggregate. Whoever opens a scope decides where it came from; the
// lookups by student and cohort only see rows of that organization.
// Nothing here ever guesses one.
/**
 * Organization of the current work: the one of the person who called, or the
 * one of the message being processed. The organization of a row always comes
 * from the row itself; this context only says which organization a lookup may
 * see.
 */
public final class OrganizationContext {

    /** Header the Gateway injects for a person of an organization. */
    public static final String HEADER = "X-Organization-Id";

    /** Kafka header with the organization of the message's aggregate. */
    public static final String KAFKA_HEADER = "organization_id";

    /** Query a service may send to assert one: only compared, never a source. */
    public static final String QUERY_PARAMETER = "organization_id";

    /** Canonical UUID: 8-4-4-4-12 hexadecimal digits. */
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** Organization of the work running on this thread, GLOBAL, or null. */
    private static final ThreadLocal<String> WORK_ORGANIZATION = new ThreadLocal<>();

    /** Marks explicitly global work: never a UUID, so never an organization. */
    private static final String GLOBAL = "global";

    private OrganizationContext() {
    }

    /**
     * Whether a value is an organization identifier: a canonical UUID.
     * @param organizationId candidate value
     * @return true for a canonical UUID
     */
    public static boolean isValid(String organizationId) {
        return organizationId != null && UUID_FORMAT.matcher(organizationId).matches();
    }

    /**
     * The organization of the current work.
     * @return its identifier in lower case, or empty when no scope is open
     */
    public static Optional<String> current() {
        return Optional.ofNullable(WORK_ORGANIZATION.get()).filter(organizationId -> !GLOBAL.equals(organizationId));
    }

    /**
     * Whether the current work is explicitly global (withoutOrganization), as
     * opposed to work that never opened a scope.
     * @return true inside withoutOrganization, unless a scope opened inside it
     */
    public static boolean isGlobal() {
        return GLOBAL.equals(WORK_ORGANIZATION.get());
    }

    /**
     * The organization of the current work, for a write that cannot happen
     * outside of one (an account is always born inside an organization).
     * @return its identifier in lower case
     * @throws IllegalStateException when no scope is open
     */
    public static String require() {
        return current().orElseThrow(
                () -> new IllegalStateException("No organization scope is open for this work"));
    }

    /**
     * Makes an organization the current one until the scope is closed.
     * @param organizationId a canonical UUID
     * @return the scope, which restores the previous organization when closed
     * @throws IllegalArgumentException when the value is not a canonical UUID
     */
    public static Scope open(String organizationId) {
        if (!isValid(organizationId)) {
            throw new IllegalArgumentException("Organization identifier is not a UUID");
        }
        String previous = WORK_ORGANIZATION.get();
        WORK_ORGANIZATION.set(organizationId.toLowerCase(Locale.ROOT));
        return () -> restore(previous);
    }

    // #590: besides clearing the organization, it marks the work as global, so
    // an account read can tell work that reads every organization on purpose
    // from work that forgot to open a scope (JpaStudentAccountRepository).
    /**
     * Clears the current organization for work that is explicitly global.
     * @return the scope, which restores the previous organization when closed
     */
    public static Scope withoutOrganization() {
        String previous = WORK_ORGANIZATION.get();
        WORK_ORGANIZATION.set(GLOBAL);
        return () -> restore(previous);
    }

    /**
     * Runs explicitly global work, such as a lock by an id of any organization.
     * @param work what to run without an organization
     * @param <T> what the work returns
     * @return what the work returned
     */
    public static <T> T withoutOrganization(Supplier<T> work) {
        try (Scope ignored = withoutOrganization()) {
            return work.get();
        }
    }

    private static void restore(String previous) {
        if (previous == null) {
            WORK_ORGANIZATION.remove();
        } else {
            WORK_ORGANIZATION.set(previous);
        }
    }

    /**
     * The time an organization stays as the current one. Closing it never throws.
     */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {

        /**
         * Restores the organization that was current before the scope was opened.
         */
        @Override
        void close();
    }
}
