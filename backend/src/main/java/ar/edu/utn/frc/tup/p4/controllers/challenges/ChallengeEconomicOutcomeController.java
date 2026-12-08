package ar.edu.utn.frc.tup.p4.controllers.challenges;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeEconomicOutcomeService;
import io.swagger.v3.oas.annotations.Operation;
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
 * Internal read endpoint for the economic outcome of one attempt.
 * Same access as the life outcome: {@code accounting.account.read}, or ADMIN.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.life-outcomes.enabled", havingValue = "true", matchIfMissing = true)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Challenges", description = "Challenge reservations and per-attempt outcomes")
public class ChallengeEconomicOutcomeController {

    /** Per-attempt economic outcome use case. */
    private final ChallengeEconomicOutcomeService economicOutcomeService;

    /**
     * Returns lives, coins and items of one attempt and the current account.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param attemptId external attempt identifier
     * @return the economic outcome of the attempt
     */
    @GetMapping("/{studentId}/challenges/{attemptId}/economic-outcome")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ_OR_ADMIN)
    @RequirePermission(value = AccountingPermissions.LIVES_READ, legacyRoles = "ADMIN",
            serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Economic outcome of a challenge attempt",
            description = "Effect of the attempt on lives, coins and items, read in one REPEATABLE_READ "
                    + "transaction, plus the current account. Each block is CONFIRMED, PENDING (not "
                    + "settled) or UNKNOWN. Lives are UNKNOWN when the life snapshot cannot say; coins "
                    + "and items are UNKNOWN without a closure row. Values are null unless CONFIRMED. "
                    + "result_revision 0 is the initial closure; see the numbering in the model. "
                    + "max_lives is null when Courses does not answer. Answers 404 without account.")
    public ChallengeEconomicOutcomeResponse attemptEconomicOutcome(
            @PathVariable("courseId") String courseId,
            @PathVariable("studentId") String studentId,
            @PathVariable("attemptId") String attemptId) {
        return economicOutcomeService.getAttemptEconomicOutcome(new AccountKey(studentId, courseId), attemptId);
    }
}
