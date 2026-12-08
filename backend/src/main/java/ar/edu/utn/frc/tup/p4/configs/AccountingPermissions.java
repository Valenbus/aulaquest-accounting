package ar.edu.utn.frc.tup.p4.configs;

/**
 * The person permissions Accounting declares in the platform catalogue
 * (permissions of accounting-service in tpi-system-compose), computed by Users
 * and required with {@code @RequirePermission}. They are not the service
 * scopes of {@link ServiceScopes}: a scope says which service may call, a
 * permission says what a person may do. docs/identity-adoption-plan.md, (c).
 */
public final class AccountingPermissions {

    /** Account state and balances in the permitted courses. */
    public static final String ACCOUNTS_READ = "accounting.accounts.read";

    /** State and balance of the caller's own account. */
    public static final String ACCOUNTS_SELF_READ = "accounting.account-self.read";

    /** Coin movements and holds. */
    public static final String COINS_READ = "accounting.coins.read";

    /** Coin movements of the caller's own account. */
    public static final String COINS_SELF_READ = "accounting.coins-self.read";

    /** Life availability and movements of any account, restricted to ADMIN. */
    public static final String LIVES_READ = "accounting.lives.read";

    /** Life movements of the caller's own account. */
    public static final String LIVES_SELF_READ = "accounting.lives-self.read";

    /** Read another person's inventory; restricted to ADMIN. */
    public static final String INVENTORY_READ = "accounting.inventory.read";

    /** Read the caller's own inventory. */
    public static final String INVENTORY_SELF_READ = "accounting.inventory-self.read";

    /** Read the equipment summary for one's own account or any account as ADMIN. */
    public static final String INVENTORY_SUMMARY_READ = "accounting.inventory-summary.read";

    /** Equipment of the caller's own account. */
    public static final String INVENTORY_WRITE = "accounting.inventory.write";

    /** Audit history of an account of the organization. */
    public static final String AUDIT_READ = "accounting.audit.read";

    /** Reconciliation results of a course of the organization. */
    public static final String RECONCILIATION_READ = "accounting.reconciliation.read";

    /**
     * Coin and life totals of every cohort of the organization, for the
     * global dashboard.
     */
    public static final String ECONOMY_READ = "accounting.economy.read";

    /** Coin and life summary and timeline of a cohort, for the teacher dashboard. */
    public static final String COHORT_ECONOMY_READ = "accounting.cohort-economy.read";

    /** Credit or debit coins by hand to students of a cohort. */
    public static final String COINS_GRANT = "accounting.coins.grant";

    /**
     * For {@code @PreAuthorize} on a person route: any person the Gateway
     * identified, never a service. What the person may do is decided by
     * {@code @RequirePermission}.
     */
    public static final String PERSON = "isAuthenticated() and !hasRole('MS')";

    private AccountingPermissions() {
    }
}
