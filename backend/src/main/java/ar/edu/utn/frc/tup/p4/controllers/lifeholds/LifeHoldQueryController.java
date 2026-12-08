package ar.edu.utn.frc.tup.p4.controllers.lifeholds;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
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

import java.util.UUID;

/**
 * Contingency lookup of a life hold for Motor. Life hold events stay the
 * normal channel; this route is only for when Motor suspects one was lost,
 * not for frequent traffic. Internal services only (role MS). Gated behind
 * {@code app.lifeholds.enabled}, like the rest of the module.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lifeholds.enabled", havingValue = "true")
@RequestMapping(value = "${app.api.private-path}/life-holds", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Life holds", description = "Lives reserved for challenge attempts")
public class LifeHoldQueryController {

    /** Name of the hold path variable. */
    private static final String LIFE_HOLD_ID = "lifeHoldId";

    /** Life hold reads. */
    private final LifeHoldQueryService lifeHolds;

    /**
     * Returns the current state of one life hold.
     * @param lifeHoldId hold identifier
     * @return its state, challenge and release reason
     */
    @GetMapping("/{lifeHoldId}")
    @PreAuthorize(ServiceScopes.SERVICE_WITH_ACCOUNT_READ)
    @RequirePermission(value = ServiceScopes.ACCOUNT_READ, serviceScopes = ServiceScopes.ACCOUNT_READ)
    @Operation(summary = "Life hold state (internal services)",
            description = "Contingency for Motor when it suspects a life hold event was lost: the events "
                    + "remain the normal channel. Requires a service identity with role MS; people are "
                    + "rejected. 404 when the hold does not exist.")
    public LifeHoldStatusResponse lifeHold(
            @PathVariable(LIFE_HOLD_ID) @Parameter(description = "Life hold identifier (UUID)") UUID lifeHoldId) {
        return lifeHolds.getLifeHold(lifeHoldId);
    }
}
