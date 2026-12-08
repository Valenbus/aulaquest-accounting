package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The OpenAPI publishes the single error body of the shared contract (tpi-accounting#247,
 * rule 8): ErrorApi, with the enum of code equal to AccountingErrorCode, on every
 * operation. The challenge reservations controller is turned on because it is the one
 * operation with a body of its own.
 */
@SpringBootTest(properties = "app.challenges.reservations.enabled=true")
class ErrorResponseOpenApiTest {

    private static final String RESERVATIONS = "/api/accounting/courses/{courseId}/challenge-reservations";

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private ChallengeReservationService challengeReservationService;

    private JsonNode docs;

    @BeforeEach
    void readDocs() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        String body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        docs = new ObjectMapper().readTree(body);
    }

    @Test
    void theCodeOfErrorApiIsTheEnumOfEveryCodeAccountingEmits() {
        JsonNode schemas = docs.path("components").path("schemas");

        assertThat(schemas.path("ErrorApi").path("properties").path("code").path("$ref").asText())
                .isEqualTo("#/components/schemas/AccountingErrorCode");
        assertThat(enumOf(schemas.path("AccountingErrorCode")))
                .containsExactly(Arrays.stream(AccountingErrorCode.values()).map(Enum::name).toArray(String[]::new));
    }

    @Test
    void eachFieldErrorCarriesTheEnumOfFieldCodes() {
        JsonNode schemas = docs.path("components").path("schemas");

        assertThat(schemas.path("FieldErrorDetail").path("properties").path("code").path("$ref").asText())
                .isEqualTo("#/components/schemas/FieldErrorCode");
        assertThat(enumOf(schemas.path("FieldErrorCode")))
                .containsExactly(Arrays.stream(FieldErrorCode.values()).map(Enum::name).toArray(String[]::new));
    }

    @Test
    void errorApiKeepsTheWireNamesOfTheLegacyFields() {
        JsonNode properties = docs.path("components").path("schemas").path("ErrorApi").path("properties");

        assertThat(fieldNames(properties)).contains("type", "title", "status", "detail", "instance", "code",
                "params", "errors", "timestamp", "error", "message", "path", "request_id", "validation_errors");
    }

    @Test
    void everyOperationButTheReservationAnswersErrorApiAsProblemJson() {
        List<String> checked = new ArrayList<>();
        docs.path("paths").properties().stream()
                .filter(path -> !RESERVATIONS.equals(path.getKey()))
                .forEach(path -> path.getValue().properties().forEach(operation -> {
                    JsonNode media = operation.getValue().path("responses").path("default").path("content");
                    assertThat(media.path("application/problem+json").path("schema").path("$ref").asText())
                            .as("%s %s", operation.getKey(), path.getKey())
                            .isEqualTo("#/components/schemas/ErrorApi");
                    checked.add(path.getKey());
                }));

        assertThat(checked).contains("/api/accounting/public/ping");
    }

    @Test
    void theReservationKeepsTheRejectionOfItsContractWithMotor() {
        JsonNode media = docs.path("paths").path(RESERVATIONS).path("post")
                .path("responses").path("default").path("content");

        assertThat(fieldNames(media)).containsExactly("application/json");
        assertThat(media.path("application/json").path("schema").path("$ref").asText())
                .isEqualTo("#/components/schemas/ChallengeReservationRejection");
    }

    private static List<String> enumOf(JsonNode schema) {
        List<String> values = new ArrayList<>();
        schema.path("enum").forEach(value -> values.add(value.asText()));
        return values;
    }

    private static List<String> fieldNames(JsonNode node) {
        return node.properties().stream().map(Map.Entry::getKey).toList();
    }
}
