package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.authz.ServiceEndpointArchitecture;
import ar.edu.utn.frc.tup.p4.configs.AuthzConfig;
import ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter;
import ar.edu.utn.frc.tup.p4.configs.SecurityConfig;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.controllers.accounts.AccountController;
import ar.edu.utn.frc.tup.p4.controllers.accounts.CourseEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.accounts.StudentEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.accounts.PlatformEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.challenges.ChallengeEconomicOutcomeController;
import ar.edu.utn.frc.tup.p4.controllers.challenges.ChallengeLifeOutcomeController;
import ar.edu.utn.frc.tup.p4.controllers.challenges.ChallengeReservationController;
import ar.edu.utn.frc.tup.p4.controllers.coins.ChestRewardController;
import ar.edu.utn.frc.tup.p4.controllers.coins.CoinGrantController;
import ar.edu.utn.frc.tup.p4.controllers.coins.CoinGrantOrganizationController;
import ar.edu.utn.frc.tup.p4.controllers.coins.CourseBalanceController;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeEconomicOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.coins.ChestRewardService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldAccountController;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldCommandController;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldCommandExceptionHandler;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldQueryController;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldSyncService;
import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryEquipmentController;
import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryQueryController;
import ar.edu.utn.frc.tup.p4.controllers.inventory.ItemMovementsController;
import ar.edu.utn.frc.tup.p4.controllers.lifeholds.LifeHoldQueryController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesAvailabilityController;
import ar.edu.utn.frc.tup.p4.controllers.audit.AuditTrailController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesHistoryController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesReconciliationController;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseEconomyService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentEconomyService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEquipmentService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemMovementsService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesAvailabilityService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesHistoryService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * La matriz endpoint x rol de la capa 1 (rol en {@code @PreAuthorize}), probada
 * contra la cadena de seguridad real: quien no figura en la fila recibe 403, y
 * un pedido sin identidad, 401. Los casos de uso son dobles: la capa 2 (la
 * regla de negocio, por ejemplo que un alumno solo lea su propia cuenta) se
 * prueba en los tests de cada dominio.
 *
 * <p>Un endpoint nuevo tiene que sumar su fila: el test falla si un handler no
 * esta en la matriz, o si un controller no esta en este contexto.</p>
 */
@SpringBootTest(classes = EndpointPermissionMatrixTest.AllControllers.class, properties = {
    "app.accounts.queries-enabled=true", "app.challenges.reservations.enabled=true",
    "app.holds.queries.enabled=true", "app.holds.http.enabled=true", "app.coins.history.enabled=true",
    "app.coins.reconciliation.enabled=true", "app.inventory.equipment.enabled=true",
    "app.inventory.queries.enabled=true", "app.lifeholds.enabled=true",
    "app.lives.availability.enabled=true", "app.lives.history.enabled=true",
    "app.lives.reconciliation.enabled=true", "app.audit.query.enabled=true",
    "app.coins.writer.enabled=true", "app.coins.grant.enabled=true"})
@AutoConfigureMockMvc
class EndpointPermissionMatrixTest {

    private static final String API = "/api/accounting";
    private static final String COURSE = "course-1";
    private static final String USER = "00000000-0000-4000-8000-0000000000a1";
    private static final String OTHER_STUDENT = "00000000-0000-4000-8000-0000000000b2";
    private static final String HOLD = "00000000-0000-4000-8000-0000000000c3";
    private static final String ACCOUNTS = API + "/courses/{courseId}/accounts";
    private static final String EQUIPPED_BODY = "{\"items\": []}";
    private static final String CHEST_BODY = """
            {"student_id": "00000000-0000-4000-8000-0000000000a1",
             "attempt_id": "00000000-0000-4000-8000-0000000000d4", "amount": 2}
            """;
    private static final String COIN_GRANT_BODY = """
            {"grant_id": "00000000-0000-4000-8000-0000000000d4", "amount": 2, "concept": "CLASS_WORK",
             "target": "ALL_ACTIVE"}
            """;
    private static final String RESERVATION_BODY = """
            {"student_id": "00000000-0000-4000-8000-0000000000a1", "challenge_id": "chl-1",
             "challenge_type": "NORMAL", "content_type": "PRACTICAL", "life_at_stake": true}
            """;
    private static final String HOLD_CREATE_BODY = """
            {"request_id": "00000000-0000-4000-8000-0000000000d4",
             "student_id": "00000000-0000-4000-8000-0000000000a1",
             "order_id": "00000000-0000-4000-8000-0000000000c3",
             "order_type": "DIRECT_PURCHASE",
             "amount": 100}
            """;
    private static final String HOLD_CONFIRM_BODY = """
            {"request_id": "00000000-0000-4000-8000-0000000000d4"}
            """;

