package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Entrega E de Persona 3: los dos historiales de vidas de punta a punta, con los
 * headers del Gateway, la seguridad real y MySQL real.
 *
 * <p>El historial se carga con sus dos flags, como en prod: el suyo y el de las
 * consultas de cuenta, que trae la identidad real de Persona 1. Esas consultas piden
 * la autorizacion contra Cursos; su adaptador real se simula para aislar este test,
 * igual que en RankingSummaryIntegrationTest. El historial no la usa.</p>
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.history.enabled=true",
    "app.accounts.queries-enabled=true",
    // Mismo nivel que en produccion: el application.properties de test baja todo a WARN.
    "logging.level.accounting.audit=INFO"})
class LivesHistoryIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String OWN_ROUTE = "/api/accounting/courses/{courseId}/accounts/me/lives-movements";
    private static final String ADMIN_ROUTE = "/api/accounting/courses/{courseId}/accounts/{studentId}/lives-movements";
    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private LivesLedgerWriteService writer;
    @Autowired
    private InitialLivesPort initialLives;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** Cursos (capa 2 de las consultas de cuenta): el historial nunca lo consulta. */
    @MockitoBean
    private CourseAuthorizationPort courses;

    private final List<UUID> createdAccounts = new ArrayList<>();

    // ------------------------------------------------------------------ fixtures

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra asientos ni cuentas.
        for (UUID id : createdAccounts) {
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id.toString());
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id.toString());
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id.toString());
        }
        createdAccounts.clear();
    }

    /** Alta con 3 vidas y una compra al maximo (asiento cero). */
    private UUID accountWithHistory(AccountKey key) {
        UUID accountId = transactionTemplate.execute(status -> {
            String enrollmentId = UUID.randomUUID().toString();
            StudentAccount account = accounts.create(key, enrollmentId, USER);
            initialLives.initialize(account, new LifeParameters(1, 3, 3), enrollmentId);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(accountId, 0, 3,
                LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", SystemActor.systemUserId()));
        return accountId;
    }

    /** Alta con 3 vidas y una perdida por desafio, igual que la liquidacion de un desafio desaprobado. */
    private UUID accountWithLoss(AccountKey key) {
        UUID accountId = transactionTemplate.execute(status -> {
            String enrollmentId = UUID.randomUUID().toString();
            StudentAccount account = accounts.create(key, enrollmentId, USER);
            initialLives.initialize(account, new LifeParameters(1, 3, 3), enrollmentId);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockById(accountId);
            entityOf(account).setCurrentLives(2);
            entityOf(account).setTotalLivesLost(1);
            accounts.saveLocked(account);
            writer.recordChallengeDeduct(accountId, 2, "chl-1", SystemActor.systemUserId());
        });
        return accountId;
    }

    private static AccountKey newKey() {
        return new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String userId,
                                                    String role) {
        return request.header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", role);
    }

    // ------------------------------------------------------------------ tests

    @Test
    @DisplayName("/me devuelve el historial propio, en orden fijo y con el asiento cero visible")
    void studentReadsOwnHistory() throws Exception {
        AccountKey key = newKey();
        accountWithHistory(key);

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()), key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").doesNotExist())
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.total_pages").value(1))
                .andExpect(jsonPath("$.content[0].movement_type").value("LIFE_PURCHASE_CREDIT"))
                .andExpect(jsonPath("$.content[0].quantity").value(0))
                .andExpect(jsonPath("$.content[0].lives_after").value(3))
                .andExpect(jsonPath("$.content[0].source_reference_id").value("ord-1"))
                .andExpect(jsonPath("$.content[0].reversion_of_id").value(nullValue()))
                .andExpect(jsonPath("$.content[0].reversed_by_entry_id").value(nullValue()))
                .andExpect(jsonPath("$.content[1].movement_type").value("INITIAL_CREDIT"))
                .andExpect(jsonPath("$.content[0].student_id").doesNotExist())
                .andExpect(jsonPath("$.content[0].account_id").doesNotExist());
    }

    @Test
    @DisplayName("Una pagina mas alla de cualquier fila es una pagina vacia con el total real, no un 400 (B14)")
    void aPagePastAnyRowIsAnEmptyPage() throws Exception {
        AccountKey key = newKey();
        accountWithLoss(key);

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("page", "21474837").param("size", "100"),
                        key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.total_elements").value(2));
    }

    @Test
    @DisplayName("/me refleja el credito inicial y la perdida, con el INITIAL_CREDIT como primer movimiento")
    void historyShowsCreditAndLoss() throws Exception {
        AccountKey key = newKey();
        accountWithLoss(key);

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()), key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.content[0].movement_type").value("CHALLENGE_DEDUCT"))
                .andExpect(jsonPath("$.content[0].quantity").value(-1))
                .andExpect(jsonPath("$.content[0].lives_after").value(2))
                .andExpect(jsonPath("$.content[0].source_reference_id").value("chl-1"))
                .andExpect(jsonPath("$.content[1].movement_type").value("INITIAL_CREDIT"))
                .andExpect(jsonPath("$.content[1].quantity").value(3))
                .andExpect(jsonPath("$.content[1].lives_after").value(3));
        // Orden del mas nuevo al mas viejo: la ultima pagina trae el primer movimiento de la cuenta.
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("size", "1").param("page", "1"),
                        key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_pages").value(2))
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].movement_type").value("INITIAL_CREDIT"));
    }

    @Test
    @DisplayName("/me usa la identidad autenticada: otro alumno ve su propia cuenta, no la ajena")
    void studentCannotReadAnotherStudent() throws Exception {
        AccountKey key = newKey();
        accountWithHistory(key);

        // Sin cuenta propia en la cohorte: la misma respuesta que GET /me, nunca la cuenta ajena.
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()), UUID.randomUUID().toString(), "ALUMNO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_PROVISIONING"))
                .andExpect(content().string(not(containsString("movement_type"))));
        mockMvc.perform(as(get(ADMIN_ROUTE, key.courseCohortId(), key.studentId()), UUID.randomUUID().toString(),
                        "ALUMNO"))
                .andExpect(status().isForbidden())
                .andExpect(content().string(not(containsString("movement_type"))));
    }

    @Test
    @DisplayName("ADMIN lee el historial de un alumno explicito; la cohorte separa las cuentas")
    void adminReadsExplicitStudent() throws Exception {
        AccountKey key = newKey();
        accountWithHistory(key);

        mockMvc.perform(as(get(ADMIN_ROUTE, key.courseCohortId(), key.studentId()), USER, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2));
        // Otra cohorte, donde el alumno no tiene cuenta: 404, no una pagina vacia.
        mockMvc.perform(as(get(ADMIN_ROUTE, UUID.randomUUID().toString(), key.studentId()), USER, "ADMIN"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_NOT_FOUND"));
    }

    @Test
    @DisplayName("PROFESSOR no accede a ninguno de los dos historiales")
    void professorIsForbidden() throws Exception {
        AccountKey key = newKey();

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()), USER, "PROFESOR"))
                .andExpect(status().isForbidden());
        mockMvc.perform(as(get(ADMIN_ROUTE, key.courseCohortId(), key.studentId()), USER, "PROFESOR"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Un servicio con rol MS no accede al historial de vidas de un alumno")
    void serviceIsForbidden() throws Exception {
        AccountKey key = newKey();

        mockMvc.perform(get(ADMIN_ROUTE, key.courseCohortId(), key.studentId())
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "MS"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Cada consulta ADMIN queda en la auditoria con quien la hizo y su resultado, aun sin cuenta")
    void adminQueryIsAudited(CapturedOutput output) throws Exception {
        AccountKey key = newKey();
        UUID accountId = accountWithHistory(key);
        String missingCourse = UUID.randomUUID().toString();

        mockMvc.perform(as(get(ADMIN_ROUTE, key.courseCohortId(), key.studentId()), USER, "ADMIN"))
                .andExpect(status().isOk());
        mockMvc.perform(as(get(ADMIN_ROUTE, missingCourse, key.studentId()), USER, "ADMIN"))
                .andExpect(status().isNotFound());

        String admin = "LIVES_HISTORY_QUERY actorType=USER actor=" + USER + " role=ADMIN accountId=";
        String success = " reference=- result=SUCCESS reason=- studentId=" + key.studentId() + " courseId=";
        String rejected = " reference=- result=REJECTED reason=ACCOUNT_NOT_FOUND studentId=" + key.studentId()
                + " courseId=";
        assertThat(output.getOut())
                .contains(admin + accountId + success + key.courseCohortId())
                // Sin cuenta en esa cohorte: rechazada, sin accountId.
                .contains(admin + "-" + rejected + missingCourse);
    }

    @Test
    @DisplayName("La consulta propia del alumno no es administrativa: no deja linea de auditoria")
    void ownQueryIsNotAudited(CapturedOutput output) throws Exception {
        AccountKey key = newKey();
        accountWithHistory(key);

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()), key.studentId(), "ALUMNO"))
                .andExpect(status().isOk());

        assertThat(output.getOut()).doesNotContain("LIVES_HISTORY_QUERY");
    }

    @Test
    @DisplayName("Sin identidad del Gateway no hay historial")
    void requiresGatewayIdentity() throws Exception {
        mockMvc.perform(get(OWN_ROUTE, "crs-1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Paginado y ventana invalidos responden 400")
    void rejectsInvalidQueries() throws Exception {
        AccountKey key = newKey();

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("size", "101"), key.studentId(), "ALUMNO"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"));
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("page", "-1"), key.studentId(), "ALUMNO"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId())
                        .param("from", "2026-09-20T00:00:00Z").param("to", "2026-09-10T00:00:00Z"),
                        key.studentId(), "ALUMNO"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("from"))
                .andExpect(jsonPath("$.errors[0].code").value("ACCOUNTING_TIME_WINDOW_INVALID"));
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("from", "ayer"), key.studentId(), "ALUMNO"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("La ventana temporal filtra filas y conteo con el mismo criterio")
    void filtersByWindow() throws Exception {
        AccountKey key = newKey();
        accountWithHistory(key);

        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("to", "2000-01-01T00:00:00-03:00"),
                        key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(0))
                .andExpect(jsonPath("$.content.length()").value(0));
        mockMvc.perform(as(get(OWN_ROUTE, key.courseCohortId()).param("from", "2000-01-01T00:00:00-03:00")
                        .param("size", "1"), key.studentId(), "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.total_pages").value(2))
                .andExpect(jsonPath("$.content.length()").value(1));
    }
}
