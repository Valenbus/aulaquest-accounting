package ar.edu.utn.frc.tup.p4.controllers.coins;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.services.coins.ChestRewardService;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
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

/**
 * Credit of a chest win, service to service through the Gateway. There is never
 * a person behind this route, so there is no own-account rule.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/chest-rewards",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class ChestRewardController {

    /** Writes the credit. */
    private final ChestRewardService chestRewardService;

    /**
     * Credits the reward once per attempt.
     * @param courseId cohort of the account
     * @param request student, attempt and amount
     * @param caller the calling service
     * @return 201 when credited now, 200 when an earlier request credited it
     */
    @ApiResponse(responseCode = "201", description = "Credited now")
    @ApiResponse(responseCode = "200", description = "An earlier request already credited it")
    @PostMapping
    @PreAuthorize(ServiceScopes.SERVICE_WITH_REWARD_WRITE)
    @RequirePermission(value = ServiceScopes.REWARD_WRITE, serviceScopes = ServiceScopes.REWARD_WRITE)
    public ResponseEntity<ChestRewardResponse> credit(@PathVariable("courseId") String courseId,
            @Valid @RequestBody ChestRewardRequest request, Authentication caller) {
        ChestRewardResponse response = chestRewardService.credit(request.studentId(), courseId,
                request.attemptId(), request.amount(), caller.getName());
        HttpStatus status = response.status() == ChestRewardResponse.Status.APPLIED
                ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(response);
    }
}
