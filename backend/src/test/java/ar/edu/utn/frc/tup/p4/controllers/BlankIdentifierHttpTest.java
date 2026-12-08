package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.stream.Stream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B5 of the 2026-11-04 audit: a blank courseId or studentId in the path (or in
 * the hold lookup query) is a 400 with an ErrorApi in every family of
 * endpoints, never the 500 of the catch-all. The reservations answer in their
 * own contract ({reason, code, message}) with INVALID_REQUEST.
 */
@SpringBootTest(properties = {
    "app.accounts.queries-enabled=true", "app.challenges.reservations.enabled=true",
    "app.holds.queries.enabled=true", "app.coins.history.enabled=true",
    "app.coins.reconciliation.enabled=true", "app.inventory.equipment.enabled=true",
    "app.inventory.queries.enabled=true", "app.lifeholds.enabled=true",
    "app.lives.availability.enabled=true", "app.lives.history.enabled=true",
    "app.lives.reconciliation.enabled=true", "app.audit.query.enabled=true",
    "app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.inventory.writer.enabled=true", "app.lives.writer.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE,ALL_ACTIVE"})
@AutoConfigureMockMvc
// Without app.holds.commands.enabled there is no HoldParametersCache: the coin grant only needs its limits.
@MockitoBean(types = CoinGrantLimits.class)
class BlankIdentifierHttpTest {

    private static final String API = "/api/accounting";
    private static final String BLANK = " ";
    private static final String COURSE = "course-1";
    private static final String USER = "00000000-0000-4000-8000-0000000000a1";
    private static final String OTHER = "00000000-0000-4000-8000-0000000000b2";
    private static final String ACCOUNTS = API + "/courses/{courseId}/accounts";
    private static final String CHEST_BODY = """
            {"student_id": "00000000-0000-4000-8000-0000000000a1",
             "attempt_id": "00000000-0000-4000-8000-0000000000d4", "amount": 2}
            """;
    private static final String COIN_GRANT_BODY = """
            {"grant_id": "00000000-0000-4000-8000-0000000000d4", "amount": 2, "concept": "CLASS_WORK", "reason": "r",
             "target": "ALL_ACTIVE"}
            """;
    private static final String RESERVATION_BODY = """
            {"student_id": "00000000-0000-4000-8000-0000000000a1", "challenge_id": "chl-1",
             "challenge_type": "NORMAL", "content_type": "PRACTICAL", "life_at_stake": true}
            """;

    @Autowired
    private MockMvc mvc;

    /** No call leaves the service: a blank id must be rejected before asking anyone. */
    @MockitoBean
    private GatewayClient gateway;

    static Stream<Arguments> errorApiRoutes() {
        return Stream.of(
                Arguments.of("own state", student(get(ACCOUNTS + "/me", BLANK))),
                Arguments.of("own coins", student(get(ACCOUNTS + "/me/coins-movements", BLANK))),
                Arguments.of("own lives", student(get(ACCOUNTS + "/me/lives-movements", BLANK))),
                Arguments.of("own items", student(get(ACCOUNTS + "/me/items", BLANK))),
                Arguments.of("own item movements", student(get(ACCOUNTS + "/me/items-movements", BLANK))),
                Arguments.of("own coin holds", student(get(ACCOUNTS + "/me/coin-holds", BLANK))),
                Arguments.of("staff state, blank student", admin(get(ACCOUNTS + "/{studentId}", COURSE, BLANK))),
                Arguments.of("staff state, blank course", admin(get(ACCOUNTS + "/{studentId}", BLANK, OTHER))),
                Arguments.of("coins of a student", admin(get(ACCOUNTS + "/{s}/coins-movements", COURSE, BLANK))),
                Arguments.of("lives of a student", admin(get(ACCOUNTS + "/{s}/lives-movements", COURSE, BLANK))),
                Arguments.of("audit trail", admin(get(ACCOUNTS + "/{s}/audit-trail", COURSE, BLANK))),
                Arguments.of("items of a student", admin(get(ACCOUNTS + "/{s}/items", COURSE, BLANK))),
                Arguments.of("item history", admin(get(ACCOUNTS + "/{s}/items-history", COURSE, BLANK))),
                Arguments.of("item movements", admin(get(ACCOUNTS + "/{s}/items-movements", COURSE, BLANK))),
                Arguments.of("coin holds of a student", admin(get(ACCOUNTS + "/{s}/coin-holds", COURSE, BLANK))),
                Arguments.of("lives availability", admin(get(ACCOUNTS + "/{s}/lives-availability", COURSE, BLANK))),
                Arguments.of("life outcome", admin(get(ACCOUNTS + "/{s}/challenges/{a}/life-outcome", COURSE, BLANK, "att"))),
                Arguments.of("economic outcome",
                        admin(get(ACCOUNTS + "/{s}/challenges/{a}/economic-outcome", COURSE, BLANK, "att"))),
                Arguments.of("equip summary", admin(get(ACCOUNTS + "/{s}/equip-summary", COURSE, BLANK))),
                Arguments.of("public detail", service(ServiceScopes.ACCOUNT_READ,
                        get(ACCOUNTS + "/{s}/public-detail", COURSE, BLANK))),
                Arguments.of("ranking", service(ServiceScopes.ACCOUNT_READ, get(ACCOUNTS, BLANK))),
                Arguments.of("hold lookup", service(ServiceScopes.ACCOUNT_READ, get(API + "/holds")
                        .param("course_id", COURSE).param("student_id", "").param("order_id", "o"))),
                Arguments.of("economy summary", admin(get(API + "/courses/{c}/economy/summary", BLANK))),
                Arguments.of("economy timeline", admin(get(API + "/courses/{c}/economy/timeline", BLANK))),
                Arguments.of("economy movements", admin(get(API + "/courses/{c}/economy/movements", BLANK))),
                Arguments.of("coins reconciliation", admin(get(API + "/courses/{c}/coins-reconciliation", BLANK))),
                Arguments.of("lives reconciliation", admin(get(API + "/courses/{c}/lives-reconciliation", BLANK))),
                Arguments.of("chest reward", service(ServiceScopes.REWARD_WRITE,
                        json(post(API + "/courses/{c}/chest-rewards", BLANK), CHEST_BODY))),
                Arguments.of("coin grant", admin(json(post(API + "/courses/{c}/coin-grants", BLANK), COIN_GRANT_BODY))),
                Arguments.of("coin grant policy", admin(get(API + "/courses/{c}/coin-grants/policy", BLANK))));
    }

    static Stream<Arguments> reservationRoutes() {
        return Stream.of(
                Arguments.of("reservation", service(ServiceScopes.RESERVATION_WRITE,
                        json(post(API + "/courses/{c}/challenge-reservations", BLANK), RESERVATION_BODY))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("errorApiRoutes")
    void aBlankIdentifierIsABadRequestWithAnErrorApi(String name, MockHttpServletRequestBuilder request)
            throws Exception {
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_REQUIRED"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("reservationRoutes")
    void aBlankCourseInAReservationIsAnInvalidRequest(String name, MockHttpServletRequestBuilder request)
            throws Exception {
        mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder builder, String body) {
        return builder.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder student(MockHttpServletRequestBuilder builder) {
        return person("STUDENT", builder);
    }

    private static MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder builder) {
        return person("ADMIN", builder);
    }

    private static MockHttpServletRequestBuilder person(String role, MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "user")
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-User-Id", USER)
                .header("X-User-Roles", role);
    }

    private static MockHttpServletRequestBuilder service(String scope, MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-service")
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS," + scope);
    }
}
