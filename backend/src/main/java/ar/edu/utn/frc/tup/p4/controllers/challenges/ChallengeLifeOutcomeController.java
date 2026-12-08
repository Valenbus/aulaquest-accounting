package ar.edu.utn.frc.tup.p4.controllers.challenges;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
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
 * Internal read endpoint for the authoritative per-attempt life outcome.
 * Accessible to internal services with {@code accounting.account.read} scope
 * and to {@code ADMIN} for support and reconciliation.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.life-outcomes.enabled", havingValue = "true", matchIfMissing = true)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Challenges", description = "Challenge reservations and per-attempt outcomes")
public class ChallengeLifeOutcomeController {

    /** Per-attempt life outcome use case. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;

    /**
     * Returns the authoritative life outcome snapshot of one challenge attempt.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param attemptId external attempt identifier
     * @return consistent per-attempt life outcome snapshot
     */
    @GetMapping("/{studentId}/challenges/{attemptId}/life-outcome")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ_OR_ADMIN)
    @RequirePermission(value = AccountingPermissions.LIVES_READ, legacyRoles = "ADMIN",
            serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Effective life outcome of a challenge attempt",
            description = "Authoritative per-attempt life outcome for reconciliation and completion release. "
                    + "Distinguishes NOT_SETTLED and UNKNOWN from a confirmed zero delta. "
                    + "result_revision 0 is the initial closure; see numbering in the model. "
                    + "Answers 404 when the student has no account in this cohort.")
    public ChallengeLifeOutcomeResponse attemptLifeOutcome(
            @PathVariable("courseId") String courseId,
            @PathVariable("studentId") String studentId,
            @PathVariable("attemptId") String attemptId) {
        return lifeOutcomeService.getAttemptLifeOutcome(new AccountKey(studentId, courseId), attemptId);
    }
}
