package ar.edu.utn.frc.tup.p4.controllers.coinholds;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * PENDING coin holds of a student, for the student or an administrator.
 * The role check lives in @PreAuthorize; the /me route takes the student
 * from the platform identity in the use case.
 * Gated behind {@code app.holds.queries.enabled}.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.holds.queries.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Coin holds", description = "Coins reserved for Market orders")
public class CoinHoldAccountController {

    /** Name of the cohort path variable. */
    private static final String COURSE_ID = "courseId";
    /** Name of the student path variable. */
    private static final String STUDENT_ID = "studentId";

    /** Coin hold reads. */
    private final CoinHoldQueryService coinHolds;

    /**
     * Returns the authenticated student's own PENDING holds.
     * @param courseId external cohort identifier
     * @return the holds, soonest expiration first; empty when there are none
     */
    @GetMapping("/me/coin-holds")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_SELF_READ, legacyRoles = "STUDENT")
    @Operation(summary = "Own active coin holds",
            description = "PENDING coin holds of the authenticated student in this cohort. The student is "
                    + "taken from the platform identity, never from a parameter. Without an account yet it "
                    + "is a 404 ACCOUNTING_ACCOUNT_PROVISIONING, like GET /me.")
    public ActiveCoinHoldsResponse myHolds(
            @PathVariable(COURSE_ID) @Parameter(description = "External cohort identifier") String courseId) {
        return coinHolds.getMyActiveHolds(courseId);
    }

    /**
     * Returns one student's PENDING holds. Administrators only.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @return the holds, soonest expiration first; empty when there are none
     */
    @GetMapping("/{studentId}/coin-holds")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_READ, legacyRoles = "ADMIN")
    @Operation(summary = "Active coin holds of a student (ADMIN)",
            description = "PENDING coin holds of one student in this cohort. Without an account it is a "
                    + "404 ACCOUNTING_ACCOUNT_NOT_FOUND; with no pending holds the list is empty.")
    public ActiveCoinHoldsResponse holds(
            @PathVariable(COURSE_ID) @Parameter(description = "External cohort identifier") String courseId,
            @PathVariable(STUDENT_ID) @Parameter(description = "External student identifier") String studentId) {
        return coinHolds.getActiveHolds(studentId, courseId);
    }
}
