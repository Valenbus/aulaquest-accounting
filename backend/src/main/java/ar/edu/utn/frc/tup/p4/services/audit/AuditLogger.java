package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceCorrelationFilter;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Escribe en el logger accounting.audit. Es el unico lugar del servicio que
 * lo hace, sin excepciones (lo controla AuditLoggerSingleWriterTest). Todas
 * las lineas salen con el mismo formato: la accion, los campos fijos
 * (actorType, actor, role, accountId, reference, result, reason) y despues
 * los detalles de la accion, todo como clave=valor. Un campo sin
 * valor sale como "-". El traceId, el spanId y el requestId no van en el
 * mensaje: los agrega el appender desde el MDC, igual que en el resto de los
 * logs. Auditar nunca rompe el flujo del llamador: record y recordNow no lanzan.
 * Con app.audit.store.enabled=true cada linea tambien se guarda en
 * audit_entries (AuditEntryStore), en la transaccion que corresponde segun
 * record o recordNow; si no se puede guardar, queda un ERROR tecnico y la
 * linea del log sale igual. Cada linea escrita suma a accounting.audit.lines
 * (AuditMetrics), con su accion y su resultado.
 */
@Component
// Dos loggers a proposito: el de auditoria y el tecnico que avisa si una linea no se pudo escribir.
@SuppressWarnings({"PMD.MoreThanOneLogger", "PMD.CommentSize"})
public final class AuditLogger {

    /** Nombre del logger de auditoria, el que tiene su propio appender. */
    public static final String LOGGER_NAME = "accounting.audit";

    /** Logger de auditoria. */
    private static final Logger AUDIT = LoggerFactory.getLogger(LOGGER_NAME);

    /** Logger tecnico, para avisar cuando una linea de auditoria no se pudo escribir. */
    private static final Logger LOGGER = LoggerFactory.getLogger(AuditLogger.class);

    /** Lo que se escribe cuando un campo no tiene valor. */
    private static final String ABSENT = "-";

    /** Lo que se escribe cuando el toString de un valor falla. */
    private static final String UNPRINTABLE = "!unprintable";

    /**
     * Lo que no puede quedar dentro de un valor: espacios (tambien los Unicode),
     * separadores de linea y caracteres de control o de formato. Romperian el
     * clave=valor o llegarian a la terminal como un escape.
     */
    private static final Pattern SEPARATORS = Pattern.compile("[\\p{javaWhitespace}\\p{Z}\\p{Cc}\\p{Cf}]+");

    /** Largo maximo de un valor: uno que viene de afuera no puede inflar la linea. */
    private static final int MAX_VALUE_LENGTH = 200;

    /** SQLState class of a transaction rollback: the database undid the whole transaction. */
    private static final String TRANSACTION_ROLLBACK_CLASS = "40";

    /** Clave del traceId en el MDC, la que pone el tracer. */
    private static final String MDC_TRACE_ID = "traceId";

    /** Donde se guardan las lineas, o null si solo van al log. */
    private final AuditEntryStore entries;

    /** Cuenta las lineas escritas, o null sin metricas (tests sin contexto). */
    private final AuditMetrics metrics;

    /** Solo log, sin guardar las lineas: la forma de los tests que no tienen base. */
    public AuditLogger() {
        this((AuditEntryStore) null);
    }

    /**
     * La forma del contexto de Spring: guarda las lineas si existe el
     * AuditEntryStore (app.audit.store.enabled=true) y las cuenta en
     * AuditMetrics.
     * @param stores el AuditEntryStore, si existe
     * @param auditMetrics las metricas de auditoria, si existen
     */
    @Autowired
    public AuditLogger(ObjectProvider<AuditEntryStore> stores, ObjectProvider<AuditMetrics> auditMetrics) {
        this(stores.getIfAvailable(), auditMetrics.getIfAvailable());
    }

    /**
     * Log y, ademas, las lineas guardadas en el store.
     * @param entryStore donde se guardan, o null para solo log
     */
    public AuditLogger(AuditEntryStore entryStore) {
        this(entryStore, null);
    }

