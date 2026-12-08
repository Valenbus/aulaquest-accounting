package ar.edu.utn.frc.tup.p4.controllers.challenges;

import ar.edu.utn.frc.tup.p4.authz.RequirePermission;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationRejection;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationRequest;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ItemFilter;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Reserva de ítems (y de vida, si está en juego) antes de un intento, llamada
 * por Motor de Desafíos
 * (tema-05), service-to-service por el Gateway. Nunca una persona detrás de
 * este endpoint — de ahí {@code hasRole('MS')} exclusivo, sin capa 2: no hay
 * regla de "propia cuenta" porque acá nunca hay un alumno autenticado.
 */
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.reservations.enabled", havingValue = "true", matchIfMissing = false)
@RequestMapping(value = "${app.api.private-path}/courses/{courseId}/challenge-reservations",
        produces = MediaType.APPLICATION_JSON_VALUE)
public class ChallengeReservationController {

    /** Nombre de la path variable del curso. */
    private static final String COURSE_ID = "courseId";

    /** Orquestador de la reserva. */
    private final ChallengeReservationService challengeReservationService;

    /**
     * Reserva los ítems equipados aplicables para el intento y, si pone una vida
     * en juego ({@code lifeAtStake}), también la vida.
     * @param courseId curso al que pertenece la cuenta
     * @param request cuerpo del pedido, ver {@link ChallengeReservationRequest}
     * @return 201 con la reserva creada (o la ya existente, en un reintento)
     */
    // Su rechazo no es el ErrorApi: el customizer del OpenAPI respeta este default.
    @ApiResponse(responseCode = "201", description = "Reserva creada o existente",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ChallengeReservationResponse.class)))
    @ApiResponse(responseCode = "default", description = "Rechazo con la forma fija del contrato con Motor",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ChallengeReservationRejection.class)))
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(ServiceScopes.SERVICE_WITH_RESERVATION_WRITE)
    @RequirePermission(value = ServiceScopes.RESERVATION_WRITE, serviceScopes = ServiceScopes.RESERVATION_WRITE)
    public ChallengeReservationResponse createReservation(@PathVariable(COURSE_ID) String courseId,
            @Valid @RequestBody ChallengeReservationRequest request) {
        // A recovery never puts a life at stake: Motor does not reserve for it.
        if (ChallengeType.LIVES.name().equals(request.challengeType())
                && Boolean.TRUE.equals(request.lifeAtStake())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "challenge_type LIVES cannot have life_at_stake true");
        }
        return challengeReservationService.createChallengeReservation(request.studentId(), courseId,
                request.challengeId(), request.contentType(), request.lifeAtStake(), toSelectionFilter(request),
                Boolean.TRUE.equals(request.isExam()));
    }

    private static ItemSelectionFilter toSelectionFilter(ChallengeReservationRequest request) {
        ItemFilter filter = request.itemFilter();
        if (filter == null) {
            return ItemSelectionFilter.none();
        }
        return new ItemSelectionFilter(filter.itemsAllowed(), filter.allowedEffects(), filter.maxItems());
    }
}
