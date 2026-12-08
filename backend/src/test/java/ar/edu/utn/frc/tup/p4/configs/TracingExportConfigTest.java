package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingConnectionDetails;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.Transport;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Spans are exported only when OTEL_EXPORTER_OTLP_ENDPOINT names a collector. */
class TracingExportConfigTest {

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(TracingExportConfig.class);

    @Test
    void withoutTheVariableThereIsNowhereToExportTo() {
        runner.run(context -> assertTrue(context.getBeansOfType(OtlpTracingConnectionDetails.class).isEmpty()));
    }

    @Test
    void anEmptyVariableIsTheSameAsNone() {
        runner.withPropertyValues("OTEL_EXPORTER_OTLP_ENDPOINT=")
                .run(context -> assertTrue(context.getBeansOfType(OtlpTracingConnectionDetails.class).isEmpty()));
        runner.withPropertyValues("OTEL_EXPORTER_OTLP_ENDPOINT=   ")
                .run(context -> assertTrue(context.getBeansOfType(OtlpTracingConnectionDetails.class).isEmpty()));
    }

    @Test
    void withTheVariableTheSpansGoToThatCollector() {
        runner.withPropertyValues("OTEL_EXPORTER_OTLP_ENDPOINT=http://collector:4318/").run(context -> {
            assertFalse(context.getBeansOfType(OtlpTracingConnectionDetails.class).isEmpty());
            OtlpTracingConnectionDetails details = context.getBean(OtlpTracingConnectionDetails.class);
            assertEquals("http://collector:4318/v1/traces", details.getUrl(Transport.HTTP));
            assertEquals("http://collector:4318", details.getUrl(Transport.GRPC));
        });
    }
}
