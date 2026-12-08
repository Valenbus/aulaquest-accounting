package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.listeners.accounts.CoursesEventsListener;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Base of the end-to-end scenarios of docs/test-plans/99 (level E2E-SVC): the service as a black box, entered
 * through its real borders. HTTP goes through the real security chain with the Gateway headers; events go
 * through the common dispatcher, exactly as the Kafka listener hands them over; MySQL is real and every flag
 * is on as in {@code prod}. Only Courses is a double (the PAR-12 of the base class and the authorization port
 * here), as in {@code LivesCycleEndToEndMySqlIntegrationTest}.
 * <p>There is no broker here on purpose. The broker base lets one context consume per group: a second context
 * with these flags on that broker would share its group and lose messages. The wire (keys, headers, DLT) is
 * covered by the broker classes; the scenarios here are about the business journey across HTTP and events
 * (docs/test-plans/00-README.md: each case at the lowest level that really proves it).
 * <p>Accounts are opened by the real enrollment (STUDENT_ENROLLED through {@link AccountLifecycleService}), so
 * their counters and ledgers agree from the start. The subclasses add no properties: they share one context.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "spring.kafka.listener.auto-startup=false",
        "app.accounts.queries-enabled=true",
        "app.lives.purchase.enabled=true",
        "app.lives.history.enabled=true",
        "app.lives.reconciliation.enabled=true",
        "app.coins.reconciliation.enabled=true",
        "app.inventory.queries.enabled=true",
        "app.audit.query.enabled=true",
        "app.challenges.rectification.enabled=true",
        "app.holds.commands.enabled=true",
        "app.holds.expiration.enabled=true",
        "app.holds.collective.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        "app.holds.queries.enabled=true",
        "app.lives.availability.enabled=true",
        "app.coins.history.enabled=true",
        "app.inventory.equipment.enabled=true",
        // As in prod: an item is equipped only once the hold of its order is COMMITTED.
        "app.inventory.equip.require-confirmed-purchase=true"
})
abstract class AbstractAccountingEndToEndTest extends AbstractChallengeFlowMySqlIntegrationTest {

    protected static final String API = "/api/accounting";

    @Autowired
    protected AccountLifecycleService accountLifecycle;

    /** The real listener of courses.events; not started (no broker here), called as the container would. */
    @Autowired
    protected CoursesEventsListener coursesEvents;

    /** Courses, for the layer-2 checks of the queries; it answers yes unless a test says otherwise. */
    @MockitoBean
    protected CourseAuthorizationPort courses;

    private final List<UUID> enrolledAccounts = new ArrayList<>();

    @BeforeEach
    void coursesAuthorizesEveryone() {
        when(courses.hasAccess(any(), anyString(), any())).thenReturn(true);
    }

    /** Runs before the base class cleanup: enrolled accounts are not created through its fixture. */
    @AfterEach
    void deleteEnrolledAccounts() {
        for (UUID account : enrolledAccounts) {
            String cohort = jdbcTemplate.queryForObject("SELECT course_cohort_id FROM student_accounts WHERE id = ?",
                    String.class, account.toString());
            deleteDomainData(account);
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
            // The enrollment gate opens a row per cohort (OPEN, or the archive job once archived).
            jdbcTemplate.update("DELETE FROM cohort_archive_jobs WHERE course_cohort_id = ?", cohort);
        }
        enrolledAccounts.clear();
    }

