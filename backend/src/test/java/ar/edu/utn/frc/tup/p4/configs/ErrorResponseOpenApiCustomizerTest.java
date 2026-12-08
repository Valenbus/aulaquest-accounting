package ar.edu.utn.frc.tup.p4.configs;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ErrorResponseOpenApiCustomizer on a hand-built OpenAPI: it adds the default error
 * where an operation has none and leaves alone the one an operation declares.
 */
class ErrorResponseOpenApiCustomizerTest {

    private final ErrorResponseOpenApiCustomizer customizer = new ErrorResponseOpenApiCustomizer();

    @Test
    void anOperationWithoutDefaultGetsErrorApiAsProblemJson() {
        Operation operation = new Operation().responses(new ApiResponses().addApiResponse("200", new ApiResponse()));
        OpenAPI openApi = withOperation(operation);

        customizer.customise(openApi);

        ApiResponse error = operation.getResponses().get(ErrorResponseOpenApiCustomizer.DEFAULT_RESPONSE);
        assertThat(error.getContent().get(ErrorResponseOpenApiCustomizer.PROBLEM_JSON).getSchema().get$ref())
                .isEqualTo("#/components/schemas/ErrorApi");
        assertThat(operation.getResponses()).containsKey("200");
    }

    @Test
    void aDefaultDeclaredByTheOperationIsKept() {
        ApiResponse own = new ApiResponse().description("own body");
        Operation operation = new Operation().responses(
                new ApiResponses().addApiResponse(ErrorResponseOpenApiCustomizer.DEFAULT_RESPONSE, own));

        customizer.customise(withOperation(operation));

        assertThat(operation.getResponses().get(ErrorResponseOpenApiCustomizer.DEFAULT_RESPONSE)).isSameAs(own);
    }

    @Test
    void anOperationWithNoResponsesAtAllGetsTheDefault() {
        Operation operation = new Operation();

        customizer.customise(withOperation(operation));

        assertThat(operation.getResponses()).containsOnlyKeys(ErrorResponseOpenApiCustomizer.DEFAULT_RESPONSE);
    }

    @Test
    void theErrorSchemasAreRegisteredEvenWithoutPaths() {
        OpenAPI openApi = new OpenAPI();

        customizer.customise(openApi);

        assertThat(openApi.getComponents().getSchemas())
                .containsKeys("ErrorApi", "FieldErrorDetail", "AccountingErrorCode", "FieldErrorCode");
    }

    private static OpenAPI withOperation(Operation operation) {
        return new OpenAPI().paths(new Paths().addPathItem("/x", new PathItem().get(operation)));
    }
}
