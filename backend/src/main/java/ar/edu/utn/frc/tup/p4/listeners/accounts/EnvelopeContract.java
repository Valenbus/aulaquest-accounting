package ar.edu.utn.frc.tup.p4.listeners.accounts;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.regex.Pattern;

// Reglas del sobre de contratos-kafka v8 (CLAUDE.md, Mensajeria): un evento
// que Accounting atiende y llega sin event_id UUID o con event_version distinto
// del entero 1 va al DLT. Cada listener lanza su propia excepcion.
/**
 * Chequeos del sobre compartidos por los listeners de Accounting.
 */
final class EnvelopeContract {
    /** Unica version del sobre que Accounting sabe leer. */
    static final long SUPPORTED_VERSION = 1L;
    /** UUID canonico: 8-4-4-4-12 digitos hexadecimales. */
    private static final Pattern UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private EnvelopeContract() {
    }

    /**
     * Indica si el eventId del sobre es un UUID en texto.
     * @param envelope sobre JSON
     * @return true si eventId es texto con forma de UUID
     */
    static boolean hasUuidEventId(JsonNode envelope) {
        JsonNode eventId = envelope.path("event_id");
        return eventId.isTextual() && UUID.matcher(eventId.asText()).matches();
    }

    /**
     * Indica si eventVersion es exactamente el entero soportado.
     * @param envelope sobre JSON
     * @return true si eventVersion es el entero 1
     */
    static boolean hasSupportedVersion(JsonNode envelope) {
        JsonNode version = envelope.path("event_version");
        return version.isIntegralNumber() && version.asLong() == SUPPORTED_VERSION;
    }

    /**
     * Describe el eventVersion recibido para el mensaje de error.
     * @param envelope sobre JSON
     * @return el valor recibido, o "(missing)"
     */
    static String describeVersion(JsonNode envelope) {
        JsonNode version = envelope.path("event_version");
        return version.isMissingNode() ? "(missing)" : version.toString();
    }
}
