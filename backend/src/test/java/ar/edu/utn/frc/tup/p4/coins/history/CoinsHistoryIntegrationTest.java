package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.configs.AuthzConfig;
import ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter;
import ar.edu.utn.frc.tup.p4.configs.SecurityConfig;
import ar.edu.utn.frc.tup.p4.controllers.CoinsHistoryController;
import ar.edu.utn.frc.tup.p4.exceptions.GlobalExceptionHandler;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsBalanceSnapshot;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsHistoryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.SecurityContextIdentityProvider;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.data.jpa.autoconfigure.DataJpaRepositoriesAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import testconfig.CoinsPersistenceConfiguration;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end history over the real H2 coins schema: controller, security and services.
 * Boots only the history slice, not Application: other modules' JPA repositories
 * (messaging, accounts, holds) are unknown to the coins-only EntityManagerFactory.
 */
@SpringBootTest(classes = CoinsHistoryIntegrationTest.HistoryIntegrationConfiguration.class,
        properties = "app.coins.history.enabled=true")
@AutoConfigureMockMvc
class CoinsHistoryIntegrationTest {

    private static final String OWN_ROUTE = "/api/accounting/courses/{courseId}/accounts/me/coins-movements";
    private static final String ADMIN_ROUTE =
            "/api/accounting/courses/{courseId}/accounts/{studentId}/coins-movements";
    private static final String COHORT = "course-42";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private DataSource dataSource;
    @Autowired
    private StubCoinsAccountPort accountPort;

    private JdbcTemplate jdbc;
    private final Set<UUID> insertedAccounts = new HashSet<>();

    @BeforeEach
    void beforeEach() {
        jdbc = new JdbcTemplate(dataSource);
        accountPort.clear();
        insertedAccounts.clear();
        LedgerCleanup.delete(jdbc, "delete from coins_ledgers");
        jdbc.update("delete from student_accounts");
    }

    @Test
    void authorizedAccountWithNoHistoryIsAnEmptyPage() throws Exception {
        accountPort.seed(UUIDs.s("account-1"), "00000000-0000-4000-8000-0000000000a1", COHORT, true);

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.total_elements").value(0))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20));
    }

    @Test
    void ownHistoryWithoutAccountIsNotYetProvisioned() throws Exception {
        // Same answer as GET /me: the enrollment event may not have created the account yet.
        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000e1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_PROVISIONING"));
    }

    @Test
    void adminHistoryOfAStudentWithoutAccountIsNotFound() throws Exception {
        // A mistyped studentId must not look like a student without movements.
        mockMvc.perform(get(ADMIN_ROUTE, COHORT, "alumno-inexistente")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000ad")
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_NOT_FOUND"));
    }

    @Test
    void historyIsScopedToStudentAndCohort() throws Exception {
        UUID studentAccount = UUIDs.s("account-1");
        UUID anotherAccount = UUIDs.s("account-2");
        UUID otherCohortAccount = UUIDs.s("account-3");
        accountPort.seed(studentAccount, "00000000-0000-4000-8000-0000000000a1", COHORT, true);
        accountPort.seed(anotherAccount, "alumno-2", COHORT, true);
        accountPort.seed(otherCohortAccount, "00000000-0000-4000-8000-0000000000a1", "course-99", true);
        seedEntry(studentAccount, "10.00", "10.00", "CHALLENGE_CREDIT", "ch-1", null,
                Instant.parse("2026-09-01T10:00:00Z"));
        seedEntry(studentAccount, "20.00", "30.00", "CHALLENGE_CREDIT", "ch-2", null,
                Instant.parse("2026-09-02T10:00:00Z"));
        seedEntry(anotherAccount, "99.00", "99.00", "CHALLENGE_CREDIT", "ch-x", null,
                Instant.parse("2026-09-02T11:00:00Z"));
        seedEntry(otherCohortAccount, "77.00", "77.00", "CHALLENGE_CREDIT", "ch-y", null,
                Instant.parse("2026-09-02T12:00:00Z"));

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].sourceReferenceId").doesNotExist())
                .andExpect(jsonPath("$.content[0].source_reference_id").value("ch-2"))
                .andExpect(jsonPath("$.content[1].source_reference_id").value("ch-1"));
    }

