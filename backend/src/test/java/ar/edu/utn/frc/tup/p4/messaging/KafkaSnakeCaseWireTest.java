package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.KafkaMessagingConfig;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * contratos-kafka v8: nada de lo que Accounting publica lleva una clave en
 * camelCase. El nombre de cable lo pone el mapper comun, asi que alcanza con
 * preguntarle como nombra cada record de dtos/: uno nuevo queda cubierto sin
 * sumarlo a ninguna lista.
 */
class KafkaSnakeCaseWireTest {

    private static final Pattern SNAKE_CASE = Pattern.compile("^[a-z0-9]+(_[a-z0-9]+)*$");

    private final ObjectMapper shared = new MappersConfig().objectMapper();

    @Test
    @DisplayName("El sobre publicado lleva sus siete campos en snake_case y en el orden del contrato")
    void publishedEnvelopeIsSnakeCaseInContractOrder() throws Exception {
        EventEnvelope envelope = EventEnvelope.builder()
                .eventId("d81a")
                .eventType("HOLD_CREATED")
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .timestamp(OffsetDateTime.of(2026, 9, 19, 20, 22, 0, 0, ZoneOffset.UTC))
                .producer("tema-08-accounting-service")
                .payload("{\"hold_id\":\"h-9f21\"}")
                .organizationId("11111111-1111-4111-8111-111111111111")
                .build();

        String json = KafkaMessagingConfig.envelopeObjectMapper(shared).writeValueAsString(envelope);

        assertEquals("{\"event_id\":\"d81a\",\"event_type\":\"HOLD_CREATED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-19T20:22:00Z\",\"producer\":\"tema-08-accounting-service\","
                + "\"payload\":{\"hold_id\":\"h-9f21\"},"
                + "\"organization_id\":\"11111111-1111-4111-8111-111111111111\"}", json);
    }

    @Test
    @DisplayName("Ningun record de dtos/ tiene un nombre de cable en camelCase para el mapper de Kafka")
    void noRecordHasACamelCaseWireName() throws Exception {
        List<String> wrong = new ArrayList<>();
        int records = 0;
        for (Class<?> type : dtoRecords()) {
            records++;
            JavaType javaType = shared.constructType(type);
            for (BeanPropertyDefinition property
                    : shared.getSerializationConfig().introspect(javaType).findProperties()) {
                if (!SNAKE_CASE.matcher(property.getName()).matches()) {
                    wrong.add(type.getSimpleName() + "." + property.getName());
                }
            }
        }
        assertTrue(records > 50, "the scan found only " + records + " records: it is looking in the wrong place");
        assertEquals(List.of(), wrong, "wire names that are not snake_case");
    }

    @Test
    @DisplayName("El patron del control rechaza camelCase y acepta snake_case")
    void theScanWouldCatchACamelCaseName() {
        assertFalse(SNAKE_CASE.matcher("studentId").matches());
        assertFalse(SNAKE_CASE.matcher("student__id").matches());
        assertTrue(SNAKE_CASE.matcher("student_id").matches());
        assertTrue(SNAKE_CASE.matcher("amount").matches());
    }

    private static List<Class<?>> dtoRecords() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(
                    org.springframework.beans.factory.annotation.AnnotatedBeanDefinition definition) {
                return definition.getMetadata().isIndependent();
            }
        };
        scanner.addIncludeFilter((reader, factory) -> true);
        List<Class<?>> records = new ArrayList<>();
        for (BeanDefinition definition : scanner.findCandidateComponents("ar.edu.utn.frc.tup.p4.dtos")) {
            Class<?> type = Class.forName(definition.getBeanClassName());
            if (type.isRecord()) {
                records.add(type);
            }
        }
        return records;
    }
}
