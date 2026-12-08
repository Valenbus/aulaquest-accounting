package ar.edu.utn.frc.tup.p4.configs;

/**
 * The scopes Accounting offers to other services, as the platform registry
 * declares them (offers of accounting-service in tpi-system-compose), and the
 * expressions that require them. The MS role alone says "a service": the
 * scope says which service was allowed to call.
 */
public final class ServiceScopes {

    /** Start of every service expression: the MS role, then the scope it must carry. */
    private static final String SERVICE_WITH = "hasRole('MS') and hasAuthority('";

    /** Read an account: balances, lives, items, holds and the ranking input. */
    public static final String ACCOUNT_READ = "accounting.account.read";

    /** Reserve the life and the items of a challenge attempt. */
    public static final String RESERVATION_WRITE = "accounting.reservation.write";

    /** Credit a reward the calling service already validated, such as a chest win. */
    public static final String REWARD_WRITE = "accounting.reward.write";

    /** Create or confirm coin holds synchronously. */
    public static final String HOLD_WRITE = "accounting.hold.write";

    /** For {@code @PreAuthorize}: a service that carries the read scope. */
    public static final String SERVICE_WITH_ACCOUNT_READ =
            SERVICE_WITH + ACCOUNT_READ + "')";

    /** For {@code @PreAuthorize}: a service that carries the reservation scope. */
    public static final String SERVICE_WITH_RESERVATION_WRITE =
            SERVICE_WITH + RESERVATION_WRITE + "')";

    /** For {@code @PreAuthorize}: a service that carries the reward scope. */
    public static final String SERVICE_WITH_REWARD_WRITE =
            SERVICE_WITH + REWARD_WRITE + "')";

    /** For {@code @PreAuthorize}: a service that carries the hold write scope. */
    public static final String SERVICE_WITH_HOLD_WRITE =
            SERVICE_WITH + HOLD_WRITE + "')";

    /**
     * For {@code @PreAuthorize}: the same service read, plus an administrator
     * for support. No student role: a student reads their own account through
     * the {@code /me} routes.
     */
    public static final String SERVICE_WITH_ACCOUNT_READ_OR_ADMIN =
            "(" + SERVICE_WITH_ACCOUNT_READ + ") or hasRole('ADMIN')";

    private ServiceScopes() {
    }
}
