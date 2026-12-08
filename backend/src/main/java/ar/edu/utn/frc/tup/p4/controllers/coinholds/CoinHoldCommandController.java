package ar.edu.utn.frc.tup.p4.controllers.coinholds;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldSyncService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Synchronous coin-hold endpoints for Market to create
 * and confirm direct purchase holds.
 * Gated behind {@code app.holds.http.enabled}.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.holds.http.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Coin holds", description = "Coins reserved for Market orders")
public class CoinHoldCommandController {

    /** Synchronous hold service. */
    private final CoinHoldSyncService syncService;

    /**
     * Creates a coin hold synchronously for a direct purchase order.
     *
     * @param courseId external cohort identifier
     * @param request creation request
     * @param caller the calling service
     * @return 201 Created on first execution, 200 OK on replay
     */
    @PostMapping("/courses/{courseId}/coin-holds")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_HOLD_WRITE)
    @RequirePermission(value = ServiceScopes.HOLD_WRITE, serviceScopes = ServiceScopes.HOLD_WRITE)
    @Operation(summary = "Create coin hold synchronously",
            description = "Creates a coin hold synchronously for a direct purchase order. "
                    + "Requires role MS with scope accounting.hold.write and X-Organization-Id. "
                    + "Returns 201 Created on first call, 200 OK on replay.")
    public ResponseEntity<CoinHoldCreateResponse> createHold(
            @PathVariable("courseId") @Parameter(description = "External cohort identifier") String courseId,
            @Valid @RequestBody CoinHoldCreateRequest request,
            Authentication caller) {
        CoinHoldSyncResult<CoinHoldCreateResponse> result =
                syncService.createHold(courseId, request, caller.getName());
        HttpStatus status = result.isReplay() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(result.body());
    }

    /**
     * Confirms a coin hold synchronously.
     *
     * @param holdId hold identifier
     * @param request confirmation request
     * @param caller the calling service
     * @return 200 OK with confirmed hold details
     */
    @PostMapping("/holds/{holdId}/confirm")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_HOLD_WRITE)
    @RequirePermission(value = ServiceScopes.HOLD_WRITE, serviceScopes = ServiceScopes.HOLD_WRITE)
    @Operation(summary = "Confirm coin hold synchronously",
            description = "Confirms a coin hold synchronously, committing the hold and debiting the account. "
                    + "Requires role MS with scope accounting.hold.write and X-Organization-Id. "
                    + "Returns 200 OK on first call and on replay.")
    public ResponseEntity<CoinHoldConfirmResponse> confirmHold(
            @PathVariable("holdId") @Parameter(description = "Coin hold identifier (UUID)") UUID holdId,
            @Valid @RequestBody CoinHoldConfirmRequest request,
            Authentication caller) {
        CoinHoldSyncResult<CoinHoldConfirmResponse> result =
                syncService.confirmHold(holdId, request, caller.getName());
        return ResponseEntity.ok(result.body());
    }
}
