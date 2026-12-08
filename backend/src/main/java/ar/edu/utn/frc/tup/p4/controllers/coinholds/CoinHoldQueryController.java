package ar.edu.utn.frc.tup.p4.controllers.coinholds;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Lookup of a coin hold for Market's reconciliation and for LLM to check that a
 * hold backs an AI credits purchase (#434). Hold events stay the normal channel.
 * Internal services only: role MS plus the accounting.account.read scope
 * (tpi-market#126). Gated behind
 * {@code app.holds.queries.enabled}.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.holds.queries.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/holds", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Coin holds", description = "Coins reserved for Market orders")
public class CoinHoldQueryController {

    /** Name of the hold path variable. */
    private static final String HOLD_ID = "holdId";

    /** Coin hold reads. */
    private final CoinHoldQueryService coinHolds;

    /**
     * Returns the current state of one coin hold.
     * @param holdId hold identifier
     * @return its order, amount, state, expiration and release reason
     */
    @GetMapping("/{holdId}")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ)
    @RequirePermission(value = ServiceScopes.ACCOUNT_READ, serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Coin hold state (internal services)",
            description = "Lets Market reconcile an order when it suspects a hold event was lost: the events "
                    + "remain the normal channel. Returns the hold in any status (PENDING, COMMITTED or "
                    + "RELEASED). A PENDING hold whose expiresAt already passed can take until the next run "
                    + "of the expiration job to be released. Also carries the organization, student and cohort "
                    + "of the hold and the offer_id and credits_quantity Market sent, so LLM can check an AI "
                    + "credits purchase. Requires a service identity with role MS carrying "
                    + "the accounting.account.read scope; people are rejected. 404 when "
                    + "the hold does not exist, 400 when the identifier is not a UUID.")
    public CoinHoldStatusResponse hold(
            @PathVariable(HOLD_ID) @Parameter(description = "Coin hold identifier (UUID)") UUID holdId) {
        return coinHolds.getHold(holdId);
    }

    /**
     * Returns the hold of a Market order for one student and cohort, in any status.
     * @param courseId external cohort identifier
     * @param studentId external student identifier
     * @param orderId Market order
     * @return the same view as the lookup by hold id
     */
    @GetMapping
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ)
    @RequirePermission(value = ServiceScopes.ACCOUNT_READ, serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Coin hold of an order (internal services)",
            description = "For a service that lost the hold id, for example Market before cancelling an AI "
                    + "credits reservation in LLM. An order owns at most one hold per account, so the answer "
                    + "is a single hold in any status (PENDING, COMMITTED or RELEASED), with the same fields "
                    + "as the lookup by id. Requires a service identity with role MS carrying the "
                    + "accounting.account.read scope; people are rejected. 404 when the account or its hold "
                    + "for that order does not exist (also when it belongs to another organization), 400 when "
                    + "a parameter is missing.")
    public CoinHoldStatusResponse holdOfOrder(
            @RequestParam("course_id") @Parameter(description = "External cohort identifier") String courseId,
            @RequestParam("student_id") @Parameter(description = "External student identifier") String studentId,
            @RequestParam("order_id") @Parameter(description = "Market order (order_ref)") String orderId) {
        return coinHolds.getHoldByOrder(studentId, courseId, orderId);
    }
}
