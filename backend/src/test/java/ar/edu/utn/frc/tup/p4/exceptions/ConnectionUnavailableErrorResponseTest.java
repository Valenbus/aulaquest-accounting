package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.net.ConnectException;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.util.List;
import java.util.stream.Stream;
import org.hibernate.exception.JDBCConnectionException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cuando el pool no entrega una conexion a tiempo, el pedido no escribio nada y
 * se puede reintentar: 503 SERVICE_BUSY con Retry-After en vez del 500
 * generico. Hikari tira la misma SQLTransientConnectionException para toda
 * adquisicion que falla (pool saturado, MySQL caido, credenciales o base que
 * cambiaron con el servicio arriba), con el ultimo error de conexion como
 * causa: todas esas son 503. Solo una causa que no pasa por Hikari sigue en 500.
 */
class ConnectionUnavailableErrorResponseTest {

    private static final String PATH = "/api/accounting/courses/c-1/accounts/me";

    /** Lo que tira Hikari cuando vence spring.datasource.hikari.connection-timeout. */
    private static final String HIKARI_TIMEOUT = "HikariPool-1 - Connection is not available, "
            + "request timed out after 3000ms (total=15, active=15, idle=0, waiting=3)";

    private static final String ACCESS_DENIED = "Access denied for user 'accounting'@'10.0.0.7'";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    /** Pool saturado: Hikari no tiene un ultimo error de conexion para poner como causa. */
    private static SQLTransientConnectionException poolTimeout() {
        return new SQLTransientConnectionException(HIKARI_TIMEOUT);
    }

    /** Como arma Hikari la excepcion cuando abrir la conexion fallo: getLastConnectionFailure como causa. */
    private static SQLTransientConnectionException poolTimeout(Throwable lastConnectionFailure) {
        return new SQLTransientConnectionException(HIKARI_TIMEOUT, null, lastConnectionFailure);
    }

