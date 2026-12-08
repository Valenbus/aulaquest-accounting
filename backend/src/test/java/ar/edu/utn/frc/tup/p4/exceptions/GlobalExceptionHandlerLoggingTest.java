package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An unexpected error (500) always leaves an ERROR line: without it nobody can find the failure. */
class GlobalExceptionHandlerLoggingTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void anUnexpectedErrorIsLoggedWithTheRequestItFailedOn() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/accounting/courses/c-1/accounts/me");

        List<LogCapture.Line> errors;
        try (LogCapture captured = LogCapture.start(GlobalExceptionHandler.class, Level.ERROR)) {
            handler.handleUnexpectedException(new IllegalStateException("boom"), request);
            errors = captured.lines(Level.ERROR);
        }

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).message().contains("GET /api/accounting/courses/c-1/accounts/me"),
                errors.get(0).message());
    }
}