    /** Fixture-only DELETEs of what these scenarios also write: coin holds and the audit lines of the account. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        // The answers of a collective charge are keyed course:goal, so the cleanup of the base does not see them.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key LIKE (SELECT CONCAT(course_cohort_id, ':%')"
                + " FROM student_accounts WHERE id = ?)", id);
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM audit_entries_audit WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM audit_entries WHERE account_id = ?", id);
        super.deleteDomainData(accountId);
    }

    // ---- accounts ----------------------------------------------------------------------------

    /**
     * Opens an account as Courses does, with STUDENT_ENROLLED, inside an organization.
     * @param organization organization the account is born in
     * @param student student id
     * @param course cohort id
     * @return the account
     */
    protected Fixture enroll(String organization, String student, String course) {
        String eventId = trackEvent(UUID.randomUUID().toString());
        AccountKey key = new AccountKey(student, course);
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organization)) {
            accountLifecycle.enroll(new StudentEnrolledEvent(eventId, "STUDENT_ENROLLED", key,
                    UUID.randomUUID().toString(), COURSES, "ROSTER_VALIDATED", Instant.now()));
        }
        return opened(student, course);
    }

    /** The account a test opened on its own, so the cleanup of this class deletes it. */
    protected Fixture opened(String student, String course) {
        UUID id = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM student_accounts WHERE student_id = ?"
                + " AND course_cohort_id = ?", String.class, student, course));
        enrolledAccounts.add(id);
        return new Fixture(id, student, course);
    }

    // ---- courses.events, through its real listener ------------------------------------------

    /** Courses' STUDENT_UNENROLLED, handed to the real listener of courses.events. */
    protected void unenroll(String organization, Fixture account) {
        coursesEvents.onCourseEvent(coursesEnvelope("STUDENT_UNENROLLED", """
                {"enrollment_id": "%s", "course_cohort_id": "%s", "student_id": "%s",
                 "reason": "Baja solicitada por el alumno", "performed_by_user_id": "%s",
                 "unenrolled_at": "%s"}
                """.formatted(enrollmentOf(account.student(), account.course()), account.course(),
                account.student(), account.student(), Instant.now())), organization);
    }

    /**
     * Courses' STUDENT_ENROLLED, handed to the real listener of courses.events. It carries the enrollment id of
     * the existing account, if there is one: the service refuses another enrollment id for an active account.
     */
    protected void enrollThroughCourses(String organization, String student, String course) {
        coursesEvents.onCourseEvent(coursesEnvelope("STUDENT_ENROLLED", """
                {"enrollment_id": "%s", "course_cohort_id": "%s", "student_id": "%s",
                 "validation_type": "ROSTER_VALIDATED", "enrolled_at": "%s"}
                """.formatted(enrollmentOf(student, course), course, student, Instant.now())), organization);
    }

    /** Courses' COURSE_COHORT_ARCHIVED, handed to the real listener of courses.events. */
    protected void archive(String organization, String course) {
        archive(organization, course, trackEvent(UUID.randomUUID().toString()));
    }

    /** Same as {@link #archive(String, String)} with a chosen event id, already tracked, for a redelivery. */
    protected void archive(String organization, String course, String eventId) {
        coursesEvents.onCourseEvent(coursesEnvelope(eventId, "COURSE_COHORT_ARCHIVED", """
                {"course_cohort_id": "%s", "archived_at": "%s"}
                """.formatted(course, Instant.now())), organization);
    }

    /** The enrollment id of the account of the pair, or a new one when there is no account yet. */
    private String enrollmentOf(String student, String course) {
        List<String> ids = jdbcTemplate.queryForList("SELECT enrollment_id FROM student_accounts WHERE student_id = ?"
                + " AND course_cohort_id = ?", String.class, student, course);
        return ids.isEmpty() ? UUID.randomUUID().toString() : ids.get(0);
    }

    private String coursesEnvelope(String eventType, String payload) {
        return coursesEnvelope(trackEvent(UUID.randomUUID().toString()), eventType, payload);
    }

    private static String coursesEnvelope(String eventId, String eventType, String payload) {
        return """
                {"event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "%s",
                 "producer": "%s", "payload": %s}
                """.formatted(eventId, eventType, Instant.now(), COURSES, payload);
    }

    // ---- events ------------------------------------------------------------------------------

    /**
     * Hands an envelope to the dispatcher with the organization header of another organization.
     * @param organization the organization_id header of the message
     */
    protected void dispatchIn(String organization, String topic, String eventType, String producer, Fixture account,
                              String payload) {
        String eventId = trackEvent(UUID.randomUUID().toString());
        dispatcher.dispatch(topic, account.partitionKey(), """
                {"event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "2026-10-30T12:00:00Z",
                 "producer": "%s", "payload": %s}
                """.formatted(eventId, eventType, producer, payload), organization);
    }

    /** Mercado's HOLD_CREATE_REQUESTED of a direct purchase. */
    protected static String holdCreate(Fixture account, String order, String amount) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "DIRECT_PURCHASE",
                 "amount": %s}
                """.formatted(account.student(), account.course(), order, amount);
    }

    /** Mercado's ITEM_CONFIRMED of a shield bought with that order. */
    protected static String shieldConfirmed(Fixture account, String order, int charges) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "Escudo", "item_type": "%s", "effect": "%s", "applicable_challenge_scope": "ALL", "usable_in_exams": true, "max_charges": %d}
                """.formatted(account.student(), account.course(), order,
                charges == 2 ? TWO_CHARGE_ITEM : SINGLE_CHARGE_ITEM, SHIELD, ABSORB_FAILURE, charges);
    }

    /**
     * Market sells a shield (hold, confirmation and item, in the organization of the dispatcher) and the student
     * equips it over HTTP, as the real purchase goes.
     * @return the item
     */
    protected UUID buyAndEquipShield(Fixture account, String organization, String price, int charges)
            throws Exception {
        String order = UUID.randomUUID().toString();
        dispatchIn(organization, ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, order, price));
        dispatchIn(organization, ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, account,
                "{\"hold_id\": \"" + holdOf(order) + "\"}");
        dispatchIn(organization, MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account,
                shieldConfirmed(account, order, charges));
        UUID item = itemOf(order);
        equip(account, organization, item);
        return item;
    }

    /** The student's whole equipment selection over HTTP; it must be accepted. */
    protected void equip(Fixture account, String organization, UUID... items) throws Exception {
        mvc.perform(asStudent(put(API + "/courses/{c}/accounts/me/items/equipped", account.course()),
                        account.student(), organization).contentType(MediaType.APPLICATION_JSON)
                        .content(equipBody(items)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected").isEmpty());
    }

    /**
     * Body of the equipment PUT. Each item goes to the only row its scope admits, and an item of
     * scope ALL or without scope to PRACTICAL, the content type of {@code reserve}.
     */
    protected String equipBody(UUID... items) {
        StringBuilder entries = new StringBuilder();
        for (UUID item : items) {
            entries.append(entries.isEmpty() ? "" : ", ").append("{\"item_instance_id\": \"").append(item)
                    .append("\", \"row\": \"").append(rowFor(item)).append("\"}");
        }
        return "{\"items\": [" + entries + "]}";
    }

    private EquipmentRow rowFor(UUID item) {
        // An id that is not in the table (a test of an unknown item) goes to PRACTICAL too.
        String scope = jdbcTemplate.queryForList("SELECT applicable_challenge_scope FROM inventory_items WHERE id = ?",
                String.class, item.toString()).stream().filter(Objects::nonNull).findFirst().orElse(null);
        // An ALL item goes to PRACTICAL, the content type of reserve, not to ALL_CHALLENGES.
        EquipmentRow row = EquipmentRow.defaultRowFor(scope == null ? null : ApplicableChallengeScope.valueOf(scope));
        return row == EquipmentRow.ALL_CHALLENGES ? EquipmentRow.PRACTICAL : row;
    }

    /** An approved attempt without a life at stake, in the organization of the tests. */
    protected void credit(Fixture account, String coins) {
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, UUID.randomUUID().toString(), "APPROVED", coins, null));
    }

    /** Market reserves and charges an order of that type. */
    protected void chargeOrder(Fixture account, String type, String amount, String extra) {
        String order = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "%s", "amount": %s%s}
                """.formatted(account.student(), account.course(), order, type, amount, extra));
        dispatch(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, account,
                "{\"hold_id\": \"" + holdOf(order) + "\"}");
    }

    /** One contribution of the account to a new goal, and the batch charge of that goal. */
    protected void collective(Fixture account, String amount, String settlement) {
        String goal = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "COLLECTIVE_PURCHASE",
                 "amount": %s, "ttl_seconds": %d}
                """.formatted(account.student(), account.course(), goal, amount, 3600L));
        dispatch(ACCOUNTING_EVENTS, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", MARKET, account, """
                {"order_id": "%s", "course_id": "%s", "expected_hold_ids": ["%s"], "expected_total_amount": %s,
                 "settlement": "%s"}
                """.formatted(goal, account.course(), holdOf(goal), amount, settlement));
    }

    /** The id of the hold of an order. */
    protected String holdOf(String order) {
        return jdbcTemplate.queryForObject("SELECT id FROM coin_holds WHERE order_id = ?", String.class, order);
    }

    /** The id of the item of an order. */
    protected UUID itemOf(String order) {
        return UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, order));
    }

    // ---- HTTP identities ---------------------------------------------------------------------

    /** A student behind the Gateway, in an organization. */
    protected static MockHttpServletRequestBuilder asStudent(MockHttpServletRequestBuilder request, String student,
                                                             String organization) {
        return person(request, student, "ALUMNO", organization);
    }

    /** An administrator behind the Gateway, in an organization. */
    protected static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request,
                                                           String organization) {
        return person(request, UUID.randomUUID().toString(), "ADMIN", organization);
    }

    /** A professor behind the Gateway, in an organization. */
    protected static MockHttpServletRequestBuilder asProfessor(MockHttpServletRequestBuilder request,
                                                               String organization) {
        return person(request, UUID.randomUUID().toString(), "PROFESOR", organization);
    }

    /** Another service with the read scope of Accounting, asserting an organization. */
    protected static MockHttpServletRequestBuilder asReadingService(MockHttpServletRequestBuilder request,
                                                                    String organization) {
        return request.header("X-Principal-Type", "service").header("X-Service-Id", "ranking-service")
                .header("X-Service-Scopes", "MS,accounting.account.read")
                .header(OrganizationContext.HEADER, organization)
                .param(OrganizationContext.QUERY_PARAMETER, organization);
    }

    private static MockHttpServletRequestBuilder person(MockHttpServletRequestBuilder request, String user,
                                                        String role, String organization) {
        return request.header("X-Principal-Type", "user").header("X-User-Id", user).header("X-User-Roles", role)
                .header(OrganizationContext.HEADER, organization);
    }
}
