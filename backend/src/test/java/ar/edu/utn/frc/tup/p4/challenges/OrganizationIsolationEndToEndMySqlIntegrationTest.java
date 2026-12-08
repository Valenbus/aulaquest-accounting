package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The organization of a row is never crossed (docs/test-plans/02 SEC-09, SEC-10, SEC-11, and 99 E2E-06):
 * an event of one organization never touches an account of another, a person reads an account of another
 * organization exactly as one that does not exist, and the ranking and the economy never add rows of another
 * organization.
 * <p>{@code UNIQUE(student_id, course_cohort_id)} is global, so the same pair cannot live in two
 * organizations. The foreign accounts are the same student in another cohort ({@code foreign}) and another
 * student in the same cohort ({@code neighbour}), both in {@link TestOrganizations#OTHER}. Each foreign
 * account has data (coins, lives, a pending hold, an equipped item, audit lines), and every isolation check
 * has a positive control from its own organization, so an empty answer cannot pass for the wrong reason.
 */
class OrganizationIsolationEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String MINE = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String OTHER = TestOrganizations.OTHER;
    /** Routes of one student a person can ask for, under /courses/{c}/accounts/{s}. */
    private static final List<String> STUDENT_ROUTES = List.of("", "/coins-movements", "/lives-movements",
            "/coin-holds", "/items", "/items-history", "/equip-summary", "/lives-availability", "/audit-trail");
    /** Fields that change with every request and say nothing about the data. */
    private static final List<String> VOLATILE = List.of("timestamp", "request_id", "path", "instance",
            "generated_at", "trace_id");

    private String student;
    private String cohort;
    private String foreignCohort;
    private Fixture mine;
    private Fixture foreign;
    private Fixture neighbour;

    @BeforeEach
    void twoOrganizations() throws Exception {
        student = UUID.randomUUID().toString();
        cohort = UUID.randomUUID().toString();
        foreignCohort = UUID.randomUUID().toString();
        mine = enroll(MINE, student, cohort);
        foreign = enroll(OTHER, student, foreignCohort);
        neighbour = enroll(OTHER, UUID.randomUUID().toString(), cohort);
        credit(OTHER, foreign, "20.00");
        credit(OTHER, neighbour, "35.00");
        // A pending hold, and an item bought, confirmed and equipped: every route of the foreign account has data.
        dispatchIn(OTHER, ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, foreign,
                holdCreate(foreign, UUID.randomUUID().toString(), "5.00"));
        String order = UUID.randomUUID().toString();
        dispatchIn(OTHER, ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, foreign, holdCreate(foreign, order,
                "3.00"));
        dispatchIn(OTHER, ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, foreign,
                "{\"hold_id\": \"" + holdOf(order) + "\"}");
        dispatchIn(OTHER, MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, foreign, shieldConfirmed(foreign, order, 1));
        mvc.perform(asStudent(put(API + "/courses/{c}/accounts/me/items/equipped", foreignCohort), student, OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(equipBody(itemOf(order))))
                .andExpect(status().isOk());
    }

    // E2E-06: an event of my organization addressed to an account of another one is an unknown account.
    @Test
    void eventsOfOneOrganizationNeverTouchTheAccountsOfAnother() throws Exception {
        Map<String, Object> foreignBefore = accountRow(foreign);
        Map<String, Object> neighbourBefore = accountRow(neighbour);
        int foreignRows = rowsOf(foreign);
        int neighbourRows = rowsOf(neighbour);

        dispatchIn(MINE, CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, foreign,
                completed(foreign, UUID.randomUUID().toString(), "APPROVED", "50.00", null));
        dispatchIn(MINE, ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, foreign,
                holdCreate(foreign, UUID.randomUUID().toString(), "1.00"));
        dispatchIn(MINE, MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, neighbour, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(neighbour.student(), neighbour.course(), UUID.randomUUID()));
        dispatchIn(MINE, MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, neighbour,
                shieldConfirmed(neighbour, UUID.randomUUID().toString(), 1));

        assertAll("the accounts of the other organization are untouched",
                () -> assertEquals(foreignBefore, accountRow(foreign)),
                () -> assertEquals(neighbourBefore, accountRow(neighbour)),
                () -> assertEquals(foreignRows, rowsOf(foreign)),
                () -> assertEquals(neighbourRows, rowsOf(neighbour)));
        // How those messages are answered is not asserted on purpose. Decision P8 (identity-adoption-plan.md)
        // sends them to the DLT and never answers them; today they take the path of an unknown account
        // (identity-adoption-notes.md, "Diferencias", 1). Pinning either would be pinning a known gap.

        // Control: the same closure inside its own organization does reach the account.
        dispatchIn(OTHER, CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, foreign,
                completed(foreign, UUID.randomUUID().toString(), "APPROVED", "50.00", null));
        assertBalance(foreign, "67.00");
    }

    // SEC-10: every route of a student answers an account of another organization as one that does not exist.
    @Test
    void anAdministratorReadsAnAccountOfAnotherOrganizationExactlyAsOneThatDoesNotExist() throws Exception {
        String nobody = UUID.randomUUID().toString();
        for (String route : STUDENT_ROUTES) {
            String path = API + "/courses/{c}/accounts/{s}" + route;
            Answer foreignFromMine = answer(mvc.perform(asAdmin(get(path, foreignCohort, student), MINE))
                    .andReturn().getResponse(), student);
            Answer nobodyFromMine = answer(mvc.perform(asAdmin(get(path, foreignCohort, nobody), MINE))
                    .andReturn().getResponse(), nobody);
            Answer foreignFromItsOwn = answer(mvc.perform(asAdmin(get(path, foreignCohort, student), OTHER))
                    .andReturn().getResponse(), student);
            Answer nobodyFromItsOwn = answer(mvc.perform(asAdmin(get(path, foreignCohort, nobody), OTHER))
                    .andReturn().getResponse(), nobody);

            assertEquals(nobodyFromMine, foreignFromMine, route + ": another organization looks like nobody");
            assertNotEquals(nobodyFromItsOwn, foreignFromItsOwn,
                    route + ": control, from its own organization the account has data");
        }
    }

    // RSV-23: Motor asserting my organization cannot reserve on an account of another one.
    @Test
    void motorCannotReserveOnAnAccountOfAnotherOrganization() throws Exception {
        String attempt = UUID.randomUUID().toString();
        String body = reserveBody(foreign, attempt, true);

        mvc.perform(reservation(foreignCohort, body, MINE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_NOT_FOUND"));
        assertEquals(0, holdCount(foreign), "nothing reserved");
        // Control: from its own organization the same reservation goes through.
        mvc.perform(reservation(foreignCohort, body, OTHER)).andExpect(status().isCreated());
    }

    // SEC-11: a cohort with accounts in two organizations is ranked per organization.
    @Test
    void theRankingOfACohortOnlyListsTheAccountsOfTheAssertedOrganization() throws Exception {
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts", cohort), MINE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].student_id").value(mine.student()));
        mvc.perform(asReadingService(get(API + "/courses/{c}/accounts", cohort), OTHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].student_id").value(neighbour.student()));
    }

    // SEC-09 and the economy of a cohort shared by two organizations.
    @Test
    void theEconomyOfACohortOnlyAddsTheAccountsOfTheOrganizationOfTheCaller() throws Exception {
        mvc.perform(asAdmin(get(API + "/courses/{c}/economy/summary", cohort), MINE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.total").value(1))
                .andExpect(jsonPath("$.coins.in_circulation").value(0.0));
        mvc.perform(asAdmin(get(API + "/courses/{c}/economy/summary", cohort), OTHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accounts.total").value(1))
                .andExpect(jsonPath("$.coins.in_circulation").value(35.0));
    }

    @Test
    void anAdministratorCannotReadTheEconomyOfACohortCoursesSaysIsNotOfItsOrganization() throws Exception {
        when(courses.hasAccess(any(), eq(foreignCohort), any())).thenReturn(false);

        mvc.perform(asAdmin(get(API + "/courses/{c}/economy/summary", foreignCohort), MINE))
                .andExpect(status().isForbidden());
        mvc.perform(asAdmin(get(API + "/courses/{c}/economy/timeline", foreignCohort), MINE))
                .andExpect(status().isForbidden());
    }

    // The economy of the organization (ECO-10): money of another organization never enters it.
    @Test
    void theEconomyOfMyOrganizationDoesNotMoveWhenAnotherOrganizationEarns() throws Exception {
        BigDecimal mineBefore = inCirculation(MINE);
        BigDecimal otherBefore = inCirculation(OTHER);

        credit(OTHER, foreign, "40.00");

        assertEquals(0, mineBefore.compareTo(inCirculation(MINE)), "my organization");
        assertEquals(0, otherBefore.add(new BigDecimal("40.00")).compareTo(inCirculation(OTHER)), "the other one");
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** An approved attempt without a life at stake, settled inside the organization. */
    private void credit(String organization, Fixture account, String coins) {
        dispatchIn(organization, CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, UUID.randomUUID().toString(), "APPROVED", coins, null));
    }

    /** Motor's reservation, as a service behind the Gateway asserting an organization. */
    private static MockHttpServletRequestBuilder reservation(
            String course, String body, String organization) {
        return post(reservationRoute(course))
                .contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-Principal-Type", "service").header("X-Service-Id", "challenges-engine")
                .header("X-Service-Scopes", "MS,accounting.reservation.write")
                .header(OrganizationContext.HEADER, organization)
                .param("organization_id", organization);
    }

    private Map<String, Object> accountRow(Fixture account) {
        return jdbcTemplate.queryForMap("SELECT organization_id, total_balance, reserved_balance, current_lives,"
                + " reserved_lives, total_lives_lost, is_active, last_updated_datetime FROM student_accounts"
                + " WHERE id = ?", account.id().toString());
    }

    /** Every row the account owns, plus the outbox rows of its organization under its key. */
    private int rowsOf(Fixture account) {
        String id = account.id().toString();
        return jdbcTemplate.queryForObject("SELECT (SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM coin_holds WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM life_holds WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM inventory_items WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM challenge_settlements WHERE account_id = ?)"
                + " + (SELECT COUNT(*) FROM outbox_events WHERE partition_key = ? AND organization_id = ?)",
                Integer.class, id, id, id, id, id, id, id, account.partitionKey(), OTHER);
    }


    private BigDecimal inCirculation(String organization) throws Exception {
        String body = mvc.perform(asAdmin(get(API + "/economy/summary"), organization))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).path("coins").path("in_circulation").decimalValue();
    }

    /**
     * What a response says, without what changes with each request and with the student id masked, so the
     * answer about two different students can be compared.
     */
    private Answer answer(MockHttpServletResponse response, String studentId) throws Exception {
        String body = response.getContentAsString().replace(studentId, "<student>");
        JsonNode json = body.isBlank() ? null : mapper.readTree(body);
        strip(json);
        return new Answer(response.getStatus(), json);
    }

    private static void strip(JsonNode node) {
        if (node instanceof ObjectNode object) {
            object.remove(VOLATILE);
        }
        if (node != null) {
            node.forEach(OrganizationIsolationEndToEndMySqlIntegrationTest::strip);
        }
    }

    private record Answer(int status, JsonNode body) {
    }
}
