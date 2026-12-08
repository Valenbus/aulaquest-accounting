package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Las respuestas comunes a un pedido que no llega al caso de uso: una
 * denegacion de @PreAuthorize, un parametro que viola una restriccion y un
 * cuerpo que no se puede leer. Todas salen con el formato de ErrorApi y sin
 * el texto interno de la excepcion, que puede traer nombres de clases o
 * fragmentos del cuerpo recibido.
 */
class GlobalExceptionHandlerRequestErrorsTest {

    /** Lanza lo que cada test necesita, como lo haria un controller real. */
    @RestController
    static class FailingController {

        @GetMapping("/api/accounting/denied")
        String denied() {
            throw new AccessDeniedException("Access is denied by hasRole('ADMIN') on LivesReconciliationController");
        }

        @GetMapping("/api/accounting/constraint")
        String constraint() {
            throw new ConstraintViolationException("history.size: must be less than or equal to 100", Set.of());
        }

        @PostMapping(path = "/api/accounting/body", consumes = MediaType.APPLICATION_JSON_VALUE)
        String body(@RequestBody Payload payload) {
            return payload.amount().toString();
        }

        @PostMapping(path = "/api/accounting/validated", consumes = MediaType.APPLICATION_JSON_VALUE)
        String validated(@Valid @RequestBody Validated payload) {
            return payload.name();
        }

        @GetMapping("/api/accounting/param")
        String param(@RequestParam("size") Integer size) {
            return size.toString();
        }

        @GetMapping("/api/accounting/header")
        String header(@RequestHeader("X-Course-Id") String course) {
            return course;
        }

        @GetMapping(path = "/api/accounting/json-only", produces = MediaType.APPLICATION_JSON_VALUE)
        Map<String, String> jsonOnly() {
            return Map.of("status", "ok");
        }

        @GetMapping("/api/accounting/ok")
        Map<String, String> ok() {
            return Map.of("status", "ok");
        }

        @GetMapping("/api/accounting/inactive")
        String inactive() {
            throw new AccountInactiveException(UUID.fromString("00000000-0000-4000-8000-0000000000aa"));
        }
    }

    /** Cuerpo minimo con un campo numerico. */
    record Payload(Integer amount) {
    }

