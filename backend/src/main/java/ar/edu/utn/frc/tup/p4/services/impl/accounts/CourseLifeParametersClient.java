package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidLifeParameterResponseException;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// Courses resuelve el valor efectivo (override de la cohorte o global de Backoffice) y devuelve
// "value" tal cual lo valida Backoffice para PAR-12: {"initial_lives", "max_lives"}
// (LivesRules de tpi-backoffice; el ejemplo del documento de Cursos usa otros nombres).
// Accounting usa siempre "value" y nunca combina por su cuenta (mode y overridden son
// solo diagnostico). configuration_revision es la version que se informa.
/** Reads the effective PAR-12 of one cohort from Courses through the Gateway, as a service. */
@Component
@RequiredArgsConstructor
public class CourseLifeParametersClient {
    /** Course parameter Accounting reads. */
    public static final String PARAMETER_KEY = "PAR-12";
    private static final String PARAMETER_PATH =
            "/api/course/course-cohorts/{courseCohortId}/parameters/{key}?organization_id={organizationId}";

    private final GatewayClient gateway;
    private final ObjectMapper objectMapper;

    // The body is asked for as text and read here, like BackofficeLifeParametersClient: the Gateway
    // client converts JSON with Jackson 3, which cannot build the Jackson 2 JsonNode read below.
    /**
     * Asks Courses for the effective PAR-12 of a cohort.
     * @param courseCohortId cohort the operation applies to
     * @return the effective snapshot; its version is Courses' configuration_revision (0 if absent)
     * @throws ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException when Courses cannot
     *         be reached or refuses the call (a missing or inactive cohort is a 403 of Courses)
     * @throws InvalidLifeParameterResponseException when the answer is not a PAR-12 of that cohort
     */
    public LifeParameters fetch(String courseCohortId) {
        String body = gateway.get(ServiceTarget.COURSE_PARAMETERS, PARAMETER_PATH, String.class,
                courseCohortId, PARAMETER_KEY, organization());
        if (body == null) {
            throw new InvalidLifeParameterResponseException("Courses PAR-12 answer has no body", null,
                    new IllegalArgumentException("empty body"));
        }
        JsonNode response;
        try {
            response = objectMapper.readTree(body);
        } catch (JsonProcessingException exception) {
            throw new InvalidLifeParameterResponseException(
                    "Courses PAR-12 answer is not valid JSON", null, exception);
        }
        Object version = response.path("configuration_revision").numberValue();
        try {
            return read(response, courseCohortId);
        } catch (IllegalArgumentException exception) {
            throw new InvalidLifeParameterResponseException(exception.getMessage(), version, exception);
        }
    }

    // Courses requires a service principal to assert the organization in the query (decision P9).
    // A person reaches this client with the organization the Gateway injected; without one the
    // blank value keeps the call fail-closed.
    private static String organization() {
        return OrganizationContext.current().orElse("");
    }

    private static LifeParameters read(JsonNode response, String courseCohortId) {
        if (!response.isObject()) {
            throw new IllegalArgumentException("Courses PAR-12 answer is not an object");
        }
        if (!PARAMETER_KEY.equalsIgnoreCase(text(response, "key"))) {
            throw new IllegalArgumentException("Courses returned a different parameter key");
        }
        if (!courseCohortId.equalsIgnoreCase(text(response, "course_cohort_id"))) {
            throw new IllegalArgumentException("Courses returned another cohort");
        }
        JsonNode value = response.path("value");
        int initialLives = (int) integral(value.path("initial_lives"), "value.initial_lives", Integer.MAX_VALUE);
        int maxLives = (int) integral(value.path("max_lives"), "value.max_lives", Integer.MAX_VALUE);
        if (initialLives > maxLives) {
            throw new IllegalArgumentException("Courses PAR-12 initial_lives exceeds max_lives");
        }
        JsonNode revision = response.path("configuration_revision");
        long version = revision.isMissingNode() || revision.isNull()
                ? 0 : integral(revision, "configuration_revision", Long.MAX_VALUE);
        return new LifeParameters(version, initialLives, maxLives);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Courses PAR-12 answer is missing " + field);
        }
        return value.asText();
    }

    private static long integral(JsonNode node, String field, long maximum) {
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException("Courses PAR-12 " + field + " must be an integer");
        }
        long number = node.longValue();
        if (number < 0 || number > maximum) {
            throw new IllegalArgumentException("Courses PAR-12 " + field + " is out of range");
        }
        return number;
    }
}
