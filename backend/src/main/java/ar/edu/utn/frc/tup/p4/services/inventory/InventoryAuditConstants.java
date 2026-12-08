package ar.edu.utn.frc.tup.p4.services.inventory;

/**
 * Audit values for inventory writes with no person behind them.
 * PROVISORIO: the exact system value is still open in the project rules; it is
 * centralized here so it becomes a one-line change when the team defines it.
 */
public final class InventoryAuditConstants {

    /** Identifier stored when no person is behind the write. */
    public static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    /** Utility class, never instantiated. */
    private InventoryAuditConstants() {
        throw new UnsupportedOperationException("Utility class");
    }
}
