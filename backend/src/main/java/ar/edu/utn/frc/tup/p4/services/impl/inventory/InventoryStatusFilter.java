package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The {@code status} filter of the inventory routes (plan P1).
 * Absent lists every state but REVOKED. REVOKED is never listed,
 * so asking for it is a bad request like any unknown value.
 */
final class InventoryStatusFilter {

    /** States the filter accepts: every one but REVOKED, which is never listed. */
    private static final List<ItemStatus> LISTABLE = List.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED,
            ItemStatus.RESERVED, ItemStatus.CONSUMED);
    /** Query parameter of the filter, as validation errors name it. */
    private static final String FIELD = "status";

    private InventoryStatusFilter() {
    }

    /**
     * Reads the states of the filter.
     * @param statuses the values as they came, possibly null
     * @return the states asked for; empty when there is no filter
     * @throws InvalidInventoryQueryException on an unknown value or REVOKED
     */
    static Set<ItemStatus> parse(List<String> statuses) {
        if (statuses == null || statuses.isEmpty()) {
            return Set.of();
        }
        Set<ItemStatus> wanted = EnumSet.noneOf(ItemStatus.class);
        for (String value : statuses) {
            String name = value == null ? "" : value.trim();
            ItemStatus status = LISTABLE.stream().filter(candidate -> candidate.name().equals(name))
                    .findFirst().orElse(null);
            if (status == null) {
                throw invalid();
            }
            wanted.add(status);
        }
        return wanted;
    }

    private static InvalidInventoryQueryException invalid() {
        return new InvalidInventoryQueryException("status must be one of " + LISTABLE,
                List.of(FieldErrorDetail.of(FIELD, FieldErrorCode.VALIDATION_INVALID_VALUE)));
    }
}
