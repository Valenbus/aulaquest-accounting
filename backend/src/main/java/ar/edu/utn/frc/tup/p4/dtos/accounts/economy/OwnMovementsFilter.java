package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.BindParam;

import java.util.List;

/**
 * Optional query filters of the own movements of a student, as they arrive: the ones of the cohort
 * movements but the student and the person who performed a movement, which the own route never
 * takes. They are validated by {@link CourseMovementsQuery}.
 * @param resource COINS, LIVES or ITEMS; all when absent
 * @param movementType coins, lives or item movement types; all when absent
 * @param match {@code any} to combine resource and type with OR; AND when absent
 * @param direction {@code credit} or {@code debit}; both when absent
 * @param minAmount inclusive lower bound of the absolute coins amount; open when absent
 * @param maxAmount inclusive upper bound of the absolute coins amount; open when absent
 * @param group {@code transaction} to page by whole transactions; by entry when absent
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record OwnMovementsFilter(
        @Parameter(description = "COINS, LIVES or ITEMS; repeatable")
        List<String> resource,
        @BindParam("movement_type")
        @Parameter(name = "movement_type", description = "A coins, lives or item movement type; repeatable")
        List<String> movementType,
        @Parameter(description = "any: a movement matches a resource OR a movement_type asked for; "
                + "all (default): it must match both")
        String match,
        @Parameter(description = "credit or debit: the sign of the coins entry, or of the net coins of the "
                + "transaction with group=transaction. A movement without coins never matches")
        String direction,
        @BindParam(CoinsAmountFilter.MIN_AMOUNT)
        @Parameter(name = CoinsAmountFilter.MIN_AMOUNT,
                description = "Inclusive lower bound of the absolute coins amount (entry, or net of the transaction)")
        String minAmount,
        @BindParam(CoinsAmountFilter.MAX_AMOUNT)
        @Parameter(name = CoinsAmountFilter.MAX_AMOUNT,
                description = "Inclusive upper bound of the absolute coins amount (entry, or net of the transaction)")
        String maxAmount,
        @Parameter(description = "transaction to page by whole transactions; by entry when absent")
        String group) {
}
