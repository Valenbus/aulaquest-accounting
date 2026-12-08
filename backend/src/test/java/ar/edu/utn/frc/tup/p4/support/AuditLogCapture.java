package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.event.Level;

/**
 * Captura las lineas del logger accounting.audit mientras esta abierto, para
 * verificar la auditoria sin depender del nivel configurado en los tests.
 * Uso: try (AuditLogCapture audit = AuditLogCapture.start()) { ... }.
 */
public final class AuditLogCapture implements AutoCloseable {

    private final LogCapture capture = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO);

    private AuditLogCapture() {
    }

    /**
     * Empieza a capturar.
     * @return la captura abierta
     */
    public static AuditLogCapture start() {
        return new AuditLogCapture();
    }

    /**
     * Lineas capturadas que empiezan con una accion.
     * @param action prefijo de la linea, por ejemplo LIFE_PURCHASE_CREDITED
     * @return los mensajes ya formateados, en orden
     */
    public List<String> lines(String action) {
        return capture.messages().stream()
                .filter(message -> message.startsWith(action + " "))
                .toList();
    }

    /**
     * Campos clave=valor de una linea con el formato de AuditLogger, sin la
     * accion. Sirve para verificar un campo sin comparar la linea entera.
     * @param line una linea de auditoria
     * @return los campos, en el orden de la linea
     */
    public static Map<String, String> fields(String line) {
        Map<String, String> fields = new LinkedHashMap<>();
        String[] tokens = line.split(" ");
        for (int index = 1; index < tokens.length; index++) {
            String[] pair = tokens[index].split("=", 2);
            fields.put(pair[0], pair.length > 1 ? pair[1] : "");
        }
        return fields;
    }

    /** Deja el logger como estaba. */
    @Override
    public void close() {
        capture.close();
    }
}
