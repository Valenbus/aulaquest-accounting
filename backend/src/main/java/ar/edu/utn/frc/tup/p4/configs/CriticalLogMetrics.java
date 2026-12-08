package ar.edu.utn.frc.tup.p4.configs;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.core.filter.CompositeFilter;
import org.apache.logging.log4j.message.Message;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Cuenta los invariantes rotos que se loguean como ERROR con el prefijo
 * "CRITICAL:" (docs/observability/logs.md), por dominio (B4). No toca ningun
 * punto de llamada: un filtro de Log4j2 sobre el logger raiz mira cada evento
 * de nivel ERROR y, si el mensaje empieza con el prefijo, suma a
 * accounting.logs.critical con el dominio del paquete del logger. La auditoria
 * no cuenta aca: AuditLogger escribe con el formato "{}" (nunca empieza con el
 * prefijo) y sus CRITICAL los cuenta accounting.audit.lines. Es la unica clase que usa la API de Log4j
 * (excepcion de NO_LOG4J_API en ObservabilityArchTest). El filtro nunca
 * descarta un evento y nunca lanza.
 */
@Component
@SuppressWarnings("PMD.CommentSize") // el javadoc explica por que esta es la unica clase con la API de Log4j
public final class CriticalLogMetrics implements DisposableBean {

    /** Invariantes rotos logueados como CRITICAL, por dominio. */
    public static final String CRITICAL = "accounting.logs.critical";

    /** Prefijo del mensaje que marca un invariante roto. */
    public static final String PREFIX = "CRITICAL:";

    /** Paquete base del servicio; lo que sigue dice el dominio. */
    private static final String BASE_PACKAGE = "ar.edu.utn.frc.tup.p4.";

    /** Valor del tag para un logger que no esta en ningun dominio conocido. */
    private static final String OTHER = "other";

    /** Dominios del servicio: los paquetes de services y services.impl. */
    private static final List<String> DOMAINS = List.of("accounts", "audit", "catalog",
            "challenges", "coinholds", "coins", "gateway", "inventory", "jobs", "lifeholds", "lives", "messaging",
            "tracing",
            OTHER);

    /** Un contador por dominio, registrados en 0 al arrancar. */
    private final Map<String, Counter> counters;

    /** El filtro que se agrega al logger raiz. */
    private final CriticalFilter filter = new CriticalFilter();

    /** Vuelve a agregar el filtro si Log4j2 se reconfigura. */
    private final PropertyChangeListener reconfiguration = this::onReconfiguration;

    /** Contexto de Log4j2 de la aplicacion. */
    private final LoggerContext context;

    /**
     * Registra un contador por dominio y engancha el filtro en el logger raiz.
     * @param registry registro de Micrometer de la aplicacion
     */
    @Autowired
    public CriticalLogMetrics(MeterRegistry registry) {
        this(registry, (LoggerContext) LogManager.getContext(false));
    }

    /**
     * Lo mismo sobre otro contexto de Log4j2: lo usan los tests que
     * reconfiguran, para no tocar el de la aplicacion.
     * @param registry registro de Micrometer
     * @param loggerContext contexto de Log4j2 donde se engancha el filtro
     */
    CriticalLogMetrics(MeterRegistry registry, LoggerContext loggerContext) {
        this.counters = DOMAINS.stream().collect(Collectors.toUnmodifiableMap(Function.identity(),
                domain -> Counter.builder(CRITICAL)
                        .description("Broken invariants logged as ERROR with the CRITICAL: prefix, by domain")
                        .tag("domain", domain)
                        .register(registry)));
        this.context = loggerContext;
        attach(context.getConfiguration());
        context.addPropertyChangeListener(reconfiguration);
    }

    /**
     * El dominio de un logger: el primer tramo de su paquete, despues de
     * services e impl, que sea un dominio conocido.
     * @param loggerName nombre del logger (la clase que loguea)
     * @return el dominio, u other
     */
    static String domainOf(String loggerName) {
        if (loggerName == null || !loggerName.startsWith(BASE_PACKAGE)) {
            return OTHER;
        }
        for (String segment : loggerName.substring(BASE_PACKAGE.length()).split("\\.")) {
            if (DOMAINS.contains(segment)) {
                return segment;
            }
        }
        return OTHER;
    }

    /** Saca el filtro y deja de escuchar las reconfiguraciones. */
    @Override
    public void destroy() {
        context.removePropertyChangeListener(reconfiguration);
        context.getConfiguration().getRootLogger().removeFilter(filter);
    }

    // updateLoggers tambien avisa PROPERTY_CONFIG, con la misma configuracion: solo
    // una configuracion que todavia no tiene el filtro lo necesita otra vez.
    private void onReconfiguration(PropertyChangeEvent event) {
        if (LoggerContext.PROPERTY_CONFIG.equals(event.getPropertyName())
                && event.getNewValue() instanceof Configuration configuration) {
            attach(configuration);
        }
    }

    // El filtro de un LoggerConfig se lee en cada evento: no hace falta updateLoggers,
    // que ademas volveria a avisar la reconfiguracion.
    private void attach(Configuration configuration) {
        LoggerConfig root = configuration.getRootLogger();
        if (!hasFilter(root)) {
            root.addFilter(filter);
        }
    }

    private boolean hasFilter(LoggerConfig root) {
        Filter current = root.getFilter();
        if (current instanceof CompositeFilter composite) {
            return Arrays.asList(composite.getFiltersArray()).contains(filter);
        }
        return filter.equals(current);
    }

    /** Cuenta y deja pasar: nunca cambia que se escribe. */
    private final class CriticalFilter extends AbstractFilter {

        CriticalFilter() {
            super(Result.NEUTRAL, Result.NEUTRAL);
            start();
        }

        @Override
        public Result filter(LogEvent event) {
            try {
                if (event.getLevel() == Level.ERROR && isCritical(event.getMessage())) {
                    counters.get(domainOf(event.getLoggerName())).increment();
                }
            } catch (RuntimeException ignored) {
                // Contar nunca rompe un log.
            }
            return Result.NEUTRAL;
        }

        private boolean isCritical(Message message) {
            if (message == null) {
                return false;
            }
            String format = message.getFormat();
            return (format != null ? format : message.getFormattedMessage()).startsWith(PREFIX);
        }
    }
}