    /** Cuerpo con dos reglas de Bean Validation. */
    record Validated(@NotBlank String name, @Min(1) Integer amount) {
    }

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new GlobalExceptionHandler(), new ProblemJsonContentTypeAdvice())
            .build();

    @Test
    @DisplayName("Una denegacion de @PreAuthorize responde 403 ACCESS_FORBIDDEN sin la expresion de seguridad")
    void securityDenialIsForbiddenWithoutTheExpression() throws Exception {
        MvcResult result = mvc.perform(get("/api/accounting/denied"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.path").value("/api/accounting/denied"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("hasRole"), "the response must not reveal which rule denied the call");
        assertFalse(body.contains("LivesReconciliationController"), body);
    }

    @Test
    @DisplayName("Una restriccion violada en un parametro responde 400 VALIDATION_ERROR con el motivo")
    void constraintViolationIsBadRequest() throws Exception {
        mvc.perform(get("/api/accounting/constraint"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value("history.size: must be less than or equal to 100"))
                .andExpect(jsonPath("$.path").value("/api/accounting/constraint"))
                .andExpect(jsonPath("$.validation_errors").isEmpty());
    }

    @Test
    @DisplayName("Un JSON mal formado responde 400 INVALID_REQUEST_BODY sin repetir lo que mando el cliente")
    void malformedJsonIsBadRequestWithoutTheParserDetail() throws Exception {
        MvcResult result = mvc.perform(post("/api/accounting/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 12,"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST_BODY"))
                .andExpect(jsonPath("$.message").value("Request body is invalid"))
                .andExpect(jsonPath("$.path").value("/api/accounting/body"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("JsonParseException") || body.contains("Unexpected end-of-input"), body);
    }

    @Test
    @DisplayName("Un tipo incorrecto en el cuerpo tambien es INVALID_REQUEST_BODY, no un 500")
    void wrongTypeInTheBodyIsBadRequest() throws Exception {
        MvcResult result = mvc.perform(post("/api/accounting/body")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": \"twelve\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_REQUEST_BODY"))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        assertFalse(body.contains("twelve"), "the answer does not echo the rejected value");
        assertFalse(body.contains("java.lang.Integer"), body);
    }

    @Test
    @DisplayName("Cada error lleva el code del contrato comun, ademas del error de hoy")
    void everyErrorCarriesTheSharedCode() throws Exception {
        mvc.perform(get("/api/accounting/denied"))
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.params").isEmpty())
                .andExpect(jsonPath("$.errors").isEmpty());
    }

    @Test
    @DisplayName("Cada error sale como application/problem+json, con type about:blank y los campos de RFC 9457")
    void everyErrorIsAProblemJson() throws Exception {
        mvc.perform(get("/api/accounting/inactive").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Conflict"))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.detail").value("Account is inactive"))
                .andExpect(jsonPath("$.message").value("Account is inactive"))
                .andExpect(jsonPath("$.instance").value("/api/accounting/inactive"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.path").value("/api/accounting/inactive"));
    }

    @Test
    @DisplayName("Una respuesta que no es un error sigue saliendo como application/json")
    void aSuccessfulAnswerKeepsPlainJson() throws Exception {
        mvc.perform(get("/api/accounting/ok"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON));
    }

    @Test
    @DisplayName("Bean Validation: un elemento de errors por campo, con su codigo y los limites, sin el valor")
    void beanValidationListsOneErrorPerField() throws Exception {
        MvcResult result = mvc.perform(post("/api/accounting/validated")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\": \" \", \"amount\": -7}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors.length()").value(2))
                .andExpect(jsonPath("$.errors[?(@.field == 'name')].code").value("VALIDATION_REQUIRED"))
                .andExpect(jsonPath("$.errors[?(@.field == 'amount')].code").value("VALIDATION_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[?(@.field == 'amount')].params.min").value(1))
                .andExpect(jsonPath("$.validation_errors.name").exists())
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains("-7"), "the rejected value is not echoed");
    }

    @Test
    @DisplayName("Un parametro de query que falta es 400 VALIDATION_ERROR, no un 500")
    void aMissingParameterIsAValidationError() throws Exception {
        mvc.perform(get("/api/accounting/param"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_REQUIRED"));
    }

    @Test
    @DisplayName("Un parametro de tipo incorrecto es VALIDATION_ERROR con formato invalido")
    void aWrongTypeParameterIsAnInvalidFormat() throws Exception {
        mvc.perform(get("/api/accounting/param").param("size", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_INVALID_FORMAT"));
    }

    @Test
    @DisplayName("Un header que falta es 400 VALIDATION_ERROR, no un 500")
    void aMissingHeaderIsAValidationError() throws Exception {
        mvc.perform(get("/api/accounting/header"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("X-Course-Id"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_REQUIRED"));
    }

    @Test
    @DisplayName("Un Content-Type que la ruta no acepta es 415 con los tipos aceptados, no un 500")
    void anUnsupportedMediaTypeIs415() throws Exception {
        mvc.perform(post("/api/accounting/body").contentType(MediaType.TEXT_PLAIN).content("12"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("UNSUPPORTED_MEDIA_TYPE"))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"))
                .andExpect(jsonPath("$.params.allowed[0]").value("application/json"));
    }

    @Test
    @DisplayName("Un metodo no soportado lleva el metodo recibido y los permitidos en params")
    void anUnsupportedMethodNamesTheMethods() throws Exception {
        mvc.perform(post("/api/accounting/param"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"))
                .andExpect(jsonPath("$.params.method").value("POST"))
                .andExpect(jsonPath("$.params.allowed[0]").value("GET"));
    }

    @Test
    @DisplayName("Una cuenta inactiva es 409 en cualquier ruta, no un 500, y sin el id de la cuenta")
    void anInactiveAccountIsAConflictEverywhere() throws Exception {
        MvcResult result = mvc.perform(get("/api/accounting/inactive"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_INACTIVE"))
                .andReturn();

        assertFalse(result.getResponse().getContentAsString().contains("0000000000aa"), "no internal id");
    }

    // B15 of the 2026-11-04 audit: an Accept the route cannot produce is a 406 of the client,
    // not an unexpected error. Before the handler it went to the catch-all: an ERROR line with
    // the stack, an ErrorApi that could not be written, and the 406 of Spring without a body.
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/api/accounting/json-only", "/api/accounting/ok"})
    @DisplayName("Un Accept que la ruta no produce es 406, sin linea ERROR")
    void anAcceptTheRouteCannotProduceIsNotAcceptableWithoutAnErrorLine(String route) throws Exception {
        List<LogCapture.Line> errors;
        try (LogCapture captured = LogCapture.start(GlobalExceptionHandler.class, Level.ERROR)) {
            mvc.perform(get(route).accept(MediaType.TEXT_HTML))
                    .andExpect(status().isNotAcceptable())
                    .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.status").value(406))
                    .andExpect(jsonPath("$.code").value("NOT_ACCEPTABLE"))
                    .andExpect(jsonPath("$.path").value(route));
            errors = captured.lines(Level.ERROR);
        }

        assertTrue(errors.isEmpty(), "a 406 is not an unexpected error: " + errors);
    }
}
