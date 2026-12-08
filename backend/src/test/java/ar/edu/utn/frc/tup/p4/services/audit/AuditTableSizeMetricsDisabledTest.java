package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.repositories.audit.AuditTableSizeReader;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Con app.audit.size-metrics.enabled=false (el valor de los tests sobre H2,
 * que no tiene el information_schema de MySQL) no existen ni el job ni el
 * reader, y no se registra ningun gauge de tamano.
 */
@SpringBootTest(properties = "app.audit.size-metrics.enabled=false")
class AuditTableSizeMetricsDisabledTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MeterRegistry registry;

    @Test
    @DisplayName("Con el flag apagado no hay job, ni reader, ni gauges de tamano")
    void nothingIsMeasuredWhenDisabled() {
        assertThat(context.getBeansOfType(AuditTableSizeMetricsJob.class)).isEmpty();
        assertThat(context.getBeansOfType(AuditTableSizeReader.class)).isEmpty();
        assertThat(registry.find(AuditMetrics.TABLE_ROWS).gauges()).isEmpty();
        assertThat(registry.find(AuditMetrics.TABLE_BYTES).gauges()).isEmpty();
    }
}
