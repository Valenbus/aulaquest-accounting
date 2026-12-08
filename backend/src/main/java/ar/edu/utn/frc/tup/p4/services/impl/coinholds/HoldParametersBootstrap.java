package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics.ParametersResult;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.scheduling.annotation.Scheduled;

// Accounting no consume administration.events (se borro con PAR-12 de
// Backoffice, #418), asi que los t08.holds.* se leen con el GET: una vez al
// arrancar, antes de que arranquen los listeners, y despues cada
// app.holds.parameters.refresh-delay. Cada corrida lee el valor efectivo de
// cada organizacion con cuentas: Backoffice devuelve su override o el global,
// y el token de servicio es por organizacion, asi que no hay una lectura
// global suelta. Una organizacion nueva entra en la corrida siguiente. Un
// cambio del ADMIN tarda como mucho ese intervalo y solo vale para los holds
// que se crean o extienden despues. A diferencia de PAR-12, estos parametros
// tienen un valor de fabrica seguro: si Backoffice no contesta, queda el valor
// vigente y se reintenta despues.
/**
 * Reads the effective t08.holds.* values of every organization, at startup
 * and periodically.
 */
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: one @param per constructor argument
public final class HoldParametersBootstrap implements SmartInitializingSingleton {

    /** Log of the job. */
    private static final Logger LOGGER = LoggerFactory.getLogger(HoldParametersBootstrap.class);
    /** Span of each run, so the GETs carry a traceparent. */
    private static final String SPAN_NAME = "hold-parameters-refresh";
    /** Budget of the startup load. */
    public static final Duration DEFAULT_STARTUP_BUDGET = Duration.ofSeconds(10);
    /** A run without a budget: the periodic one. */
    private static final long NO_DEADLINE = Long.MIN_VALUE;

    /** Reads and applies each key. */
    private final HoldParametersRefresher refresher;
    /** Organizations with accounts. */
    private final CoinHoldRepository holds;
    /** Opens the trace of each run. */
    private final TracePropagation tracePropagation;
    /** Most time the startup load may take before it leaves the rest to the next run. */
    private final Duration startupBudget;
    /** Clock of that budget, in nanoseconds. */
    private final LongSupplier nanoClock;
    /** Counts each organization read by result (JOB-01). */
    private final CoinHoldMetrics metrics;

    /**
     * Builds the job.
     * @param valueReader reads and applies each key
     * @param holdRepository lists the organizations with accounts
     * @param tracing opens the trace of each run
     * @param holdMetrics counts each organization read
     */
    public HoldParametersBootstrap(HoldParametersRefresher valueReader, CoinHoldRepository holdRepository,
                                   TracePropagation tracing, CoinHoldMetrics holdMetrics) {
        this(valueReader, holdRepository, tracing, holdMetrics, DEFAULT_STARTUP_BUDGET, System::nanoTime);
    }

    /**
     * Builds the job with its own startup budget and clock.
     * @param valueReader reads and applies each key
     * @param holdRepository lists the organizations with accounts
     * @param tracing opens the trace of each run
     * @param holdMetrics counts each organization read
     * @param budget most time the startup load may take
     * @param clock clock of that budget, in nanoseconds
     */
    public HoldParametersBootstrap(HoldParametersRefresher valueReader, CoinHoldRepository holdRepository,
                                   TracePropagation tracing, CoinHoldMetrics holdMetrics, Duration budget,
                                   LongSupplier clock) {
        this.metrics = Objects.requireNonNull(holdMetrics, "metrics");
        this.refresher = Objects.requireNonNull(valueReader, "refresher");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.tracePropagation = Objects.requireNonNull(tracing, "tracePropagation");
        this.startupBudget = Objects.requireNonNull(budget, "startupBudget");
        this.nanoClock = Objects.requireNonNull(clock, "clock");
    }

    // SCALE-07: la carga del arranque corre antes de que arranquen los listeners, asi
    // los primeros comandos ya usan el valor de cada organizacion. Son 4 GET por
    // organizacion, en serie: con muchas organizaciones o un Backoffice lento demoraba
    // el arranque minutos. Con el tope, las que no entran siguen con el valor de
    // fabrica hasta la corrida periodica.
    @Override
    public void afterSingletonsInstantiated() {
        long deadline = nanoClock.getAsLong() + startupBudget.toNanos();
        tracePropagation.newTrace(SPAN_NAME, () -> loadAll(deadline));
    }

