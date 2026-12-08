package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.observability.FixtureConsolePrinter;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureInlineMeterService;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureJulLogger;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureLog4jLogger;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureManualMdc;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureMdcReader;
import ar.edu.utn.frc.tup.archfixtures.observability.FixtureWalletMetrics;
import ar.edu.utn.frc.tup.p4.configs.CriticalLogMetrics;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.FunctionTimer;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.LongTaskTimer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.TimeGauge;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.List;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS;
import static com.tngtech.archunit.library.GeneralCodingRules.NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING;

/**
 * Logs, trazas y metricas (docs/observability). La traza va en el MDC solo por
 * TraceContext y TracePropagation, los logs salen por SLF4J y cada metrica vive
 * en la clase Metrics de su dominio.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class ObservabilityArchTest {

    /**
     * Las clases que escriben el MDC. Las tres primeras llevan la traza y el
     * requestId de cada pedido o mensaje; los cuatro jobs ponen un requestId propio
     * por corrida, como documentan docs/observability/logs.md y tracing.md. Leer el
     * MDC (MDC.get) no cuenta.
     */
    private static final DescribedPredicate<JavaClass> MDC_WRITERS = ArchitectureRules.namedOrNestedIn(
            ArchitectureRules.BASE_PACKAGE + ".configs.TraceContext",
            ArchitectureRules.BASE_PACKAGE + ".configs.TraceCorrelationFilter",
            ArchitectureRules.BASE_PACKAGE + ".services.tracing.TracePropagation",
            ArchitectureRules.BASE_PACKAGE + ".services.impl.coinholds.CoinHoldExpirationScheduler",
            ArchitectureRules.BASE_PACKAGE + ".services.impl.challenges.StaleReservationReleaseJob",
            ArchitectureRules.BASE_PACKAGE + ".services.impl.coins.CoinsReconciliationJob",
            ArchitectureRules.BASE_PACKAGE + ".services.impl.lives.LivesReconciliationJob");

    private static final DescribedPredicate<JavaCall<?>> MDC_WRITE = ArchitectureRules.callTo(MDC.class,
            "put", "putCloseable", "remove", "clear", "setContextMap", "pushByKey", "popByKey");

    /** Una clase Metrics de dominio (MessagingMetrics), o una clase anidada de ella. */
    private static final DescribedPredicate<JavaClass> DOMAIN_METRICS = DescribedPredicate.describe(
            "a <Dominio>Metrics class", javaClass -> {
                String name = javaClass.getName();
                int nested = name.indexOf('$');
                return (nested < 0 ? name : name.substring(0, nested)).endsWith("Metrics");
            });

    private static final List<DescribedPredicate<JavaCall<?>>> METER_REGISTRATIONS = List.of(
            ArchitectureRules.callTo(Counter.class, "builder"),
            ArchitectureRules.callTo(Timer.class, "builder"),
            ArchitectureRules.callTo(Gauge.class, "builder"),
            ArchitectureRules.callTo(DistributionSummary.class, "builder"),
            ArchitectureRules.callTo(LongTaskTimer.class, "builder"),
            ArchitectureRules.callTo(FunctionCounter.class, "builder"),
            ArchitectureRules.callTo(FunctionTimer.class, "builder"),
            ArchitectureRules.callTo(TimeGauge.class, "builder"),
            ArchitectureRules.callTo(MeterRegistry.class, "counter", "timer", "gauge", "summary",
                    "gaugeCollectionSize", "gaugeMapSize"));

    private static final DescribedPredicate<JavaCall<?>> METER_REGISTRATION = DescribedPredicate.describe(
            "a meter registration (Counter.builder, registry.counter, etc.)",
            call -> METER_REGISTRATIONS.stream().anyMatch(predicate -> predicate.test(call)));

    @ArchTest
    static final ArchRule ONLY_THE_TRACE_HELPERS_WRITE_THE_MDC = noClasses()
            .that(not(MDC_WRITERS))
            .should().callMethodWhere(MDC_WRITE)
            .because("the trace reaches the MDC through the tracer: TraceContext for Kafka and the outbox, "
                    + "TracePropagation for an own span; never the MDC by hand (docs/observability/tracing.md)");

    @ArchTest
    static final ArchRule METERS_LIVE_IN_THEIR_DOMAIN_METRICS = noClasses()
            .that(not(DOMAIN_METRICS))
            .should().callMethodWhere(METER_REGISTRATION)
            .because("a new metric goes in the <Dominio>Metrics class of its domain, with its test, its row in "
                    + "the catalog and its panel (docs/observability/metrics.md)");

    @ArchTest
    static final ArchRule NO_STANDARD_STREAMS = NO_CLASSES_SHOULD_ACCESS_STANDARD_STREAMS
            .because("System.out and printStackTrace skip the log format and lose traceId, spanId and requestId");

    @ArchTest
    static final ArchRule NO_JAVA_UTIL_LOGGING = NO_CLASSES_SHOULD_USE_JAVA_UTIL_LOGGING
            .because("the code logs through SLF4J (docs/observability/logs.md)");

    /**
     * La unica clase que usa la API de Log4j: no loguea, engancha el filtro que
     * cuenta los ERROR con el prefijo CRITICAL: (docs/observability/logs.md).
     */
    private static final DescribedPredicate<JavaClass> LOG4J_FILTER = ArchitectureRules.namedOrNestedIn(
            ArchitectureRules.BASE_PACKAGE + ".configs.CriticalLogMetrics");

    @ArchTest
    static final ArchRule NO_LOG4J_API = noClasses()
            .that(not(LOG4J_FILTER))
            .should().dependOnClassesThat().resideInAPackage("org.apache.logging.log4j..")
            .because("Log4j2 is the backend only: the code logs through SLF4J (docs/observability/logs.md)");

    @Test
    @DisplayName("Escribir el MDC a mano no pasa; leerlo, si")
    void rejectsAManualMdcWrite() {
        ArchitectureAssertions.assertViolates(ONLY_THE_TRACE_HELPERS_WRITE_THE_MDC, FixtureManualMdc.class);
        ArchitectureAssertions.assertAccepts(ONLY_THE_TRACE_HELPERS_WRITE_THE_MDC, FixtureMdcReader.class);
    }

    @Test
    @DisplayName("Una metrica registrada fuera de su clase Metrics no pasa")
    void rejectsAMeterOutsideItsMetricsClass() {
        ArchitectureAssertions.assertViolates(METERS_LIVE_IN_THEIR_DOMAIN_METRICS, FixtureInlineMeterService.class);
        ArchitectureAssertions.assertAccepts(METERS_LIVE_IN_THEIR_DOMAIN_METRICS, FixtureWalletMetrics.class);
    }

    @Test
    @DisplayName("System.out, printStackTrace, la API de Log4j o java.util.logging no pasan")
    void rejectsLoggingAroundSlf4j() {
        ArchitectureAssertions.assertViolates(NO_STANDARD_STREAMS, FixtureConsolePrinter.class);
        ArchitectureAssertions.assertViolates(NO_LOG4J_API, FixtureLog4jLogger.class);
        ArchitectureAssertions.assertAccepts(NO_LOG4J_API, CriticalLogMetrics.class);
        ArchitectureAssertions.assertViolates(NO_JAVA_UTIL_LOGGING, FixtureJulLogger.class);
    }
}
