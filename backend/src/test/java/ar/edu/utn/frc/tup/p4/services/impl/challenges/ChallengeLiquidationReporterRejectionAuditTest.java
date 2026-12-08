package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The audit line of a LIQUIDATION_REJECTED names the invalid fields of an
 * INVALID_PAYLOAD, never their values.
 */
class ChallengeLiquidationReporterRejectionAuditTest {

    private static final LiquidationClosure CLOSURE = new LiquidationClosure(
            "123e4567-e89b-12d3-a456-426614174000", "tema-03-challenges-service", "stu-1", "crs-1", "att-1");

    private final ChallengeLiquidationReporter reporter = new ChallengeLiquidationReporter(
            mock(OutboxEventPort.class), new MappersConfig().objectMapper(), new AuditLogger(),
            new ChallengeLiquidationMetrics(new SimpleMeterRegistry()));

    private List<String> reject(String reason, List<String> invalidFields) {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            reporter.rejected(CLOSURE, reason, invalidFields);
            return audit.lines("LIQUIDATION_REJECTED");
        }
    }

    @Test
    @DisplayName("El rechazo INVALID_PAYLOAD lleva los nombres de los campos inválidos, separados por coma")
    void theInvalidFieldsAreInTheLine() {
        List<String> lines = reject("INVALID_PAYLOAD", List.of("result.status", "resources.activeItem"));

        assertThat(lines).singleElement().satisfies(line -> {
            Map<String, String> fields = AuditLogCapture.fields(line);
            assertThat(fields).containsEntry("result", "REJECTED")
                    .containsEntry("reason", "INVALID_PAYLOAD")
                    .containsEntry("invalidFields", "result.status,resources.activeItem")
                    .containsEntry("eventId", CLOSURE.eventId());
        });
    }

    @Test
    @DisplayName("Un rechazo sin campos inválidos no lleva el detalle")
    void aRejectionWithoutInvalidFieldsHasNoDetail() {
        List<String> lines = reject("ACCOUNT_INACTIVE", List.of());

        assertThat(lines).singleElement().satisfies(line ->
                assertThat(AuditLogCapture.fields(line)).containsEntry("reason", "ACCOUNT_INACTIVE")
                        .doesNotContainKey("invalidFields"));
    }
}
