package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A method parameter violation names its field like a body field does, and
 * never with the name of the Java method that was validated.
 */
class FieldErrorsTest {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();

    /** Validated the way MVC validates a controller method. */
    static class History {
        public void page(@Max(100) Integer size, @Valid Filter filter) {
            // only its parameters matter
        }
    }

    /** Nested object, to check the dotted name. */
    record Filter(@NotBlank String course) {
    }

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    @Test
    @DisplayName("Un parametro invalido se nombra por el parametro, sin el nombre del metodo, y con sus limites")
    void aParameterIsNamedWithoutTheMethod() throws NoSuchMethodException {
        List<FieldErrorDetail> errors = FieldErrors.fromViolations(violations(500, new Filter("c-1")));

        assertThat(errors).containsExactly(
                new FieldErrorDetail("size", FieldErrorCode.VALIDATION_OUT_OF_RANGE, Map.of("max", 100L)));
    }

    @Test
    @DisplayName("Un campo anidado se nombra con puntos, igual que en un cuerpo validado")
    void aNestedFieldIsDotted() throws NoSuchMethodException {
        List<FieldErrorDetail> errors = FieldErrors.fromViolations(violations(10, new Filter(" ")));

        assertThat(errors).containsExactly(FieldErrorDetail.of("filter.course", FieldErrorCode.VALIDATION_REQUIRED));
    }

    private static Set<ConstraintViolation<?>> violations(Integer size, Filter filter) throws NoSuchMethodException {
        Method page = History.class.getMethod("page", Integer.class, Filter.class);
        Set<ConstraintViolation<History>> found = FACTORY.getValidator().forExecutables()
                .validateParameters(new History(), page, new Object[] {size, filter});
        return Set.copyOf(found);
    }
}
