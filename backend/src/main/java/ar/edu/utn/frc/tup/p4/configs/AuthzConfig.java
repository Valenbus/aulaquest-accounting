package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.authz.AuthzProblemFactory;
import ar.edu.utn.frc.tup.p4.authz.LegacyAuthorization;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

// Identity's authz-starter (identity-adoption-plan.md, B3): @RequirePermission
// asks Users for the person's effective permissions with the shared token
// provider (GatewayClientConfig). Accounting supplies its legacy role policy
// for the off and shadow modes, and its error contract for the 403 and 404.
/** How Accounting plugs into the authz-starter. */
@Configuration
public class AuthzConfig {

    /**
     * Today's role decision, with the same role names GatewayIdentityFilter
     * accepts, so off and shadow keep exactly the current behavior.
     * @return the legacy role policy
     */
    // SEC-03: los roles salen de lo que verifico GatewayIdentityFilter
    // (GatewayActors), no del header crudo que lee el starter. El filtro
    // distingue mayusculas; antes esta regla pasaba el header a mayusculas,
    // asi que "STUDENT,admin" daba ADMIN aca aunque el filtro solo hubiera
    // aceptado STUDENT. Hoy el Gateway normaliza, pero ahora hay una regla.
    @Bean
    public LegacyAuthorization authzLegacyAuthorization() {
        return (identity, roles) -> identity.valid()
                && (roles.length == 0 || verifiedRoles().stream().anyMatch(Set.of(roles)::contains));
    }

    /**
     * The starter's 403 and 404 with the ErrorApi body of every other error.
     * @return the problem factory of the starter's exception handler
     */
    @Bean
    public AuthzProblemFactory authzProblemFactory() {
        return new AuthzProblemFactory() {
            @Override
            public ProblemDetail notFound() {
                return problem(ApiErrorCode.RESOURCE_NOT_FOUND, "Resource not found");
            }

            @Override
            public ProblemDetail forbidden() {
                return problem(ApiErrorCode.ACCESS_FORBIDDEN, "Access denied");
            }
        };
    }

    private static Set<String> verifiedRoles() {
        return GatewayActors.current().filter(GatewayActor::isPerson).map(GatewayActor::roles).orElse(Set.of());
    }

    /**
     * An ErrorApi as a ProblemDetail, field by field and in the same order.
     * @param cause cause of the error
     * @param message text for the client
     * @return the same body GlobalExceptionHandler writes
     */
    static ProblemDetail problem(ApiErrorCode cause, String message) {
        ErrorApi body = ErrorApi.of(cause, message, currentPath(), Map.of());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(body.status()), body.detail());
        problem.setType(URI.create(body.type()));
        problem.setTitle(body.title());
        if (body.instance() != null) {
            problem.setInstance(URI.create(body.instance()));
        }
        problem.setProperty("code", body.code());
        problem.setProperty("params", body.params());
        problem.setProperty("errors", body.errors());
        problem.setProperty("timestamp", body.timestamp());
        problem.setProperty("error", body.error());
        problem.setProperty("message", body.message());
        problem.setProperty("path", body.path());
        problem.setProperty("request_id", body.requestId());
        problem.setProperty("validation_errors", body.validationErrors());
        return problem;
    }

    private static String currentPath() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            return request.getRequestURI();
        }
        return null;
    }
}
