package ar.edu.utn.frc.tup.p4.controllers.coins;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidRequest;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Coins a professor or an admin moves by hand in a cohort. The annotation lists every role that
 * could be allowed; which ones are, and the assignment to the cohort, are decided in the use case.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/coin-grants",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class CoinGrantController {

    /** Runs the operations. */
    private final CoinGrantService coinGrantService;
    /** Voids a grant. */
    private final CoinGrantOrganizationService organization;

    /**
     * Credits or debits coins to one student, several or every active student of the cohort.
     * @param courseId cohort of the operation
     * @param request amount, reason and recipients
     * @return 201 when it ran now, 200 when an earlier request already ran it
     */
    @Operation(summary = "Move coins by hand", description = "Students who cannot receive it stay in skipped and "
            + "the rest go ahead. A retry with the same grant_id answers the first result and writes nothing.")
    @ApiResponse(responseCode = "201", description = "Ran now")
    @ApiResponse(responseCode = "200", description = "An earlier request already ran it")
    @PostMapping
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_GRANT, legacyRoles = {"ADMIN", "PROFESSOR"})
    public ResponseEntity<CoinGrantResponse> grant(@PathVariable("courseId") String courseId,
                                                   @Valid @RequestBody CoinGrantRequest request) {
        CoinGrantOutcome outcome = coinGrantService.grant(courseId, request);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(outcome.response());
    }

    /**
     * Tells the caller what is enabled, so the front shows only that.
     * @param courseId cohort to ask about
     * @return the configuration in force
     */
    @Operation(summary = "What may be done by hand", description = "A 403 means the caller cannot do it here.")
    @GetMapping("/policy")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_GRANT, legacyRoles = {"ADMIN", "PROFESSOR"})
    public CoinGrantPolicyResponse policy(@PathVariable("courseId") String courseId) {
        return coinGrantService.policy(courseId);
    }

    /**
     * Voids one manual grant entry of the cohort: a compensating entry points at it, and the grant
     * itself never changes. ADMIN only.
     * @param courseId cohort of the grant
     * @param ledgerEntryId the grant entry
     * @param request void id and optional reason
     * @return 201 when voided now, 200 when an earlier request with the same void id did
     */
    @Operation(summary = "Void a manual grant", description = "Writes a COINS_REVERSAL that points at the grant, "
            + "and answers the grant marked as voided. Refused when the student no longer has those coins "
            + "available. A retry with the same void_id answers the first result and writes nothing.")
    @ApiResponse(responseCode = "201", description = "Voided now")
    @ApiResponse(responseCode = "200", description = "An earlier request already voided it")
    @PostMapping("/entries/{ledgerEntryId}/void")
    @PreAuthorize(AccountingPermissions.PERSON)
    @RequirePermission(value = AccountingPermissions.COINS_GRANT, legacyRoles = {"ADMIN", "PROFESSOR"})
    public ResponseEntity<CoinGrantEntryResponse> voidEntry(@PathVariable("courseId") String courseId,
                                                           @PathVariable("ledgerEntryId") UUID ledgerEntryId,
                                                           @Valid @RequestBody CoinGrantVoidRequest request) {
        CoinGrantVoidOutcome outcome = organization.voidEntry(courseId, ledgerEntryId, request);
        HttpStatus status = outcome.replayed() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(outcome.entry());
    }
}
