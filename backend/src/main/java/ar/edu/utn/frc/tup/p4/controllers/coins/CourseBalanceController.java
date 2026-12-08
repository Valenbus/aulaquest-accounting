package ar.edu.utn.frc.tup.p4.controllers.coins;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Coins of the accounts of a cohort for the people who move coins by hand in it. The ranking list
 * of the same cohort is only for services; this one is for people, with the grant authorization.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class CourseBalanceController {

    /** Reads the coins of the cohort. */
    private final CourseBalanceService courseBalances;

    /**
     * Coins of the accounts of the cohort.
     * @param courseId external cohort identifier
     * @param page zero-based page number
     * @param size page size
     * @param studentId students to list
     * @param status ACTIVE or INACTIVE
     * @return one page, ordered by student
     */
    @Operation(summary = "Coins of the accounts of a cohort", description = "For the panel that moves coins by hand: "
            + "which students can receive a grant (ACTIVE) and how much each one has available. Same "
            + "authorization as POST .../coin-grants. available_balance is total minus reserved.")
    @GetMapping("/balances")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_GRANT, legacyRoles = {"ADMIN", "PROFESSOR"})
    public CourseBalancesPage balances(
            @PathVariable @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam(defaultValue = "0") @Parameter(description = "Zero-based page number") int page,
            @RequestParam(defaultValue = "100") @Parameter(description = "Page size up to "
                    + CourseBalancesQuery.MAX_SIZE) int size,
            @RequestParam(name = "student_id", required = false)
            @Parameter(description = "Student to list; repeatable") List<String> studentId,
            @RequestParam(required = false) @Parameter(description = "ACTIVE (default) or INACTIVE") String status) {
        return courseBalances.balances(courseId, CourseBalancesQuery.of(page, size, studentId, status));
    }
}
