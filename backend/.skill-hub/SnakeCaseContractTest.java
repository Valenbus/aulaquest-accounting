package com.example.myservice.shared.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guards the HTTP wire convention: every multi-word component of an HTTP DTO
 * record declares its snake_case name explicitly. Events and Redis state are
 * deliberately NOT scanned: their contracts are not part of the HTTP convention.
 *
 * A global Jackson naming strategy is forbidden for the same reason: it would
 * also rename Kafka and Redis payloads.
 */
class SnakeCaseContractTest {

    // Replace with this service's HTTP DTO packages; keep events/Redis out.
    private static final String[] HTTP_DTO_PACKAGES = {
            "com.example.myservice.auth.dto",
            "com.example.myservice.users.dto"
    };

    @Test
    void every_multi_word_http_dto_component_declares_its_snake_case_wire_name() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AssignableTypeFilter(Record.class));

        List<String> violations = new ArrayList<>();
        int scanned = 0;
        for (String pkg : HTTP_DTO_PACKAGES) {
            for (BeanDefinition definition : scanner.findCandidateComponents(pkg)) {
                scanned++;
                Class<?> type = Class.forName(definition.getBeanClassName());
                for (RecordComponent component : type.getRecordComponents()) {
                    String expected = toSnakeCase(component.getName());
                    if (expected.equals(component.getName())) {
                        continue;
                    }
                    JsonProperty declared = component.getAccessor().getAnnotation(JsonProperty.class);
                    if (declared == null || !expected.equals(declared.value())) {
                        violations.add(type.getSimpleName() + "." + component.getName()
                                + " -> expected @JsonProperty(\"" + expected + "\")");
                    }
                }
            }
        }

        assertThat(scanned).as("scanned DTO records").isGreaterThan(20);
        assertThat(violations).isEmpty();
    }

    @Test
    void records_serialize_and_deserialize_with_snake_case_names() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        String json = mapper.writeValueAsString(
                new com.example.myservice.auth.dto.LoginResponse("c-1", "sent"));
        assertThat(json).contains("\"challenge_id\":\"c-1\"").doesNotContain("challengeId");

        var request = mapper.readValue(
                "{\"challenge_id\":\"c-1\",\"code\":\"123456\"}",
                com.example.myservice.auth.dto.VerifyTwoFactorRequest.class);
        assertThat(request.challengeId()).isEqualTo("c-1");
    }

    private static String toSnakeCase(String camel) {
        return camel.replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT);
    }
}
