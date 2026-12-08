package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.SpecVersion;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;

import java.util.List;

/**
 * Publishes ErrorApi and the enum of code in the OpenAPI (#247, rule 8):
 * a default response on every operation that does not declare its own.
 * The advices are not scanned, so no operation lists its errors alone.
 */
public class ErrorResponseOpenApiCustomizer implements GlobalOpenApiCustomizer {

    /** Response code that stands for any status the operation does not list. */
    static final String DEFAULT_RESPONSE = "default";

    /** Media type of every ErrorApi (ProblemJsonContentTypeAdvice). */
    static final String PROBLEM_JSON = "application/problem+json";

    /** Name of the error schema in components. */
    private static final String ERROR_SCHEMA = ErrorApi.class.getSimpleName();

    /**
     * Stateless customizer. Declared only because AtLeastOneConstructor
     * requires it, as in TraceCorrelationFilter.
     */
    @SuppressWarnings({"PMD.UnnecessaryConstructor", "PMD.UncommentedEmptyConstructor"})
    public ErrorResponseOpenApiCustomizer() {
    }

    /** {@inheritDoc} */
    @Override
    public void customise(OpenAPI openApi) {
        Components components = openApi.getComponents() == null ? new Components() : openApi.getComponents();
        openApi.setComponents(components);
        boolean openApi31 = openApi.getSpecVersion() == SpecVersion.V31;
        ModelConverters.getInstance(openApi31).readAll(new AnnotatedType(ErrorApi.class))
                .forEach(components::addSchemas);
        if (openApi.getPaths() != null) {
            openApi.getPaths().values().stream()
                    .map(PathItem::readOperations)
                    .flatMap(List::stream)
                    .forEach(ErrorResponseOpenApiCustomizer::addDefaultError);
        }
    }

    @SuppressWarnings("PMD.LooseCoupling") // ApiResponses is the model type, it has no interface
    private static void addDefaultError(Operation operation) {
        ApiResponses responses = operation.getResponses() == null ? new ApiResponses() : operation.getResponses();
        operation.setResponses(responses);
        if (!responses.containsKey(DEFAULT_RESPONSE)) {
            responses.addApiResponse(DEFAULT_RESPONSE, errorResponse());
        }
    }

    private static ApiResponse errorResponse() {
        Schema<?> error = new Schema<>().$ref("#/components/schemas/" + ERROR_SCHEMA);
        return new ApiResponse()
                .description("Error of the shared contract (RFC 9457): the cause is in code")
                .content(new Content().addMediaType(PROBLEM_JSON, new MediaType().schema(error)));
    }
}