    static Stream<Exception> poolExhaustion() {
        return Stream.of(
                // JpaTransactionManager: Spring envuelve lo que tiro Hibernate al pedir la conexion.
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
                        new JDBCConnectionException("Unable to acquire JDBC Connection", poolTimeout())),
                new CannotCreateTransactionException("Could not open JDBC Connection for transaction",
                        poolTimeout()),
                // JdbcTemplate o DataSourceUtils, sin JPA.
                new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection", poolTimeout()),
                // Lectura sin transaccion (NOT_SUPPORTED, como el estado de la cuenta): el repositorio
                // pide la conexion y Spring traduce la JDBCConnectionException de Hibernate.
                new DataAccessResourceFailureException("Unable to acquire JDBC Connection",
                        new JDBCConnectionException("Unable to acquire JDBC Connection", poolTimeout())));
    }

    @ParameterizedTest
    @MethodSource("poolExhaustion")
    @DisplayName("pool agotado: 503 SERVICE_BUSY con Retry-After de 2 s, sin detalle interno")
    void poolExhaustionIsServiceUnavailable(Exception failure) {
        assertServiceBusy(handler.handleConnectionUnavailable(failure, new MockHttpServletRequest("GET", PATH)));
    }

    static Stream<Exception> failedAcquisitions() {
        return Stream.of(
                // Credenciales rotadas con el servicio arriba.
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
                        new JDBCConnectionException("Unable to acquire JDBC Connection",
                                poolTimeout(new SQLException(ACCESS_DENIED, "28000", 1045)))),
                // Base borrada con el servicio arriba.
                new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection",
                        poolTimeout(new SQLException("Unknown database 'accounting'", "42000", 1049))),
                // MySQL caido: el driver no llega al puerto.
                new DataAccessResourceFailureException("Unable to acquire JDBC Connection",
                        new JDBCConnectionException("Unable to acquire JDBC Connection",
                                poolTimeout(new SQLNonTransientConnectionException("Communications link failure",
                                        "08S01", new ConnectException("Connection refused"))))));
    }

    @ParameterizedTest
    @MethodSource("failedAcquisitions")
    @DisplayName("Hikari no pudo abrir la conexion (credenciales, base, MySQL caido): tambien 503 SERVICE_BUSY")
    void everyFailedAcquisitionIsServiceUnavailable(Exception failure) {
        ResponseEntity<ErrorApi> answer =
                handler.handleConnectionUnavailable(failure, new MockHttpServletRequest("GET", PATH));

        assertServiceBusy(answer);
        assertFalse(answer.getBody().message().contains("Access denied"), answer.getBody().message());
    }

    static Stream<Exception> causesOutsideHikari() {
        return Stream.of(
                new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
                        new SQLException(ACCESS_DENIED)),
                new CannotCreateTransactionException("no cause"),
                new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection",
                        new SQLException("Unknown database 'accounting'")),
                new DataAccessResourceFailureException("Could not read the result set",
                        new SQLException("Lost connection to MySQL server during query", "08S01")));
    }

    @ParameterizedTest
    @MethodSource("causesOutsideHikari")
    @DisplayName("una causa que no pasa por la espera de Hikari: sigue siendo 500 INTERNAL_ERROR sin Retry-After")
    void causesOutsideHikariStayInternalErrors(Exception failure) {
        ResponseEntity<ErrorApi> answer =
                handler.handleConnectionUnavailable(failure, new MockHttpServletRequest("GET", PATH));

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(500, answer.getStatusCode().value());
        assertNull(answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("INTERNAL_ERROR", body.error());
        assertFalse(body.message().contains("Access denied"), body.message());
    }

    @Test
    @DisplayName("el WARN deja los contadores del pool y la clase del ultimo error, nunca su mensaje")
    void theWarningKeepsWhatTellsSaturationFromAnOutage() {
        Exception outage = new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
                new JDBCConnectionException("Unable to acquire JDBC Connection",
                        poolTimeout(new SQLException(ACCESS_DENIED, "28000", 1045))));
        Exception busy = new CannotGetJdbcConnectionException("Failed to obtain JDBC Connection", poolTimeout());

        List<String> warnings;
        try (LogCapture log = LogCapture.start(GlobalExceptionHandler.class, Level.WARN)) {
            handler.handleConnectionUnavailable(outage, new MockHttpServletRequest("GET", PATH));
            handler.handleConnectionUnavailable(busy, new MockHttpServletRequest("GET", PATH));
            warnings = log.lines(Level.WARN).stream().map(LogCapture.Line::message).toList();
        }

        assertEquals(2, warnings.size(), warnings.toString());
        assertTrue(warnings.get(0).contains("total=15, active=15, idle=0, waiting=3"), warnings.get(0));
        assertTrue(warnings.get(0).contains("last failure: SQLException"), warnings.get(0));
        assertFalse(warnings.get(0).contains("Access denied"), warnings.get(0));
        assertTrue(warnings.get(1).contains("last failure: none"), warnings.get(1));
    }

    private static void assertServiceBusy(ResponseEntity<ErrorApi> answer) {
        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(503, answer.getStatusCode().value());
        assertEquals("2", answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("SERVICE_BUSY", body.error());
        assertEquals(AccountingErrorCode.SERVICE_UNAVAILABLE, body.code());
        assertEquals(2, body.params().get("retryAfterSeconds"));
        assertEquals(PATH, body.path());
        assertFalse(body.message().contains("Hikari"), body.message());
        assertFalse(body.message().contains("JDBC"), body.message());
    }

    /** Lanza lo que el test le pida, como lo haria un caso de uso. */
    @RestController
    static class FailingController {
        @GetMapping("/pool-exhausted")
        String poolExhausted() {
            throw new CannotCreateTransactionException("Could not open JPA EntityManager for transaction",
                    new JDBCConnectionException("Unable to acquire JDBC Connection", poolTimeout()));
        }

        @GetMapping("/pool-exhausted-without-transaction")
        String poolExhaustedWithoutTransaction() {
            throw new DataAccessResourceFailureException("Unable to acquire JDBC Connection",
                    new JDBCConnectionException("Unable to acquire JDBC Connection", poolTimeout()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/pool-exhausted", "/pool-exhausted-without-transaction"})
    @DisplayName("Spring elige este handler y no el de la excepcion generica, con problem+json")
    void springPicksTheConnectionHandlerOverTheCatchAll(String path) throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
                .setControllerAdvice(new GlobalExceptionHandler(), new ProblemJsonContentTypeAdvice()).build();

        mvc.perform(get(path))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "2"))
                .andExpect(jsonPath("$.error").value("SERVICE_BUSY"))
                .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"));
    }
}
