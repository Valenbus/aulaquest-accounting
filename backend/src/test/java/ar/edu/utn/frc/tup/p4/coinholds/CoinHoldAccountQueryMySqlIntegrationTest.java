package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import com.jayway.jsonpath.JsonPath;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Active coin holds routes against real MySQL 8, through the real security chain:
 * only PENDING holds come back, only those of the student and cohort asked for,
 * and /me takes the student from the identity whatever the client sends.
 * The MySQL container is shared: each test deletes the rows it created.
 * DELETE is fixture-only: the application never deletes holds nor accounts.
 * The inactive account is deactivated by hand, like the unenrollment does it:
 * the real coin holds port releases its holds and an UPDATE marks it inactive
 * (the lifecycle service needs app.accounts.lifecycle-enabled and its ports).
 */
@TestPropertySource(properties = "app.holds.queries.enabled=true")
class CoinHoldAccountQueryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String ROUTE = "/api/accounting/courses/{courseId}/accounts/{who}/coin-holds";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private AccountCoinReservationsPort coinReservations;
    @Autowired
    private CoinHoldRepository holds;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private MockMvc mvc;
    private String student;
    private String otherStudent;
    private String course;
    private String otherCourse;
    private UUID soonest;
    private UUID latest;
    private UUID otherStudentHold;

    @BeforeEach
    void seedHolds() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        student = UUID.randomUUID().toString();
        otherStudent = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        otherCourse = UUID.randomUUID().toString();
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

        UUID account = openAccount(student, course);
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(account);
            latest = insert(locked, student, course, "ord-late", "250.50", now.plusSeconds(600), null);
            soonest = insert(locked, student, course, "ord-soon", "100.00", now.plusSeconds(300), null);
            insert(locked, student, course, "ord-committed", "40.00", now.plusSeconds(300), "COMMITTED");
            insert(locked, student, course, "ord-released", "60.00", now.plusSeconds(300), "RELEASED");
            accounts.saveLocked(locked);
        });
        UUID otherCohortAccount = openAccount(student, otherCourse);
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(otherCohortAccount);
            insert(locked, student, otherCourse, "ord-other-course", "10.00", now.plusSeconds(300), null);
            accounts.saveLocked(locked);
        });
        UUID otherStudentAccount = openAccount(otherStudent, course);
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(otherStudentAccount);
            otherStudentHold = insert(locked, otherStudent, course, "ord-other-student", "20.00",
                    now.plusSeconds(300), null);
            accounts.saveLocked(locked);
        });
    }

    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                    + " (SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
        // The rejected queries carry no account: found by the cohorts of this test.
        for (String table : List.of("audit_entries_audit", "audit_entries")) {
            jdbc.update("DELETE FROM " + table + " WHERE action = 'COIN_HOLDS_QUERY'"
                    + " AND JSON_UNQUOTE(JSON_EXTRACT(details, '$.courseId')) IN (?, ?)", course, otherCourse);
        }
    }

    @Test
    void aStudentSeesOnlyTheirPendingHoldsOfThatCohortSoonestFirst() throws Exception {
        mvc.perform(asUser(student, "ALUMNO", course, "me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(2))
                .andExpect(jsonPath("$.active_holds[0].hold_id").value(soonest.toString()))
                .andExpect(jsonPath("$.active_holds[0].order_id").value("ord-soon"))
                .andExpect(jsonPath("$.active_holds[0].order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.active_holds[0].amount").value(100.0))
                .andExpect(jsonPath("$.active_holds[1].hold_id").value(latest.toString()));
    }

    @Test
    void meIgnoresAStudentIdSentByTheClient() throws Exception {
        mvc.perform(asUser(student, "ALUMNO", course, "me").param("studentId", otherStudent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(2))
                .andExpect(jsonPath("$.active_holds[0].hold_id").value(soonest.toString()))
                .andExpect(jsonPath("$.active_holds[1].hold_id").value(latest.toString()));
    }

    @Test
    void anAdminSeesTheStudentAskedFor() throws Exception {
        mvc.perform(asUser(USER, "ADMIN", course, otherStudent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(1))
                .andExpect(jsonPath("$.active_holds[0].hold_id").value(otherStudentHold.toString()));
    }

    @Test
    void aStudentWithoutAccountInTheCohortIsNotYetProvisioned() throws Exception {
        // Same answer as GET /me: the enrollment event may not have created the account yet.
        mvc.perform(asUser(otherStudent, "ALUMNO", otherCourse, "me"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_PROVISIONING"));
    }

    @Test
    void anAdminQueryForAStudentWithoutAccountIsNotFound() throws Exception {
        mvc.perform(asUser(USER, "ADMIN", otherCourse, otherStudent))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_NOT_FOUND"));

        // The exception rolls the read-only transaction back: the line must be written at once.
        Map<String, Object> line = jdbc.queryForMap("SELECT result, reason, account_id FROM audit_entries"
                + " WHERE action = 'COIN_HOLDS_QUERY' AND JSON_UNQUOTE(JSON_EXTRACT(details, '$.studentId')) = ?"
                + " AND JSON_UNQUOTE(JSON_EXTRACT(details, '$.courseId')) = ?", otherStudent, otherCourse);
        assertEquals("REJECTED", line.get("result"));
        assertEquals("ACCOUNT_NOT_FOUND", line.get("reason"));
        assertNull(line.get("account_id"));
    }

    @Test
    void anInactiveAccountGivesAnEmptyListBecauseTheDeactivationReleasedItsHolds() throws Exception {
        UUID account = openAccount(otherStudent, otherCourse);
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(account);
            insert(locked, otherStudent, otherCourse, "ord-before-unenroll", "30.00",
                    Instant.now().plusSeconds(300), null);
            accounts.saveLocked(locked);
        });
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(account);
            coinReservations.releaseForDeactivation(locked, AccountDeactivationContext.archived());
            accounts.saveLocked(locked);
        });
        jdbc.update("UPDATE student_accounts SET is_active = FALSE, deletion_reason = 'STUDENT_UNENROLLED',"
                + " deleted_datetime = CURRENT_TIMESTAMP(6) WHERE id = ?", account.toString());

        mvc.perform(asUser(otherStudent, "ALUMNO", otherCourse, "me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(0));
        mvc.perform(asUser(USER, "ADMIN", otherCourse, otherStudent))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(0));
    }

    private UUID openAccount(String studentId, String courseId) {
        UUID id = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(studentId, courseId),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(id);
        return id;
    }

    private UUID insert(StudentAccount locked, String studentId, String courseId, String orderId, String amount,
                        Instant expiresAt, String finalState) {
        CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(locked.getAccountId(), studentId, courseId),
                new HoldOrder(orderId, HoldOrderType.DIRECT_PURCHASE, new BigDecimal(amount)), expiresAt,
                SystemActor.systemUserId());
        if ("COMMITTED".equals(finalState)) {
            hold.commit(USER);
        } else if ("RELEASED".equals(finalState)) {
            hold.release(HoldReleaseReason.AUCTION_LOST, USER);
        } else {
            entityOf(locked).setReservedBalance(locked.getReservedBalance().add(hold.getAmount()));
        }
        holds.insert(hold);
        return hold.getId();
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String courseId, String who) {
        return asUserOf(TestOrganizations.TEST_ORGANIZATION_ID, userId, roles, courseId, who);
    }

    private static MockHttpServletRequestBuilder asUserOf(String organization, String userId, String roles,
                                                          String courseId, String who) {
        return get(ROUTE, courseId, who).header("X-Principal-Type", "user").header("X-Organization-Id", organization)
                .header("X-User-Id", userId).header("X-User-Roles", roles);
    }

    @Test
    void aPersonOfAnotherOrganizationReadsTheseAccountsExactlyAsMissingOnes() throws Exception {
        String missingOwn = answer(asUser(UUID.randomUUID().toString(), "STUDENT", course, "me"));
        String missingOther = answer(asUser(USER, "ADMIN", course, UUID.randomUUID().toString()));

        assertEquals(missingOwn, answer(asUserOf(TestOrganizations.OTHER, student, "STUDENT", course, "me")));
        assertEquals(missingOther, answer(asUserOf(TestOrganizations.OTHER, USER, "ADMIN", course, student)));
        assertNotEquals(missingOwn, answer(asUser(student, "STUDENT", course, "me")),
                "in its own organization the student does see its holds");
    }

    /** Status plus the body, or plus the error code: an error body also carries a timestamp and a path. */
    private String answer(MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
        String body = response.getContentAsString();
        if (response.getStatus() >= 400) {
            return response.getStatus() + " " + JsonPath.read(body, "$.code");
        }
        return response.getStatus() + " " + body;
    }
}
