package ar.edu.utn.frc.tup.p4.support;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.slf4j.event.Level;

/**
 * Captura las lineas de un logger mientras esta abierto, para verificar un log
 * sin depender del nivel configurado en los tests. Es el unico lugar de los
 * tests que conoce el backend (Log4j2): un test nunca importa sus clases.
 * Uso: try (LogCapture log = LogCapture.start("accounting.audit", Level.INFO)) { ... }.
 * Cambia la configuracion global del logger mientras esta abierto: no sirve con
 * tests en paralelo, y el contexto de Spring tiene que estar levantado antes de abrirlo.
 */
public final class LogCapture implements AutoCloseable {

    private final LoggerContext context = (LoggerContext) LogManager.getContext(false);
    private final String loggerName;
    private final ListAppender appender = new ListAppender("capture-" + UUID.randomUUID());
    private final boolean hadOwnConfig;
    private final org.apache.logging.log4j.Level previousLevel;

    private LogCapture(String loggerName, Level level) {
        this.loggerName = loggerName;
        Configuration configuration = context.getConfiguration();
        LoggerConfig previous = configuration.getLoggers().get(loggerName);
        this.hadOwnConfig = previous != null;
        this.previousLevel = previous == null ? null : previous.getLevel();
        LoggerConfig config = previous;
        if (config == null) {
            config = new LoggerConfig(loggerName, null, true);
            configuration.addLogger(loggerName, config);
        }
        config.setLevel(org.apache.logging.log4j.Level.valueOf(level.name()));
        appender.start();
        config.addAppender(appender, null, null);
        context.updateLoggers();
    }

    /**
     * Empieza a capturar un logger por nombre.
     * @param loggerName nombre del logger, por ejemplo accounting.audit
     * @param level nivel minimo que se captura
     * @return la captura abierta
     */
    public static LogCapture start(String loggerName, Level level) {
        return new LogCapture(loggerName, level);
    }

    /**
     * Empieza a capturar el logger de una clase.
     * @param type clase duena del logger
     * @param level nivel minimo que se captura
     * @return la captura abierta
     */
    public static LogCapture start(Class<?> type, Level level) {
        return new LogCapture(type.getName(), level);
    }

    /**
     * Lineas capturadas hasta ahora, en orden.
     * @return una copia de las lineas
     */
    public List<Line> lines() {
        return List.copyOf(appender.lines);
    }

    /**
     * Lineas capturadas de un nivel.
     * @param level nivel buscado
     * @return las lineas de ese nivel, en orden
     */
    public List<Line> lines(Level level) {
        return appender.lines.stream().filter(line -> line.level() == level).toList();
    }

    /**
     * Mensajes capturados, ya formateados.
     * @return los mensajes, en orden
     */
    public List<String> messages() {
        return appender.lines.stream().map(Line::message).toList();
    }

    /** Deja el logger como estaba. */
    @Override
    public void close() {
        Configuration configuration = context.getConfiguration();
        LoggerConfig config = configuration.getLoggers().get(loggerName);
        if (config != null) {
            config.removeAppender(appender.getName());
            if (hadOwnConfig) {
                config.setLevel(previousLevel);
            } else {
                configuration.removeLogger(loggerName);
            }
        }
        context.updateLoggers();
        appender.stop();
    }

    /**
     * Una linea capturada.
     * @param level nivel con el que se logueo
     * @param message mensaje ya formateado
     * @param loggedAt instante del log
     * @param traceId traceId del MDC al loguear, o null si no habia
     */
    public record Line(Level level, String message, Instant loggedAt, String traceId) {
    }

    /** Guarda cada evento como una linea inmutable: Log4j2 reusa sus eventos. */
    private static final class ListAppender extends AbstractAppender {

        private final List<Line> lines = new CopyOnWriteArrayList<>();

        private ListAppender(String name) {
            super(name, null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            lines.add(new Line(
                    Level.valueOf(event.getLevel().name()),
                    event.getMessage().getFormattedMessage(),
                    Instant.ofEpochMilli(event.getTimeMillis()),
                    event.getContextData().getValue("traceId")));
        }
    }
}