    /** Reads every key again, for each organization with accounts. */
    @Scheduled(initialDelayString = "${app.holds.parameters.refresh-delay:300000}",
            fixedDelayString = "${app.holds.parameters.refresh-delay:300000}")
    public void refreshAll() {
        tracePropagation.newTrace(SPAN_NAME, () -> loadAll(NO_DEADLINE));
    }

    // deadline en System.nanoTime, o NO_DEADLINE en la corrida periodica.
    private void loadAll(long deadline) {
        List<String> organizations;
        try {
            organizations = holds.findOrganizationsWithAccounts();
        } catch (RuntimeException exception) {
            LOGGER.warn("Could not list the organizations with accounts ({}); keeping the values in "
                    + "force until the next run", exception.getClass().getSimpleName());
            return;
        }
        // Cada organizacion usa su propio token. Si una falla, se saltean sus
        // claves restantes para no repetir el mismo error y las demas siguen.
        // Si Backoffice o el Gateway no contestan (UNAVAILABLE), la caida es de
        // todas: se corta la corrida para no esperar un timeout por organizacion
        // en el hilo de arranque. El token que no se pudo emitir tambien llega
        // como UNAVAILABLE, pero es de una sola organizacion (suspendida, o sin
        // organization_assert): esa se saltea y las demas siguen.
        for (int index = 0; index < organizations.size(); index++) {
            if (deadline != NO_DEADLINE && nanoClock.getAsLong() - deadline >= 0) {
                LOGGER.warn("Startup load of the hold parameters used its {} s budget; {} of {} organizations "
                        + "keep the factory values until the next run", startupBudget.toSeconds(),
                        organizations.size() - index, organizations.size());
                for (int rest = index; rest < organizations.size(); rest++) {
                    metrics.parametersRead(ParametersResult.DEFERRED);
                }
                return;
            }
            Outcome outcome = loadOrganization(organizations.get(index));
            metrics.parametersRead(outcome.result);
            if (outcome == Outcome.UNAVAILABLE) {
                return;
            }
        }
    }

    // The keys of one organization: the first failure skips the rest of them.
    private Outcome loadOrganization(String organizationId) {
        for (String key : HoldParametersCache.KEYS) {
            Outcome outcome = load(organizationId, key);
            if (outcome != Outcome.READ) {
                return outcome;
            }
        }
        return Outcome.READ;
    }

    private Outcome load(String organizationId, String key) {
        try {
            refresher.refresh(organizationId, key);
            return Outcome.READ;
        } catch (GatewayCallException exception) {
            if (exception.getReason() == GatewayCallException.Reason.UNAVAILABLE
                    && !(exception.getCause() instanceof ServiceTokenUnavailableException)) {
                LOGGER.warn("Hold parameter {} GET for {} found Backoffice unavailable; skipping the "
                        + "remaining organizations until the next run", key, organizationId);
                return Outcome.UNAVAILABLE;
            }
            logFailure(organizationId, key, exception);
            return Outcome.FAILED;
        } catch (RuntimeException exception) {
            logFailure(organizationId, key, exception);
            return Outcome.FAILED;
        }
    }

    private static void logFailure(String organizationId, String key, RuntimeException exception) {
        LOGGER.warn("Hold parameter {} GET failed for {} ({}); keeping the values in force until the "
                + "next run", key, organizationId, exception.getClass().getSimpleName());
    }

    /** Result of reading one key of one organization. */
    private enum Outcome {
        /** The key was read, with or without a usable value. */
        READ(ParametersResult.READ),
        /** This organization failed; the following ones are still read. */
        FAILED(ParametersResult.FAILED),
        /** Backoffice or the Gateway is down for everyone; the run stops. */
        UNAVAILABLE(ParametersResult.UNAVAILABLE);

        /** What it counts as. */
        private final ParametersResult result;

        Outcome(ParametersResult counted) {
            this.result = counted;
        }
    }
}
