package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.services.accounts.OrganizationAssertionMetrics;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.resource.NoResourceFoundException;

// ORG-PARAMS plan, section 2: X-Organization-Id is the only source of the
// tenant. A person without one gets the 404 of a missing route, so nothing
// says whether the resource exists; a service gets 403 organization-required.
// A service's organization_id query is only compared: absent passes, another
// one is 403 organization-mismatch, a malformed one is a 400.
/**
 * Requires the caller's organization on every private route, before the handler
 * and its role check run.
 */
@RequiredArgsConstructor
public class OrganizationContextInterceptor implements HandlerInterceptor {

    /** Authority of a service caller. */
    private static final String SERVICE_ROLE = PlatformRoles.AUTHORITY_PREFIX + PlatformRoles.MS;

    /** Count of how services assert the organization. */
    private final OrganizationAssertionMetrics metrics;

    /**
     * A person without organization gets a 404; a service without it, a 403.
     * @param request incoming request
     * @param response outgoing response
     * @param handler the matched handler
     * @return true when the request goes on
     * @throws NoResourceFoundException the generic 404
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws NoResourceFoundException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            // The security chain already answered: nothing to require here.
            return true;
        }
        if (isService(authentication)) {
            requireHeaderAndCompare(request);
        } else if (OrganizationContext.current().isEmpty()) {
            throw notFound(request);
        }
        return true;
    }

    private void requireHeaderAndCompare(HttpServletRequest request) {
        String organization = OrganizationContext.current().orElse(null);
        if (organization == null) {
            // The filter drops a malformed header: say so instead of "missing".
            boolean malformed = request.getHeader(OrganizationContext.HEADER) != null
                    && !request.getHeader(OrganizationContext.HEADER).isBlank();
            metrics.assertion(malformed ? OrganizationAssertionMetrics.Result.INVALID
                    : OrganizationAssertionMetrics.Result.REQUIRED);
            throw new BusinessException(ApiErrorCode.ORGANIZATION_REQUIRED, malformed
                    ? "The " + OrganizationContext.HEADER + " header of the Gateway is not a valid UUID"
                    : "A service call to this route needs the organization of the Gateway header");
        }
        String asserted = request.getParameter(OrganizationContext.QUERY_PARAMETER);
        if (asserted == null) {
            metrics.assertion(OrganizationAssertionMetrics.Result.ABSENT);
        } else if (!OrganizationContext.isValid(asserted)) {
            metrics.assertion(OrganizationAssertionMetrics.Result.INVALID);
            throw new BusinessException(ApiErrorCode.INVALID_PARAMETER,
                    "organization_id is not a valid UUID");
        } else if (!organization.equalsIgnoreCase(asserted)) {
            metrics.assertion(OrganizationAssertionMetrics.Result.MISMATCH);
            throw new BusinessException(ApiErrorCode.ORGANIZATION_MISMATCH,
                    "The organization_id of the query is not the organization of the caller");
        } else {
            metrics.assertion(OrganizationAssertionMetrics.Result.PRESENT);
        }
    }

    private static boolean isService(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .anyMatch(authority -> SERVICE_ROLE.equals(authority.getAuthority()));
    }

    // The very exception Spring raises for a route that does not exist, so the
    // global handler answers both with the same body.
    private static NoResourceFoundException notFound(HttpServletRequest request) {
        return new NoResourceFoundException(HttpMethod.valueOf(request.getMethod()), request.getRequestURI(),
                request.getRequestURI());
    }
}
