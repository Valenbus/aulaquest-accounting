package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidRetentionParameterException;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// PAR-16 is per organization: its override or the platform value. There
// is no local default or cache: without a usable answer the job deletes
// nothing for that organization on this run, never on a stale value.
// PAR-17 is not read: there is no warning period (decision 2026-10-23).
/** Reads the effective PAR-16 of one organization from Backoffice. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.audit.retention.enabled", havingValue = "true")
public class RetentionParametersClient {
    /** Years an archived cohort keeps its audit lines. */
    public static final String RETENTION_KEY = "PAR-16";
    /** Effective value of one parameter; the query is only compared with the token. */
    private static final String PARAMETER_PATH =
            "/api/backoffice/parameters/{key}/effective?organization_id={organizationId}";

    /** Calls through the Gateway, as Accounting. */
    private final GatewayClient gateway;
    /** Reads the answer as a Jackson 2 tree. */
    private final ObjectMapper objectMapper;

    /**
     * PAR-16 of the organization whose context the job opened.
     * @return PAR-16 in years
     * @throws ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException
     *         without an answer from Backoffice
     * @throws InvalidRetentionParameterException when an answer is not usable
     */
    public RetentionParameters fetch() {
        // The organization is only the one of the open context, as the token's.
        String organizationId = OrganizationContext.require();
        int years = wholeNumber(RETENTION_KEY, organizationId);
        try {
            return new RetentionParameters(years);
        } catch (IllegalArgumentException exception) {
            throw new InvalidRetentionParameterException(exception.getMessage(), exception);
        }
    }

    // The body is read as text, like CourseLifeParametersClient: the
    // Gateway client uses Jackson 3, and this class reads a Jackson 2 tree.
    private int wholeNumber(String key, String organizationId) {
        String body = gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, PARAMETER_PATH, String.class, key,
                organizationId);
        JsonNode response;
        try {
            response = objectMapper.readTree(body == null ? "" : body);
        } catch (JsonProcessingException exception) {
            throw new InvalidRetentionParameterException("Backoffice " + key + " answer is not valid JSON", exception);
        }
        if (response == null || !key.equals(response.path("key").asText(null))) {
            throw new InvalidRetentionParameterException("Backoffice answered another parameter instead of " + key,
                    null);
        }
        // A platform value has no organization; another one's is never used.
        JsonNode owner = response.path("organization_id");
        if (!owner.isMissingNode() && !owner.isNull() && !organizationId.equalsIgnoreCase(owner.asText())) {
            throw new InvalidRetentionParameterException("Backoffice answered " + key
                    + " of another organization", null);
        }
        JsonNode value = response.path("value");
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new InvalidRetentionParameterException("Backoffice " + key + " value is not a whole number", null);
        }
        return value.intValue();
    }
}
