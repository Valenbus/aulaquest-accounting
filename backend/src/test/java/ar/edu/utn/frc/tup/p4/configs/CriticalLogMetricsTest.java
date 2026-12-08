package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.logging.log4j.core.LoggerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * accounting.logs.critical con el Log4j2 real: cuenta los ERROR que empiezan
 * con CRITICAL:, por el dominio del paquete del logger, y nada mas. Los
 * contadores existen en 0 desde el arranque, uno por dominio.
 */
class CriticalLogMetricsTest {

    private static final String BASE = "ar.edu.utn.frc.tup.p4.";
    private static final Path SOURCES = Path.of("src/main/java/ar/edu/utn/frc/tup/p4");

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private CriticalLogMetrics metrics;

    @BeforeEach
    void attach() {
        metrics = new CriticalLogMetrics(registry);
    }

    @AfterEach
    void detach() {
        metrics.destroy();
    }

    @Test
    @DisplayName("Un ERROR con el prefijo CRITICAL: suma al dominio de su paquete")
    void countsACriticalErrorByDomain() {
        logger("services.impl.coinholds.CoinHoldReserves").error("CRITICAL: reservedBalance {} of account {} broke",
                10, "acc-1");
        logger("services.messaging.OutboxRelay").error("CRITICAL: no hay transporte configurado");

        assertThat(critical("coinholds")).isEqualTo(1);
        assertThat(critical("messaging")).isEqualTo(1);
        assertThat(critical("inventory")).isZero();
    }

    @Test
    @DisplayName("El CRITICAL de un reservado que no cubre un hold lo escribe la cuenta y suma a accounts")
    @SuppressWarnings("deprecation") // the starting reservedBalance, set once before the operation
    void anUncoveredReservationCountsInAccounts() {
        StudentAccountEntity account = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                new AccountKey("student", "course"), "enrollment", "creator");
        account.setTotalBalance(new BigDecimal("100.00"));
        account.setReservedBalance(new BigDecimal("10.00"));

        assertThatThrownBy(() -> account.releaseReservedBalance(new BigDecimal("40.00")))
                .isInstanceOf(IllegalStateException.class);

        assertThat(critical("accounts")).isEqualTo(1);
        assertThat(critical("coinholds")).isZero();
    }

    @Test
    @DisplayName("Un ERROR sin el prefijo, o un WARN con el prefijo, no suman")
    void onlyErrorsWithThePrefixCount() {
        logger("services.impl.lifeholds.ReservedLives").error("Life hold {} could not be released", "h-1");
        logger("services.impl.lifeholds.ReservedLives").warn("CRITICAL: only a warning");
        logger("services.impl.lifeholds.ReservedLives").error("Something CRITICAL: in the middle");

        assertThat(registry.find(CriticalLogMetrics.CRITICAL).counters())
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
    }

    @Test
    @DisplayName("Una linea de auditoria CRITICAL no suma aca: la cuenta accounting.audit.lines")
    void auditLinesAreNotCountedHere() {
        new AuditLogger().recordNow(AuditEvent.of("CRITICAL_LOG_PROBE", AuditActor.system(), AuditResult.CRITICAL)
                .reason("CRITICAL_PROBE").build());

        assertThat(registry.find(CriticalLogMetrics.CRITICAL).counters())
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
    }

    @Test
    @DisplayName("Cada dominio tiene su serie en 0 desde el arranque, con el tag domain y nada mas")
    void everyDomainStartsAtZero() {
        assertThat(registry.find(CriticalLogMetrics.CRITICAL).counters()).hasSize(14)
                .allSatisfy(counter -> assertThat(counter.getId().getTags()).hasSize(1));
        assertThat(registry.get(CriticalLogMetrics.CRITICAL).tag("domain", "other").counter().count()).isZero();
    }

    @Test
    @DisplayName("El dominio sale del paquete, despues de services e impl; lo desconocido es other")
    void domainComesFromThePackage() {
        assertThat(CriticalLogMetrics.domainOf(BASE + "services.impl.inventory.InventoryItemServiceImpl"))
                .isEqualTo("inventory");
        assertThat(CriticalLogMetrics.domainOf(BASE + "services.messaging.KafkaTopicCheck")).isEqualTo("messaging");
        assertThat(CriticalLogMetrics.domainOf(BASE + "configs.CoinHoldExpirationConfiguration")).isEqualTo("other");
        assertThat(CriticalLogMetrics.domainOf("org.hibernate.SQL")).isEqualTo("other");
        assertThat(CriticalLogMetrics.domainOf(null)).isEqualTo("other");
    }

    @Test
    @DisplayName("Cada paquete de dominio de services, services.impl y listeners tiene su serie, no cae en other")
    void everyDomainPackageIsInTheList() throws IOException {
        for (String parent : List.of("services", "services/impl", "listeners")) {
            try (Stream<Path> children = Files.list(SOURCES.resolve(parent))) {
                List<String> packages = children.filter(Files::isDirectory)
                        .map(path -> path.getFileName().toString())
                        .filter(name -> !"impl".equals(name))
                        .toList();
                assertThat(packages).as("packages under %s", parent).isNotEmpty();
                for (String domain : packages) {
                    assertThat(CriticalLogMetrics.domainOf(BASE + parent.replace('/', '.') + "." + domain + ".Any"))
                            .as("%s/%s: add it to CriticalLogMetrics.DOMAINS", parent, domain).isEqualTo(domain);
                }
            }
        }
    }

    @Test
    @DisplayName("Si Log4j2 se reconfigura, el filtro vuelve a engancharse y sigue contando, sin recursion")
    void survivesAReconfiguration() {
        // Un contexto propio: reconfigurar el de la aplicacion cambiaria los logs de los tests que siguen.
        LoggerContext isolated = new LoggerContext("critical-log-metrics-test");
        isolated.start();
        MeterRegistry own = new SimpleMeterRegistry();
        CriticalLogMetrics onIsolated = new CriticalLogMetrics(own, isolated);
        try {
            isolated.reconfigure();
            isolated.updateLoggers();

            isolated.getLogger(BASE + "services.impl.inventory.InventoryItemServiceImpl")
                    .error("CRITICAL: after reconfigure");

            assertThat(own.get(CriticalLogMetrics.CRITICAL).tag("domain", "inventory").counter().count())
                    .isEqualTo(1);
        } finally {
            onIsolated.destroy();
            isolated.stop();
        }
    }

    @Test
    @DisplayName("Despues de destroy el filtro ya no cuenta")
    void destroyDetachesTheFilter() {
        metrics.destroy();
        logger("services.impl.coinholds.CoinHoldReserves").error("CRITICAL: after destroy");
        metrics = new CriticalLogMetrics(new SimpleMeterRegistry());

        assertThat(critical("coinholds")).isZero();
    }

    private static Logger logger(String classInBase) {
        return LoggerFactory.getLogger(BASE + classInBase);
    }

    private double critical(String domain) {
        return registry.get(CriticalLogMetrics.CRITICAL).tag("domain", domain).counter().count();
    }
}
