package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeEconomicOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldSyncService;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEquipmentService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesAvailabilityService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesHistoryService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Escribe docs/api_doc/swagger.json, el contrato OpenAPI que se commitea,
 * con las claves ordenadas. Prende los flags de EndpointPermissionMatrixTest
 * y, antes de escribir, exige que cada controller este en el contexto y que
 * cada ruta suya este publicada: si falta alguna, falla y no pisa el archivo.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "app.accounts.queries-enabled=true", "app.challenges.reservations.enabled=true",
    "app.holds.queries.enabled=true", "app.coins.history.enabled=true",
    "app.coins.reconciliation.enabled=true", "app.inventory.equipment.enabled=true",
    "app.inventory.queries.enabled=true", "app.lifeholds.enabled=true",
    "app.lives.availability.enabled=true", "app.lives.history.enabled=true",
    "app.lives.reconciliation.enabled=true", "app.audit.query.enabled=true",
    "app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.holds.http.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE,SELECTED,ALL_ACTIVE",
    "app.name=accounting-service", "app.desc=Accounting (Tema 08)"})
// Los casos de uso de los controllers, los mismos que mockea
// EndpointPermissionMatrixTest: el OpenAPI sale de las firmas, no de la logica.
@MockitoBean(types = {
    CoinGrantLimits.class,
    AccountQueryService.class, CourseEconomyService.class, ChallengeReservationService.class,
    ChallengeLifeOutcomeService.class, ChallengeEconomicOutcomeService.class,
    CoinHoldQueryService.class, CoinHoldSyncService.class, CoinsHistoryService.class, BalanceReconciliationService.class,
    InventoryEquipmentService.class, InventoryQueryService.class, LifeHoldQueryService.class,
    LivesAvailabilityService.class, LivesHistoryService.class, AuditTrailService.class,
    LivesReconciliationService.class,
    // No esta en la matriz: LifeHoldsConfiguration crea su bean al arrancar y
    // pide InventoryItemService y LivesLedgerWriteService, apagados en tests.
    LifeHoldTransactionService.class})
public class SpringDocConfigTest {

    private static final String CONTROLLERS_PACKAGE = "ar.edu.utn.frc.tup.p4.controllers";

    // El orden lo pone este mapper y no springdoc: el mapper de springdoc es
    // estatico y, si otro contexto ya lo uso, su orden por claves no se aplica.
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

    @LocalServerPort
    private int port;

    @Autowired
    private ApplicationContext context;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void getDocumentation() throws IOException, InterruptedException {
        HttpClient client = HttpClient.newHttpClient();
        URI uri = URI.create("http://localhost:" + this.port + "/v3/api-docs");
        HttpRequest request = HttpRequest.newBuilder(uri).GET().build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300);
        assertNotNull(response.body());

        Set<String> missingControllers = controllersOutsideTheContext();
        assertTrue(missingControllers.isEmpty(),
                "Controllers sin cargar (falta prender su flag en este test): " + missingControllers);

        JsonNode docs = MAPPER.readTree(response.body());
        Set<String> missingRoutes = new TreeSet<>(handledRoutes());
        missingRoutes.removeAll(publishedRoutes(docs));
        assertTrue(missingRoutes.isEmpty(), "Rutas que no figuran en el OpenAPI: " + missingRoutes);

        Path specs = Paths.get("docs/api_doc");
        Files.createDirectories(specs);
        Files.writeString(specs.resolve("swagger.json"), MAPPER.writeValueAsString(sortedKeys(docs)));
    }

    private Set<String> controllersOutsideTheContext() {
        // Solo mira la anotacion: el escaneo comun evalua @ConditionalOnProperty
        // con un Environment vacio y descartaria justo los controllers apagados.
        ClassPathScanningCandidateComponentProvider scanner =
                new ClassPathScanningCandidateComponentProvider(false) {
                    @Override
                    protected boolean isCandidateComponent(MetadataReader reader) throws IOException {
                        return new AnnotationTypeFilter(RestController.class)
                                .match(reader, getMetadataReaderFactory());
                    }
                };
        Set<String> missing = new TreeSet<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(CONTROLLERS_PACKAGE)) {
            String className = candidate.getBeanClassName();
            if (!hasBeanOf(className)) {
                missing.add(className);
            }
        }
        return missing;
    }

    private boolean hasBeanOf(String className) {
        try {
            return context.getBeanNamesForType(Class.forName(className)).length > 0;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    private Set<String> handledRoutes() {
        Set<String> routes = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry
                : handlerMapping.getHandlerMethods().entrySet()) {
            if (!entry.getValue().getBeanType().getPackageName().startsWith(CONTROLLERS_PACKAGE)) {
                continue;
            }
            RequestMappingInfo mapping = entry.getKey();
            for (RequestMethod method : mapping.getMethodsCondition().getMethods()) {
                for (String pattern : mapping.getPatternValues()) {
                    routes.add(method.name() + " " + pattern);
                }
            }
        }
        return routes;
    }

    private Set<String> publishedRoutes(JsonNode docs) {
        Set<String> routes = new TreeSet<>();
        for (Map.Entry<String, JsonNode> path : docs.path("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                routes.add(operation.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey());
            }
        }
        return routes;
    }

    private static JsonNode sortedKeys(JsonNode node) {
        if (node.isObject()) {
            Map<String, JsonNode> fields = new TreeMap<>();
            for (Map.Entry<String, JsonNode> field : node.properties()) {
                fields.put(field.getKey(), sortedKeys(field.getValue()));
            }
            ObjectNode sorted = MAPPER.createObjectNode();
            sorted.setAll(fields);
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode sorted = MAPPER.createArrayNode();
            node.forEach(item -> sorted.add(sortedKeys(item)));
            return sorted;
        }
        return node;
    }
}
