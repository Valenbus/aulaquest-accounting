package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// El valor se pide siempre para una organizacion, con /effective dentro de su
// contexto, como RetentionParametersClient con PAR-16: el token sale con esa
// organizacion y la query solo se compara con el. Backoffice devuelve su override
// o el global. No hay una lectura global suelta porque el token de servicio es
// por organizacion. Un 404 (la clave todavia no tiene definicion en Backoffice) o
// una respuesta que no sirve dejan el valor anterior; una falla de red se propaga
// y la atrapa el job, que reintenta en la proxima corrida.
/**
 * Reads the effective t08.holds.* value of one organization from Backoffice
 * and applies it to the cache.
 */
public class HoldParametersRefresher {

    /** Action of the audit line. */
    static final String ACTION = "HOLD_PARAMETER_UPDATE";
    /** Backoffice path of the value in force for the organization of the token. */
    private static final String ORGANIZATION_PATH =
            "/api/backoffice/parameters/{key}/effective?organization_id={organizationId}";
    /** Log of the refresher. */
    private static final Logger LOGGER = LoggerFactory.getLogger(HoldParametersRefresher.class);

    /** Values in force. */
    private final HoldParametersCache cache;
    /** Calls through the Gateway, as Accounting. */
    private final GatewayClient gateway;
    /** Reads the answer as a Jackson 2 tree. */
    private final ObjectMapper objectMapper;
    /** Writer of the audit line. */
    private final AuditLogger audit;
    /** Last 404, unusable answer or rejection of each key, logged once. */
    private final Map<String, String> lastNotice = new ConcurrentHashMap<>();

    /**
     * Builds the refresher.
     * @param parameterCache values in force
     * @param gatewayClient calls through the Gateway
     * @param mapper JSON reader
     * @param auditLogger writer of the audit line
     */
    public HoldParametersRefresher(HoldParametersCache parameterCache, GatewayClient gatewayClient,
                                   ObjectMapper mapper, AuditLogger auditLogger) {
        this.cache = Objects.requireNonNull(parameterCache, "cache");
        this.gateway = Objects.requireNonNull(gatewayClient, "gateway");
        this.objectMapper = Objects.requireNonNull(mapper, "objectMapper");
        this.audit = Objects.requireNonNull(auditLogger, "audit");
    }

    /**
     * Asks Backoffice for the effective value of a key in one organization and
     * applies it.
     * @param organizationId organization to read
     * @param key one of {@link HoldParametersCache#KEYS}
     * @return what happened to the value, empty without a usable value
     * @throws GatewayCallException when Backoffice cannot be reached
     */
    public Optional<HoldParameterUpdate> refresh(String organizationId, String key) {
        String organization = Objects.requireNonNull(organizationId, "organizationId");
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organization)) {
            return refreshInScope(organization, key);
        }
    }

    private Optional<HoldParameterUpdate> refreshInScope(String organizationId, String key) {
        Optional<Long> value = fetch(organizationId, key);
        if (value.isEmpty()) {
            return Optional.empty();
        }
        HoldParameterUpdate result = cache.apply(organizationId, key, value.get());
        if (result == HoldParameterUpdate.REJECTED) {
            // El mismo valor rechazado no se vuelve a auditar en cada corrida.
            if (notice(organizationId, key, "REJECTED:" + value.get())) {
                LOGGER.warn("Hold parameter {}={} ({}) is outside the catalog rules; keeping {}", key,
                        value.get(), organizationId, cache.valueOf(organizationId, key));
                audit.recordNow(line(organizationId, key, value.get(), AuditResult.REJECTED)
                        .reason("OUT_OF_RANGE").build());
            }
            return Optional.of(result);
        }
        lastNotice.remove(noticeKey(organizationId, key));
        if (result == HoldParameterUpdate.UPDATED) {
            audit.recordNow(line(organizationId, key, value.get(), AuditResult.SUCCESS).build());
        }
        return Optional.of(result);
    }

    // La linea sale con la organizacion del contexto abierto.
    private AuditEvent.Builder line(String organizationId, String key, long value, AuditResult result) {
        return AuditEvent.of(ACTION, AuditActor.system(), result)
                .reference(key)
                .detail("paramKey", key)
                .detail("value", value)
                .detail("inForce", cache.valueOf(organizationId, key));
    }

    // Cada 5 minutos se lee lo mismo: un 404, una respuesta que no sirve o un
    // rechazo se loguean solo cuando cambian, no en cada corrida.
    private boolean notice(String organizationId, String key, String outcome) {
        return !outcome.equals(lastNotice.put(noticeKey(organizationId, key), outcome));
    }

    private static String noticeKey(String organizationId, String key) {
        return organizationId + "|" + key;
    }

    // El cuerpo se lee como texto, como RetentionParametersClient: el cliente
    // del Gateway usa Jackson 3 y esta clase lee un arbol de Jackson 2.
    private Optional<Long> fetch(String organizationId, String key) {
        String body;
        try {
            body = gateway.get(ServiceTarget.BACKOFFICE_PARAMETERS, ORGANIZATION_PATH, String.class, key,
                    organizationId);
        } catch (GatewayCallException exception) {
            if (exception.getReason() == GatewayCallException.Reason.NOT_FOUND) {
                if (notice(organizationId, key, "MISSING")) {
                    LOGGER.info("Backoffice has no value for {} ({}); keeping {}", key, organizationId,
                            cache.valueOf(organizationId, key));
                }
                return Optional.empty();
            }
            throw exception;
        }
        Optional<Long> value = wholeValue(body, organizationId, key);
        if (value.isEmpty() && notice(organizationId, key, "UNUSABLE")) {
            LOGGER.warn("Backoffice answer for {} ({}) is not a whole number of that key; keeping {}", key,
                    organizationId, cache.valueOf(organizationId, key));
        }
        return value;
    }

    private Optional<Long> wholeValue(String body, String organizationId, String key) {
        JsonNode response;
        try {
            response = objectMapper.readTree(body == null ? "" : body);
        } catch (JsonProcessingException exception) {
            return Optional.empty();
        }
        if (response == null || !key.equals(response.path("key").asText(null))
                || belongsToAnotherOrganization(response, organizationId)) {
            return Optional.empty();
        }
        JsonNode value = response.path("value");
        if (!value.isIntegralNumber() || !value.canConvertToLong()) {
            return Optional.empty();
        }
        return Optional.of(value.longValue());
    }

    // /effective siempre devuelve la organizacion pedida, incluso si el valor
    // viene del scope de plataforma. Una respuesta sin dueño se aplica igual,
    // como en RetentionParametersClient: se pidio el efectivo de esta
    // organizacion con su propio token, y Backoffice podria mandar null en los
    // valores heredados. Solo se descarta la de otra organizacion.
    private static boolean belongsToAnotherOrganization(JsonNode response, String organizationId) {
        JsonNode owner = response.path("organization_id");
        if (owner.isMissingNode() || owner.isNull()) {
            return false;
        }
        return !organizationId.equalsIgnoreCase(owner.asText());
    }
}
