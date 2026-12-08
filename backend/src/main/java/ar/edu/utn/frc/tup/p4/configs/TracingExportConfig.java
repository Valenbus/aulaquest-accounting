package ar.edu.utn.frc.tup.p4.configs;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingConnectionDetails;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.Transport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Span export. The platform has no collector, so nothing is exported unless
 * OTEL_EXPORTER_OTLP_ENDPOINT is set: traceId and spanId still reach the logs.
 */
@Configuration
public class TracingExportConfig {

    /** Path of the traces endpoint of an OTLP collector over HTTP. */
    private static final String HTTP_TRACES_PATH = "/v1/traces";

    /**
     * Collector to export spans to, taken from the standard variable.
     * @param endpoint base URL of the collector, e.g. http://collector:4318
     * @return where Spring Boot's OTLP exporter sends the spans
     */
    @Bean
    @ConditionalOnExpression("!'${OTEL_EXPORTER_OTLP_ENDPOINT:}'.isBlank()")
    public OtlpTracingConnectionDetails otlpTracingConnectionDetails(
            @Value("${OTEL_EXPORTER_OTLP_ENDPOINT}") String endpoint) {
        String base = endpoint.trim().replaceAll("/+$", "");
        return transport -> transport == Transport.HTTP ? base + HTTP_TRACES_PATH : base;
    }
}
