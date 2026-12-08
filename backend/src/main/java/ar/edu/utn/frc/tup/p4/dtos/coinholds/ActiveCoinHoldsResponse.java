package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * PENDING coin holds of one student in one cohort, soonest expiration first.
 * @param activeHolds the holds; empty when the account has none
 */
public record ActiveCoinHoldsResponse(@JsonProperty("active_holds") List<ActiveCoinHoldView> activeHolds) {

    /**
     * Copies the list so the response cannot change after it is built.
     * @param activeHolds the holds; empty when the account has none
     */
    public ActiveCoinHoldsResponse {
        activeHolds = List.copyOf(activeHolds);
    }

    /**
     * Response without holds.
     * @return an empty response
     */
    public static ActiveCoinHoldsResponse empty() {
        return new ActiveCoinHoldsResponse(List.of());
    }
}