    /**
     * Log, las lineas guardadas en el store y contadas en las metricas.
     * @param entryStore donde se guardan, o null para solo log
     * @param auditMetrics donde se cuentan, o null para no contarlas
     */
    public AuditLogger(AuditEntryStore entryStore, AuditMetrics auditMetrics) {
        this.entries = entryStore;
        this.metrics = auditMetrics;
    }

    /**
     * Audita una accion cuando su resultado es definitivo. Si hay una
     * transaccion abierta, la linea se escribe recien despues del commit, y si
     * la transaccion se revierte no se escribe: nunca queda una linea sin un
     * cambio detras. Sin transaccion, se escribe en el momento.
     * La fila de audit_entries va en la misma transaccion, asi que se revierte
     * con ella. En una transaccion de solo lectura (MySQL no deja insertar ahi)
     * va despues del commit, en una transaccion propia. Sin transaccion, en una
     * propia.
     * Desde un hook posterior al commit (TransactionalEventListener AFTER_COMMIT,
     * afterCommit) hay que usar recordNow: record no escribe nada ahi, porque
     * Spring no llama al afterCommit de una sincronizacion que se registra
     * durante el afterCommit.
     * No lanza: si la linea no se puede escribir, queda un ERROR tecnico. Unica
     * excepcion: si guardarla en la transaccion del llamador perdio un deadlock,
     * la base ya revirtio esa transaccion y la falla se propaga (#516, OBS-05).
     * @param event la accion auditada
     */
    // Se relanza la falla original del insert, no el envoltorio que la trajo hasta aca.
    @SuppressWarnings("PMD.PreserveStackTrace")
    public void record(AuditEvent event) {
        try {
            AuditEntry entry = entryOf(event);
            String line = format(entry);
            if (TransactionSynchronizationManager.isSynchronizationActive()
                    && TransactionSynchronizationManager.isActualTransactionActive()) {
                boolean readOnly = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
                if (!readOnly) {
                    store(entry, false);
                }
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        write(line, event);
                        if (readOnly) {
                            store(entry, true);
                        }
                    }
                });
                return;
            }
            write(line, event);
            store(entry, true);
        } catch (CallerTransactionLost lost) {
            // Unica excepcion a "no lanza": la base ya revirtio la transaccion del llamador.
            throw lost.failure;
        } catch (RuntimeException failure) {
            reportFailure(event, failure);
        }
    }

    /**
     * Audita una accion en el momento, aunque haya una transaccion abierta. Es
     * para lo que tiene que quedar registrado aunque la transaccion se
     * revierta: un rechazo que termina en una excepcion o un invariante roto.
     * Tambien es el que se usa desde un hook posterior al commit.
     * La fila de audit_entries va en una transaccion propia, que queda aunque
     * la del llamador se revierta.
     * No lanza: si la linea no se puede escribir, queda un ERROR tecnico.
     * @param event la accion auditada
     */
    public void recordNow(AuditEvent event) {
        try {
            AuditEntry entry = entryOf(event);
            write(format(entry), event);
            store(entry, true);
        } catch (RuntimeException failure) {
            reportFailure(event, failure);
        }
    }

    // Corre tambien dentro del afterCommit, con el dato ya confirmado: una falla
    // del backend de logs o de las metricas no puede llegarle al llamador ni
    // saltear la fila de audit_entries que se guarda despues. Se cuenta solo la
    // linea que se escribio, igual que el log.
    private void write(String line, AuditEvent event) {
        try {
            if (event.getResult() == AuditResult.CRITICAL) {
                AUDIT.error("{}", line);
            } else {
                AUDIT.info("{}", line);
            }
        } catch (RuntimeException failure) {
            LOGGER.error("Audit line could not be written", failure);
            return;
        }
        if (metrics != null) {
            try {
                metrics.line(event.getAction(), event.getResult());
            } catch (RuntimeException failure) {
                LOGGER.warn("Audit line metric for {} could not be recorded", event.getAction(), failure);
            }
        }
    }

    // Igual que write: una falla al guardar no le llega al llamador, y si fue
    // dentro de su transaccion no la marca para revertir (JdbcAuditEntryStore).
    // Salvo una: si el insert dentro de la transaccion del llamador perdio un
    // deadlock (SQLState clase 40), InnoDB ya revirtio la transaccion entera, no
    // solo la sentencia. Tragarla dejaria seguir al llamador sobre una transaccion
    // que ya no existe y su commit confirmaria solo lo que escribio despues: se
    // propaga, para que se revierta todo y se reintente (#516, OBS-05). Un timeout
    // de lock (1205) solo revierte la sentencia y se sigue tragando.
    private void store(AuditEntry entry, boolean apart) {
        if (entries == null) {
            return;
        }
        try {
            if (apart) {
                entries.insertApart(entry);
            } else {
                entries.insert(entry);
            }
        } catch (RuntimeException failure) {
            LOGGER.error("Audit entry for {} could not be stored", entry.action(), failure);
            if (!apart && rolledBackByDatabase(failure)) {
                throw new CallerTransactionLost(failure);
            }
        }
    }

    /**
     * Whether the database rolled back the whole transaction: an SQLState of
     * class 40 (MySQL 1213, deadlock, is 40001) anywhere in the cause chain.
     * @param failure failure of the insert
     * @return true when the caller's transaction no longer exists
     */
    static boolean rolledBackByDatabase(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && sql.getSQLState().startsWith(TRANSACTION_ROLLBACK_CLASS)) {
                return true;
            }
        }
        return false;
    }

    /** Carries a failure that has to reach the caller through record's catch-all. */
    private static final class CallerTransactionLost extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /** The original failure, rethrown as is. */
        private final RuntimeException failure;

        CallerTransactionLost(RuntimeException lost) {
            super(lost);
            this.failure = lost;
        }
    }

    private static void reportFailure(AuditEvent event, RuntimeException failure) {
        LOGGER.error("Audit line for {} could not be written", event == null ? null : event.getAction(), failure);
    }

    // La linea del log y la fila salen de los mismos valores limpios.
    private static AuditEntry entryOf(AuditEvent event) {
        AuditActor actor = event.getActor();
        Map<String, String> details = new LinkedHashMap<>();
        for (Map.Entry<String, Object> detail : event.getDetails().entrySet()) {
            details.put(detail.getKey(), clean(detail.getValue()));
        }
        return new AuditEntry(event.getAction(), actor.type(), clean(actor.id()), clean(actor.role()),
                clean(event.getAccountId()), clean(event.getReference()), event.getResult(),
                clean(event.getReason()), details, clean(MDC.get(MDC_TRACE_ID)),
                clean(MDC.get(TraceCorrelationFilter.MDC_REQUEST_ID)), OrganizationContext.current().orElse(null));
    }

    private static String format(AuditEntry entry) {
        StringBuilder line = new StringBuilder(entry.action());
        append(line, "actorType", entry.actorType().name());
        append(line, "actor", entry.actor());
        append(line, "role", entry.role());
        append(line, "accountId", entry.accountId());
        append(line, "reference", entry.reference());
        append(line, "result", entry.result().name());
        append(line, "reason", entry.reason());
        for (Map.Entry<String, String> detail : entry.details().entrySet()) {
            append(line, detail.getKey(), detail.getValue());
        }
        return line.toString();
    }

    private static void append(StringBuilder line, String key, String value) {
        line.append(' ').append(key).append('=').append(value == null ? ABSENT : value);
    }

    // null si no hay valor: en la linea sale como ABSENT y en la fila como NULL.
    private static String clean(Object value) {
        if (value == null) {
            return null;
        }
        String text = SEPARATORS.matcher(print(value).strip()).replaceAll("_");
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_VALUE_LENGTH ? text.substring(0, MAX_VALUE_LENGTH) : text;
    }

    // Un valor cuyo toString falla no puede tirar la linea entera,
    // ni la transaccion del llamador.
    private static String print(Object value) {
        try {
            return String.valueOf(value);
        } catch (RuntimeException failure) {
            LOGGER.warn("Audit value of type {} could not be printed", value.getClass().getName(), failure);
            return UNPRINTABLE;
        }
    }
}
