package ar.edu.utn.frc.tup.p4.controllers.lives;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;
import ar.edu.utn.frc.tup.p4.services.lives.LivesAvailabilityService;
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
 * The light lives read of the Roadmap gate. The role and the scope are checked
 * in the annotation; there is no second layer, because the caller is a service
 * asking about a cohort it already knows and these are the same two values
 * equip-summary already answers to the same callers.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.availability.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/accounts",
        produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Lives", description = "Lives of student accounts")
public class LivesAvailabilityController {

    /** Lives availability use case. */
    private final LivesAvailabilityService lives;

    /**
     * Returns the current and reserved lives of one student.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @return the two stored values
     */
    @GetMapping("/{studentId}/lives-availability")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ_OR_ADMIN)
    @RequirePermission(value = AccountingPermissions.LIVES_READ, legacyRoles = "ADMIN",
            serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Lives availability of a student",
            description = "Current and reserved lives, for the Roadmap gate. The caller derives the free "
                    + "lives on its side. Answers 404 when the student has no account in this cohort.")
    public LivesAvailabilityResponse livesAvailability(@PathVariable("courseId") String courseId,
                                                       @PathVariable("studentId") String studentId) {
        return lives.getAvailability(new AccountKey(studentId, courseId));
    }
}
