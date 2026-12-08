package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Un lock que no se consiguio a tiempo, o un deadlock, es transitorio: 503 con
 * Retry-After en vez del 500 generico (plan de resiliencia, 6.1).
 */
class LockContentionErrorResponseTest {

    private static final String PATH = "/api/accounting/courses/c-1/challenge-reservations";

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    static Stream<Exception> lockFailures() {
        return Stream.of(
                new CannotAcquireLockException("Lock wait timeout exceeded; try restarting transaction"),
                new DeadlockLoserDataAccessException("Deadlock found when trying to get lock", null),
                new PessimisticLockingFailureException("could not obtain lock"),
                new PessimisticLockException("could not obtain lock"),
                new LockTimeoutException("lock timeout"));
    }

    @ParameterizedTest
    @MethodSource("lockFailures")
    @DisplayName("lock no conseguido o deadlock: 503 RESOURCE_BUSY con Retry-After, sin detalle interno")
    void lockContentionIsServiceUnavailable(Exception failure) {
        ResponseEntity<ErrorApi> answer = handler.handleLockContention(failure, new MockHttpServletRequest("POST", PATH));

        ErrorApi body = answer.getBody();
        assertNotNull(body);
        assertEquals(503, answer.getStatusCode().value());
        assertEquals("1", answer.getHeaders().getFirst(HttpHeaders.RETRY_AFTER));
        assertEquals("RESOURCE_BUSY", body.error());
        assertEquals(AccountingErrorCode.ACCOUNTING_ACCOUNT_BUSY, body.code());
        assertEquals(1, body.params().get("retryAfterSeconds"));
        assertEquals(PATH, body.path());
        assertFalse(body.message().contains("Lock wait"), body.message());
        assertFalse(body.message().contains("Deadlock"), body.message());
    }

    /** Lanza lo que el test le pida, como lo haria un caso de uso. */
    @RestController
    static class FailingController {
        @GetMapping("/deadlock")
        String deadlock() {
            throw new DeadlockLoserDataAccessException("Deadlock found when trying to get lock", null);
        }
    }

    @Test
    @DisplayName("Spring elige este handler y no el de la excepcion generica")
    void springPicksTheLockHandlerOverTheCatchAll() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
                .setControllerAdvice(new GlobalExceptionHandler()).build();

        mvc.perform(get("/deadlock"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "1"))
                .andExpect(jsonPath("$.error").value("RESOURCE_BUSY"));
    }
}
