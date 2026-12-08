package ar.edu.utn.frc.tup.p4.configs;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.Layout;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.impl.ContextDataFactory;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;
import org.apache.logging.log4j.util.StringMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The log backend is Log4j2 and log4j2-spring.xml prints what the platform asks for:
 * traceId, spanId and requestId in every line, with outside values unable to forge a line.
 */
class LoggingBackendTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String SPAN_ID = "00f067aa0ba902b7";

    private static LoggerContext context;
    private static Configuration configuration;

    @BeforeAll
    static void loadTheProductionConfiguration() throws Exception {
        URI location = LoggingBackendTest.class.getResource("/log4j2-spring.xml").toURI();
        context = new LoggerContext("logging-backend-test");
        context.setConfigLocation(location);
        configuration = context.getConfiguration();
    }

    @AfterAll
    static void stop() {
        context.stop();
    }

    @Test
    void slf4jIsBoundToLog4j2AndLogbackIsGone() {
        assertTrue(LoggerFactory.getILoggerFactory().getClass().getName().startsWith("org.apache.logging.slf4j."),
                LoggerFactory.getILoggerFactory().getClass().getName());
        assertFalse(isOnTheClasspath("ch.qos.logback.classic.Logger"), "Logback must not come back");
        assertFalse(isOnTheClasspath("org.apache.log4j.Logger"), "Log4j 1.x must never be on the classpath");
    }

    @Test
    void everyLineCarriesTraceIdSpanIdAndRequestId() {
        String line = render("CONSOLE", "account created",
                Map.of("traceId", TRACE_ID, "spanId", SPAN_ID, "requestId", "req-7f3a"));

        assertTrue(line.contains("[traceId=" + TRACE_ID + " spanId=" + SPAN_ID + " requestId=req-7f3a]"), line);
        assertTrue(line.contains("INFO"), line);
        assertTrue(line.endsWith("account created" + System.lineSeparator()), line);
    }

    @Test
    void aLineWithoutTraceShowsADashInEachField() {
        String line = render("CONSOLE", "job run", Map.of());

        assertTrue(line.contains("[traceId=- spanId=- requestId=-]"), line);
    }

    @Test
    void anEmptyValueInTheMdcShowsADashToo() {
        String line = render("CONSOLE", "job run", Map.of("traceId", "", "requestId", ""));

        assertTrue(line.contains("[traceId=- spanId=- requestId=-]"), line);
    }

    @Test
    void aRequestThroughTheRealFilterIsLoggedWithItsRequestId() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Request-Id", "req-7f3a");
        Map<String, String> mdcDuringTheRequest = new HashMap<>();

        new TraceCorrelationFilter().doFilter(request, new MockHttpServletResponse(),
                (req, res) -> mdcDuringTheRequest.putAll(MDC.getCopyOfContextMap()));

        String line = render("CONSOLE", "inside the request", mdcDuringTheRequest);
        assertTrue(line.contains(" requestId=req-7f3a]"), line);
    }

    @Test
    void aLineBreakFromOutsideCannotForgeALogLine() {
        String line = render("CONSOLE", "eventType=X\nWARN forged line",
                Map.of("requestId", "req-1\r\nERROR forged request"));

        assertEquals(1, line.lines().count(), line);
        assertTrue(line.contains("eventType=X\\nWARN forged line"), line);
        assertTrue(line.contains("requestId=req-1\\r\\nERROR forged request]"), line);
    }

    /**
     * Known limit, documented in docs/observability/logs.md: the message of the line is
     * escaped, but the exception (its own message and its stack trace) is printed as is.
     */
    @Test
    void theMessageIsEscapedButTheExceptionKeepsItsLines() {
        String line = render("CONSOLE", Level.ERROR, "failed\nINFO forged", Map.of(),
                new IllegalStateException("boom\nERROR forged by the exception"));

        assertTrue(line.lines().findFirst().orElseThrow().endsWith(": failed\\nINFO forged"), line);
        assertTrue(line.lines().anyMatch(printed -> printed.equals("ERROR forged by the exception")), line);
        assertTrue(line.lines().anyMatch(printed -> printed.contains("\tat ")), line);
    }

    @Test
    void anAuditLineCarriesItsLevelSoACriticalOneIsFoundAsError() {
        String info = render("AUDIT", Level.INFO, "COINS_REVERSAL by admin", Map.of(), null);
        String error = render("AUDIT", Level.ERROR, "CRITICAL: confirm of hold x", Map.of(), null);

        assertTrue(info.contains(" INFO  AUDIT [traceId=- "), info);
        assertTrue(error.contains(" ERROR AUDIT [traceId=- spanId=- requestId=-] : CRITICAL: confirm of hold x"),
                error);
    }

    @Test
    void theAuditLoggerHasItsOwnAppenderAndDoesNotRepeatInTheRoot() {
        assertNotNull(configuration.getLoggers().get("accounting.audit"), "accounting.audit needs its own logger");
        assertFalse(configuration.getLoggers().get("accounting.audit").isAdditive());
        assertEquals(Level.INFO, configuration.getLoggers().get("accounting.audit").getLevel());

        String line = render("AUDIT", "COINS_REVERSAL by admin", Map.of("traceId", TRACE_ID));

        assertTrue(line.contains(" INFO  AUDIT [traceId=" + TRACE_ID
                + " spanId=- requestId=-] : COINS_REVERSAL by admin"), line);
    }

    private static String render(String appender, String message, Map<String, String> mdc) {
        return render(appender, Level.INFO, message, mdc, null);
    }

    private static String render(String appender, Level level, String message, Map<String, String> mdc,
                                 Throwable thrown) {
        StringMap contextData = ContextDataFactory.createContextData();
        mdc.forEach(contextData::putValue);
        Log4jLogEvent event = Log4jLogEvent.newBuilder()
                .setLoggerName("ar.edu.utn.frc.tup.p4.Sample")
                .setLevel(level)
                .setMessage(new SimpleMessage(message))
                .setContextData(contextData)
                .setThrown(thrown)
                .build();
        Layout<?> layout = configuration.getAppender(appender).getLayout();
        return new String(layout.toByteArray(event), StandardCharsets.UTF_8);
    }

    private static boolean isOnTheClasspath(String className) {
        try {
            Class.forName(className, false, LoggingBackendTest.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException absent) {
            return false;
        }
    }
}