    @Test
    void inactiveAccountPreservesItsHistory() throws Exception {
        UUID account = UUIDs.s("account-1");
        accountPort.seed(account, "00000000-0000-4000-8000-0000000000a1", COHORT, false);
        seedEntry(account, "10.00", "10.00", "CHALLENGE_CREDIT", "ch-1", null,
                Instant.parse("2026-09-01T10:00:00Z"));
        seedEntry(account, "5.00", "15.00", "CHALLENGE_CREDIT", "ch-2", null,
                Instant.parse("2026-09-02T10:00:00Z"));

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2));
    }

    @Test
    void reversalRelationshipSurvivesTheTimeWindowFilter() throws Exception {
        UUID account = UUIDs.s("account-1");
        accountPort.seed(account, "00000000-0000-4000-8000-0000000000a1", COHORT, true);
        UUID originalId = UUID.randomUUID();
        UUID reversalId = UUID.randomUUID();
        Instant originalAt = Instant.parse("2026-09-15T10:00:00Z");
        Instant reversalAt = Instant.parse("2026-09-01T10:00:00Z");
        seedEntryId(originalId, account, "25.00", "100.00", "CHALLENGE_CREDIT", "ch-1", null, originalAt);
        seedEntryId(reversalId, account, "-25.00", "75.00", "COINS_REVERSAL", "ch-1", originalId, reversalAt);

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .param("from", "2026-09-10T00:00:00Z")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(originalId.toString()))
                .andExpect(jsonPath("$.content[0].amount").value(25.0))
                .andExpect(jsonPath("$.content[0].reversed_by_entry_id").value(reversalId.toString()));
    }

    @Test
    void windowIsInclusiveOnFromAndExclusiveOnTo() throws Exception {
        UUID account = UUIDs.s("account-1");
        accountPort.seed(account, "00000000-0000-4000-8000-0000000000a1", COHORT, true);
        seedEntry(account, "10.00", "10.00", "CHALLENGE_CREDIT", "ch-1", null,
                Instant.parse("2026-09-01T10:00:00Z"));
        seedEntry(account, "20.00", "30.00", "CHALLENGE_CREDIT", "ch-2", null,
                Instant.parse("2026-09-02T10:00:00Z"));
        seedEntry(account, "30.00", "60.00", "CHALLENGE_CREDIT", "ch-3", null,
                Instant.parse("2026-09-03T10:00:00Z"));

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .param("from", "2026-09-02T00:00:00Z")
                        .param("to", "2026-09-03T00:00:00Z")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.content[0].source_reference_id").value("ch-2"));
    }

    @Test
    void pagingIsStableNewestFirst() throws Exception {
        UUID account = UUIDs.s("account-1");
        accountPort.seed(account, "00000000-0000-4000-8000-0000000000a1", COHORT, true);
        Instant base = Instant.parse("2026-09-01T10:00:00Z");
        for (int i = 1; i <= 5; i++) {
            seedEntry(account, BigDecimal.valueOf(i).toPlainString(), BigDecimal.valueOf(i).toPlainString(),
                    "CHALLENGE_CREDIT", "ch-" + i, null, base.plus(Duration.ofHours(i)));
        }

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .param("page", "0").param("size", "2")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(5))
                .andExpect(jsonPath("$.total_pages").value(3))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].source_reference_id").value("ch-5"))
                .andExpect(jsonPath("$.content[1].source_reference_id").value("ch-4"));

        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .param("page", "2").param("size", "2")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].source_reference_id").value("ch-1"));
    }

    @Test
    void rolesAreEnforcedOnBothRoutes() throws Exception {
        accountPort.seed(UUIDs.s("account-1"), "00000000-0000-4000-8000-0000000000a1", COHORT, true);
        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(OWN_ROUTE, COHORT)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk());
        mockMvc.perform(get(ADMIN_ROUTE, COHORT, "alumno-2")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminReadsAnotherStudentsHistory() throws Exception {
        UUID account = UUIDs.s("account-1");
        accountPort.seed(account, "alumno-2", COHORT, true);
        seedEntry(account, "10.00", "10.00", "CHALLENGE_CREDIT", "ch-1", null,
                Instant.parse("2026-09-01T10:00:00Z"));

        mockMvc.perform(get(ADMIN_ROUTE, COHORT, "alumno-2")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000ad")
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1));
    }

    private void ensureAccount(UUID accountId) {
        if (insertedAccounts.add(accountId)) {
            jdbc.update("insert into student_accounts (id) values (?)", accountId);
        }
    }

    private void seedEntry(UUID account, String amount, String balance, String movement,
                           String reference, UUID reversion, Instant at) {
        seedEntryId(UUID.randomUUID(), account, amount, balance, movement, reference, reversion, at);
    }

    private void seedEntryId(UUID id, UUID account, String amount, String balance, String movement,
                             String reference, UUID reversion, Instant at) {
        ensureAccount(account);
        OffsetDateTime createdAt = OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
        jdbc.update("insert into coins_ledgers "
                        + "(id, account_id, amount, balance_after, movement_type, source_reference_id, "
                        + "reversion_of_id, performed_by_actor_id, performed_by_actor_role, description, "
                        + "created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)"
                        + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                id, account, new BigDecimal(amount), new BigDecimal(balance), movement, reference,
                reversion, movement.equals("COINS_REVERSAL") ? UUIDs.s("00000000-0000-4000-8000-0000000000ad") : null,
                movement.equals("COINS_REVERSAL") ? "ADMIN" : null, "seeded", createdAt,
                "system", createdAt, "system", true);
    }

    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, FlywayAutoConfiguration.class,
            DataJpaRepositoriesAutoConfiguration.class})
    @Import({CoinsPersistenceConfiguration.class, LedgerQueryServiceImpl.class,
            CoinsHistoryServiceImpl.class, CoinsHistoryController.class,
            SecurityContextIdentityProvider.class, SecurityConfig.class, GatewayIdentityFilter.class,
            GlobalExceptionHandler.class, AuditLogger.class, AuthzConfig.class})
    static class HistoryIntegrationConfiguration {

        @Bean
        public StubCoinsAccountPort stubCoinsAccountPort() {
            return new StubCoinsAccountPort();
        }
    }

    /** Minimal double: only keyed resolution is used by these history flows. */
    static class StubCoinsAccountPort implements CoinsAccountPort {

        private final Map<UUID, Keyed> keys = new HashMap<>();

        private record Keyed(String student, String cohort) {
        }

        public void seed(UUID accountId, String student, String cohort, boolean active) {
            keys.put(accountId, new Keyed(student, cohort));
        }

        public void clear() {
            keys.clear();
        }

        @Override
        public CoinsAccountHandle findById(UUID accountId) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public CoinsAccountHandle lockById(UUID accountId) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public void saveLocked(CoinsAccountHandle lockedAccount) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public void saveAllLocked(List<CoinsAccountHandle> lockedAccounts) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public List<UUID> findAccountIds(UUID afterAccountId, int limit) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public List<CoinsBalanceSnapshot> findBalanceSnapshots(List<UUID> accountIds) {
            throw new UnsupportedOperationException("not used by history flows");
        }

        @Override
        public Optional<UUID> findAccountIdByKey(String studentId, String courseCohortId) {
            return keys.entrySet().stream()
                    .filter(entry -> entry.getValue().student().equals(studentId)
                            && entry.getValue().cohort().equals(courseCohortId))
                    .map(Map.Entry::getKey)
                    .findFirst();
        }
    }

    private static final class UUIDs {
        private UUIDs() {
        }

        private static UUID s(String name) {
            return UUID.nameUUIDFromBytes(name.getBytes());
        }
    }
}