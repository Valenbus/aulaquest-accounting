package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Los dos contadores de CRITICAL en el contexto real, con log4j2-spring.xml
 * cargado: un log.error("CRITICAL: ...") suma a accounting.logs.critical, y
 * una linea de auditoria CRITICAL suma a accounting.audit.lines y no al otro.
 */
@SpringBootTest
class CriticalMetricsContextTest {

    @Autowired
    private MeterRegistry registry;

    @Autowired
    private AuditLogger auditLogger;

    @Test
    @DisplayName("Un log CRITICAL de un dominio suma a accounting.logs.critical en el contexto real")
    void aCriticalLogIsCountedByDomain() {
        double before = critical("lifeholds");

        LoggerFactory.getLogger("ar.edu.utn.frc.tup.p4.services.impl.lifeholds.ReservedLives")
                .error("CRITICAL: probe from {}", "CriticalMetricsContextTest");

        assertThat(critical("lifeholds")).isEqualTo(before + 1);
    }

    @Test
    @DisplayName("Una linea de auditoria CRITICAL suma a accounting.audit.lines y no a los logs CRITICAL")
    void aCriticalAuditLineIsCountedOnlyAsAuditLine() {
        double logsBefore = registry.find(CriticalLogMetrics.CRITICAL).counters().stream()
                .mapToDouble(counter -> counter.count()).sum();

        auditLogger.recordNow(AuditEvent.of("CRITICAL_METRICS_PROBE", AuditActor.system(), AuditResult.CRITICAL)
                .build());

        assertThat(registry.get(AuditMetrics.LINES).tag("action", "critical_metrics_probe")
                .tag("result", "critical").counter().count()).isEqualTo(1);
        assertThat(registry.find(CriticalLogMetrics.CRITICAL).counters().stream()
                .mapToDouble(counter -> counter.count()).sum()).isEqualTo(logsBefore);
    }

    private double critical(String domain) {
        return registry.get(CriticalLogMetrics.CRITICAL).tag("domain", domain).counter().count();
    }
}