    /**
     * Quien llama: los cuatro roles de persona y un servicio. GESTOR puede
     * consultar una cuenta puntual tras validar su asignacion en Cursos.
     */
    enum Caller { STUDENT, PROFESSOR, ADMIN, GESTOR, MS }

    /** Los scopes que ofrece Accounting: un servicio trae MS y, ademas, el de la fila. */
    private static final List<String> OFFERED_SCOPES =
            List.of(ServiceScopes.ACCOUNT_READ, ServiceScopes.RESERVATION_WRITE, ServiceScopes.REWARD_WRITE,
                    ServiceScopes.HOLD_WRITE);

    /**
     * La matriz. Cada fila: metodo, ruta tal como la declara el controller, y
     * quienes pueden llamarla.
     */
    private static final List<Row> MATRIX = List.of(
            row(HttpMethod.GET, ACCOUNTS + "/me", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}", Caller.ADMIN, Caller.PROFESSOR, Caller.GESTOR),
            scoped(HttpMethod.GET, ACCOUNTS, ServiceScopes.ACCOUNT_READ),
            scoped(HttpMethod.GET, ACCOUNTS + "/{studentId}/public-detail",
                    ServiceScopes.ACCOUNT_READ),
            row(HttpMethod.GET, ACCOUNTS + "/me/coins-movements", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/coins-movements", Caller.ADMIN),
            row(HttpMethod.GET, ACCOUNTS + "/me/lives-movements", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/me/movements", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/me/economy-summary", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/lives-movements", Caller.ADMIN),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/audit-trail", Caller.ADMIN),
            scopedOrAdmin(HttpMethod.GET, ACCOUNTS + "/{studentId}/lives-availability",
                    ServiceScopes.ACCOUNT_READ),
            scopedOrAdmin(HttpMethod.GET, ACCOUNTS + "/{studentId}/challenges/{attemptId}/life-outcome",
                    ServiceScopes.ACCOUNT_READ),
            scopedOrAdmin(HttpMethod.GET, ACCOUNTS + "/{studentId}/challenges/{attemptId}/economic-outcome",
                    ServiceScopes.ACCOUNT_READ),
            row(HttpMethod.GET, ACCOUNTS + "/me/items", Caller.STUDENT),
            row(HttpMethod.PUT, ACCOUNTS + "/me/items/equipped", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/items", Caller.ADMIN),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/items-history", Caller.ADMIN),
            row(HttpMethod.GET, ACCOUNTS + "/me/items-movements", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/items-movements", Caller.ADMIN),
            scopedOrAdminOrStudent(HttpMethod.GET, ACCOUNTS + "/{studentId}/equip-summary",
                    ServiceScopes.ACCOUNT_READ),
            row(HttpMethod.GET, ACCOUNTS + "/me/coin-holds", Caller.STUDENT),
            row(HttpMethod.GET, ACCOUNTS + "/{studentId}/coin-holds", Caller.ADMIN),
            scoped(HttpMethod.GET, API + "/holds/{holdId}", ServiceScopes.ACCOUNT_READ),
            scoped(HttpMethod.GET, API + "/holds", ServiceScopes.ACCOUNT_READ),
            scoped(HttpMethod.GET, API + "/life-holds/{lifeHoldId}", ServiceScopes.ACCOUNT_READ),
            row(HttpMethod.GET, API + "/courses/{courseId}/coins-reconciliation", Caller.ADMIN),
            row(HttpMethod.GET, API + "/courses/{courseId}/lives-reconciliation", Caller.ADMIN),
            row(HttpMethod.GET, API + "/courses/{courseId}/economy/summary",
                    Caller.ADMIN, Caller.PROFESSOR, Caller.GESTOR),
            row(HttpMethod.GET, API + "/courses/{courseId}/economy/timeline",
                    Caller.ADMIN, Caller.PROFESSOR, Caller.GESTOR),
            row(HttpMethod.GET, API + "/courses/{courseId}/economy/students/{studentId}/summary",
                    Caller.ADMIN, Caller.PROFESSOR, Caller.GESTOR),
            row(HttpMethod.GET, API + "/courses/{courseId}/economy/movements",
                    Caller.ADMIN, Caller.PROFESSOR, Caller.GESTOR),
            row(HttpMethod.GET, API + "/economy/summary", Caller.ADMIN),
            scoped(HttpMethod.POST, API + "/courses/{courseId}/challenge-reservations",
                    ServiceScopes.RESERVATION_WRITE),
            scoped(HttpMethod.POST, API + "/courses/{courseId}/chest-rewards", ServiceScopes.REWARD_WRITE),
            row(HttpMethod.POST, API + "/courses/{courseId}/coin-grants", Caller.ADMIN, Caller.PROFESSOR),
            row(HttpMethod.GET, API + "/courses/{courseId}/coin-grants/policy", Caller.ADMIN, Caller.PROFESSOR),
            row(HttpMethod.GET, API + "/coin-grants/entries", Caller.ADMIN),
            row(HttpMethod.GET, API + "/coin-grants/policy", Caller.ADMIN),
            row(HttpMethod.GET, API + "/courses/{courseId}/accounts/balances", Caller.ADMIN, Caller.PROFESSOR),
            row(HttpMethod.POST, API + "/courses/{courseId}/coin-grants/entries/{ledgerEntryId}/void", Caller.ADMIN,
                    Caller.PROFESSOR),
            scoped(HttpMethod.POST, API + "/courses/{courseId}/coin-holds", ServiceScopes.HOLD_WRITE),
            scoped(HttpMethod.POST, API + "/holds/{holdId}/confirm", ServiceScopes.HOLD_WRITE));

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ApplicationContext context;
    // Actuator registra otro mapping del mismo tipo: el de los controllers es este.
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @MockitoBean
    private AccountQueryService accountQueries;
    @MockitoBean
    private CourseEconomyService economy;
    @MockitoBean
    private StudentEconomyService wallet;
    @MockitoBean
    private ChallengeReservationService reservations;
    @MockitoBean
    private ChallengeLifeOutcomeService challengeLifeOutcomes;
    @MockitoBean
    private ChallengeEconomicOutcomeService challengeEconomicOutcomes;
    @MockitoBean
    private ChestRewardService chestRewards;
    @MockitoBean
    private CoinGrantService coinGrants;
    @MockitoBean
    private CoinGrantOrganizationService coinGrantOrganization;
    @MockitoBean
    private CourseBalanceService courseBalances;
    @MockitoBean
    private CoinHoldQueryService coinHolds;
    @MockitoBean
    private CoinHoldSyncService coinHoldSyncService;
    @MockitoBean
    private CoinsHistoryService coinsHistory;
    @MockitoBean
    private BalanceReconciliationService coinsReconciliation;
    @MockitoBean
    private InventoryEquipmentService equipment;
    @MockitoBean
    private InventoryQueryService inventory;
    @MockitoBean
    private ItemMovementsService itemMovements;
    @MockitoBean
    private LifeHoldQueryService lifeHolds;
    @MockitoBean
    private LivesAvailabilityService livesAvailability;
    @MockitoBean
    private LivesHistoryService livesHistory;
    @MockitoBean
    private AuditTrailService auditTrail;
    @MockitoBean
    private LivesReconciliationService livesReconciliation;

    static Stream<Row> rows() {
        return MATRIX.stream();
    }

    static Stream<Row> scopedRows() {
        return MATRIX.stream().filter(row -> row.scope() != null);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void aRequestWithoutIdentityIs401(Row row) throws Exception {
        mvc.perform(row.request())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void onlyTheCallersOfTheRowGetPastTheRoleCheck(Row row) throws Exception {
        for (Caller caller : Caller.values()) {
            int answered = mvc.perform(as(caller, row, row.request())).andReturn().getResponse().getStatus();
            if (row.allowed().contains(caller)) {
                // El caso de uso es un doble: alcanza con que la capa 1 lo deje pasar.
                assertNotEquals(401, answered, caller + " should be authenticated on " + row);
                assertNotEquals(403, answered, caller + " should be allowed on " + row);
            } else {
                assertEquals(403, answered, caller + " should be denied on " + row);
            }
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void aDenialAnswersTheSharedErrorBody(Row row) throws Exception {
        Caller denied = EnumSet.complementOf(row.allowedSet()).iterator().next();

        mvc.perform(as(denied, row, row.request()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Access denied"));
    }

    @Test
    void theCoinsReconciliationEndpointAsksForTheAuditedReport() throws Exception {
        mvc.perform(as(Caller.ADMIN, MockMvcRequestBuilders.get(
                API + "/courses/" + COURSE + "/coins-reconciliation").param("batchSize", "50")))
                .andExpect(status().isOk());

        verify(coinsReconciliation).requestCohortReport(COURSE, 50);
        verify(coinsReconciliation, never()).reconcileCohort(any(), anyInt());
    }

    @Test
    void aDeniedCoinsReconciliationRequestNeverReachesTheService() throws Exception {
        mvc.perform(as(Caller.STUDENT, MockMvcRequestBuilders.get(
                API + "/courses/" + COURSE + "/coins-reconciliation")))
                .andExpect(status().isForbidden());

        verifyNoInteractions(coinsReconciliation);
    }

    @Test
    void theLivesReconciliationEndpointAsksForTheAuditedReport() throws Exception {
        mvc.perform(as(Caller.ADMIN, MockMvcRequestBuilders.get(
                API + "/courses/" + COURSE + "/lives-reconciliation").param("batchSize", "50")))
                .andExpect(status().isOk());

        verify(livesReconciliation).requestCohortReport(COURSE, 50);
        verify(livesReconciliation, never()).reconcileCohort(any(), anyInt());
    }

    // El rol MS dice "es un servicio"; el scope dice cual puede llamar a esta fila.
    @ParameterizedTest(name = "{0}")
    @MethodSource("scopedRows")
    void aServiceWithoutTheScopeOfTheRowIs403(Row row) throws Exception {
        List<String> carried = new ArrayList<>();
        carried.add("MS");
        for (String scope : OFFERED_SCOPES) {
            if (!scope.equals(row.scope())) {
                carried.add("MS," + scope);
            }
        }
        for (String scopes : carried) {
            mvc.perform(asService(scopes, row.request()))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        }
    }

    // Ya no queda ninguno abierto a cualquier servicio: Roadmap declaro el scope en sus needs del
    // registro (tpi-roadmap#139) y Mercado ya lo tenia (tpi-market#126).
    @Test
    void noRowIsOpenToAnyServiceAnymore() {
        List<String> open = MATRIX.stream()
                .filter(row -> row.allowed().contains(Caller.MS) && row.scope() == null)
                .map(Row::toString).toList();

        assertEquals(List.of(), open);
    }

    @Test
    void everyHandlerOfTheServiceHasItsRowInTheMatrix() {
        Set<String> served = new TreeSet<>();
        for (RequestMappingInfo mapping : handlerMapping.getHandlerMethods().keySet()) {
            for (String pattern : mapping.getPatternValues()) {
                if (pattern.startsWith(API)) {
                    Set<RequestMethod> methods = mapping.getMethodsCondition().getMethods();
                    // Sin metodo declarado atiende todos: no puede tener fila, y el test falla.
                    if (methods.isEmpty()) {
                        served.add("ANY " + pattern);
                    }
                    methods.forEach(method -> served.add(method.name() + " " + pattern));
                }
            }
        }
        Set<String> listed = new TreeSet<>();
        MATRIX.forEach(row -> listed.add(row.toString()));

        assertEquals(served, listed, "The matrix and the handlers of the controllers do not match");
    }

    @Test
    void everyPrivateControllerIsInThisContext() {
        List<Class<?>> imported = List.of(AllControllers.class.getAnnotation(Import.class).value());
        List<String> missing = new ArrayList<>();
        for (Class<?> controller : ControllerScan.privateControllers()) {
            if (!imported.contains(controller)) {
                missing.add(controller.getSimpleName());
            }
        }

        assertEquals(List.of(), missing, "Controllers missing from the matrix context");
    }

    // authz-starter 0.2.0: every route a service can reach declares @RequirePermission(serviceScopes), next to
    // the scope of its @PreAuthorize. Accounting has no public or orgless route that a service reaches.
    @Test
    void everyServiceReachableEndpointDeclaresServiceScopes() {
        ServiceEndpointArchitecture.assertServiceScopesDeclared(context, java.util.Map.of());
    }

    // Un controller importado con su flag apagado no registra handlers y la matriz no lo veria.
    @Test
    void everyImportedControllerIsServing() {
        List<String> off = new ArrayList<>();
        for (Class<?> controller : ControllerScan.privateControllers()) {
            if (context.getBeanNamesForType(controller).length == 0) {
                off.add(controller.getSimpleName());
            }
        }

        assertEquals(List.of(), off, "Controllers without a bean: enable their flag in this test");
    }

    // Un servicio llega con MS y con el scope de la fila, si la fila pide uno.
    private static MockHttpServletRequestBuilder as(Caller caller, Row row, MockHttpServletRequestBuilder builder) {
        if (caller == Caller.MS && row.scope() != null) {
            return asService("MS," + row.scope(), builder);
        }
        return as(caller, builder);
    }

    private static MockHttpServletRequestBuilder as(Caller caller, MockHttpServletRequestBuilder builder) {
        if (caller == Caller.MS) {
            return asService("MS", builder);
        }
        return builder.header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", USER)
                .header("X-User-Roles", caller.name());
    }

    private static MockHttpServletRequestBuilder asService(String scopes, MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "service").header("X-Service-Id", "challenges-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", scopes);
    }

    private static Row row(HttpMethod method, String pattern, Caller... allowed) {
        return new Row(method, pattern, List.of(allowed), null);
    }

    // Una fila solo para servicios, que ademas del rol MS exige un scope.
    private static Row scoped(HttpMethod method, String pattern, String scope) {
        return new Row(method, pattern, List.of(Caller.MS), scope);
    }

    // Igual que scoped, pero acepta tambien a un ADMIN (soporte), nunca a un alumno.
    private static Row scopedOrAdmin(HttpMethod method, String pattern, String scope) {
        return new Row(method, pattern, List.of(Caller.MS, Caller.ADMIN), scope);
    }

    // Igual que scopedOrAdmin, pero acepta tambien a un alumno (que lee solo lo suyo, en la capa 2).
    private static Row scopedOrAdminOrStudent(HttpMethod method, String pattern, String scope) {
        return new Row(method, pattern, List.of(Caller.MS, Caller.ADMIN, Caller.STUDENT), scope);
    }

    /**
     * Una fila de la matriz.
     * @param method metodo HTTP
     * @param pattern ruta, con las variables como las declara el controller
     * @param allowed quienes pasan la capa 1
     * @param scope el scope que tiene que traer un servicio, o null si alcanza con MS
     */
    record Row(HttpMethod method, String pattern, List<Caller> allowed, String scope) {

        EnumSet<Caller> allowedSet() {
            return allowed.isEmpty() ? EnumSet.noneOf(Caller.class) : EnumSet.copyOf(allowed);
        }

        MockHttpServletRequestBuilder request() {
            String path = pattern.replace("{courseId}", COURSE).replace("{studentId}", OTHER_STUDENT)
                    .replace("{holdId}", HOLD).replace("{lifeHoldId}", HOLD).replace("{attemptId}", HOLD)
                    .replace("{ledgerEntryId}", HOLD);
            MockHttpServletRequestBuilder builder = MockMvcRequestBuilders.request(method, path);
            if (HttpMethod.POST.equals(method)) {
                String body = path.endsWith("/chest-rewards") ? CHEST_BODY : RESERVATION_BODY;
                if (path.endsWith("/coin-grants")) {
                    body = COIN_GRANT_BODY;
                }
                if (path.endsWith("/void")) {
                    body = "{\"void_id\":\"" + HOLD + "\"}";
                }
                if (path.endsWith("/coin-holds")) {
                    body = HOLD_CREATE_BODY;
                }
                if (path.endsWith("/confirm")) {
                    body = HOLD_CONFIRM_BODY;
                }
                return builder.contentType(MediaType.APPLICATION_JSON).content(body);
            }
            if (HttpMethod.PUT.equals(method)) {
                return builder.contentType(MediaType.APPLICATION_JSON).content(EQUIPPED_BODY);
            }
            if (path.endsWith("/holds")) {
                // Sin sus parametros obligatorios responderia 400 antes del @PreAuthorize.
                return builder.param("course_id", COURSE).param("student_id", OTHER_STUDENT).param("order_id", HOLD);
            }
            return builder;
        }

        @Override
        public String toString() {
            return method.name() + " " + pattern;
        }
    }

    /** Todos los controllers privados, con la seguridad y el manejo de errores reales. */
    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, FlywayAutoConfiguration.class,
            DataJpaRepositoriesAutoConfiguration.class})
    @Import({AccountController.class, CourseEconomyController.class, PlatformEconomyController.class,
            StudentEconomyController.class,
            ChallengeLifeOutcomeController.class, ChallengeEconomicOutcomeController.class,
            ChallengeReservationController.class,
            ChestRewardController.class, CoinGrantController.class, CoinGrantOrganizationController.class,
            CourseBalanceController.class,
            CoinHoldAccountController.class,
            CoinHoldCommandController.class, CoinHoldCommandExceptionHandler.class,
            CoinHoldQueryController.class, CoinsHistoryController.class, CoinsReconciliationController.class,
            InventoryEquipmentController.class, InventoryQueryController.class, ItemMovementsController.class,
            LifeHoldQueryController.class, LivesAvailabilityController.class,
            LivesHistoryController.class, AuditTrailController.class,
            LivesReconciliationController.class, SecurityConfig.class, GatewayIdentityFilter.class,
            GlobalExceptionHandler.class, AuthzConfig.class})
    static class AllControllers {
    }
}
