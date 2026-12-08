package ar.edu.utn.frc.tup.p4.controllers.accounts;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The four account read routes.
 * Identity and resource checks happen in the application service.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path:/api/accounting}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class AccountController {
    private static final String COURSE_ID = "courseId";

    /** Account query use cases. */
    private final AccountQueryService accounts;

    /** Returns the authenticated student's state in the requested cohort. */
    @GetMapping("/me")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.ACCOUNTS_SELF_READ, legacyRoles = "STUDENT")
    public AccountStateResponse myState(@PathVariable(COURSE_ID) String courseId) {
        return accounts.getMyState(courseId);
    }

    /** Returns one student's state after staff authorization. */
    @GetMapping("/{studentId}")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.ACCOUNTS_READ, legacyRoles = {"ADMIN", "PROFESSOR", "GESTOR"})
    public AccountStateResponse staffState(@PathVariable(COURSE_ID) String courseId,
                                           @PathVariable("studentId") String studentId) {
        return accounts.getStateForStaff(new AccountKey(studentId, courseId));
    }

    /** Returns the minimal input consumed by the ranking group: service calls only (G12-HU14). */
    @GetMapping
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ)
    @RequirePermission(value = ServiceScopes.ACCOUNT_READ, serviceScopes = ServiceScopes.ACCOUNT_READ)
    public RankingAccountPage rankingSummary(@PathVariable(COURSE_ID) String courseId,
                                             @RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = RankingPageQuery.DEFAULT_SIZE) int size) {
        return accounts.getRankingSummary(courseId, new RankingPageQuery(page, size));
    }

    /** Returns the row of another student, expanded in the ranking: service calls only. */
    @GetMapping("/{studentId}/public-detail")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ)
    @RequirePermission(value = ServiceScopes.ACCOUNT_READ, serviceScopes = ServiceScopes.ACCOUNT_READ)
    public AccountPublicDetail publicDetail(@PathVariable(COURSE_ID) String courseId,
                                            @PathVariable("studentId") String studentId) {
        return accounts.getPublicDetail(new AccountKey(studentId, courseId));
    }

}
