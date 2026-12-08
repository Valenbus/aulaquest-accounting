package ar.edu.utn.frc.tup.p4.services.inventory.ports;

/**
 * Platform roles that matter to inventory queries, as the gateway propagates
 * them in X-User-Roles (people) and X-Service-Scopes (services).
 */
public enum InventoryRole {
    /** A student; may only read their own account. */
    ALUMNO,
    /** A teacher; has no access to any inventory query. */
    PROFESOR,
    /** An administrator; may read any account. */
    ADMIN,
    /** Internal service identity, never a person. */
    MS
}
