package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.BindParam;

import java.util.List;

/**
 * Optional query filters of the movements of a cohort, as they arrive. They are validated by
 * {@link CourseMovementsQuery#of}, {@link CourseMovementsQuery#matching} and
 * {@link CoinsAmountFilter#of}.
 * @param resource COINS, LIVES or ITEMS; all when absent
 * @param movementType coins, lives or item movement types; all when absent
 * @param studentId external student identifiers; all when absent
 * @param requestedBy people who performed the movement; all when absent
 * @param match {@code any} to combine resource and type with OR; AND when absent
 * @param direction {@code credit} or {@code debit}; both when absent
 * @param minAmount inclusive lower bound of the absolute coins amount; open when absent
 * @param maxAmount inclusive upper bound of the absolute coins amount; open when absent
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CourseMovementsFilter(
        @Parameter(description = "COINS, LIVES or ITEMS; repeatable")
        List<String> resource,
        @BindParam("movement_type")
        @Parameter(name = "movement_type",
                description = "A coins, lives or item movement type; repeatable")
        List<String> movementType,
        @BindParam("student_id")
        @Parameter(name = "student_id",
                description = "External student identifier; repeatable, up to " + CourseMovementsQuery.MAX_STUDENTS)
        List<String> studentId,
        @BindParam("requested_by")
        @Parameter(name = "requested_by",
                description = "Person who performed a manual grant or a reversal; repeatable, up to "
                        + CourseMovementsQuery.MAX_STUDENTS + ". Item movements never match")
        List<String> requestedBy,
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
        String maxAmount) {
}
