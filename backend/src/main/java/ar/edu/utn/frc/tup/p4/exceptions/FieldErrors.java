package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import org.springframework.validation.FieldError;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns a Bean Validation failure into the errors list of ErrorApi: one
 * entry per violation, with the code of the shared error contract and the
 * limits of the rule in params. The rejected value is never copied.
 */
public final class FieldErrors {

    /** Name of the lower limit in params. */
    private static final String MIN = "min";

    /** Name of the upper limit in params. */
    private static final String MAX = "max";

    /** Constraints that mean the value is missing. */
    private static final Set<String> REQUIRED = Set.of("NotNull", "NotBlank", "NotEmpty");

    /** Constraints with a numeric or length limit. */
    private static final Set<String> RANGE = Set.of("Size", "Min", "Max", "Positive", "PositiveOrZero",
            "Negative", "NegativeOrZero", "DecimalMin", "DecimalMax", "Digits", "Range");

    /** Constraints on the shape of the value. */
    private static final Set<String> FORMAT = Set.of("Pattern", "Email", "UUID", "Past", "PastOrPresent",
            "Future", "FutureOrPresent");

    private FieldErrors() {
    }

    /**
     * Errors of a validated body or form.
     * @param fieldErrors the field errors of the binding result
     * @return one entry per field error
     */
    public static List<FieldErrorDetail> fromFieldErrors(List<FieldError> fieldErrors) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        for (FieldError fieldError : fieldErrors) {
            Map<String, Object> attributes = Map.of();
            if (fieldError.contains(ConstraintViolation.class)) {
                attributes = fieldError.unwrap(ConstraintViolation.class).getConstraintDescriptor().getAttributes();
            }
            errors.add(detail(fieldError.getField(), fieldError.getCode(), attributes));
        }
        return errors;
    }

    /**
     * Errors of validated method parameters.
     * @param violations the violations of the exception
     * @return one entry per violation, named by the last node of its path
     */
    public static List<FieldErrorDetail> fromViolations(Set<ConstraintViolation<?>> violations) {
        List<FieldErrorDetail> errors = new ArrayList<>();
        for (ConstraintViolation<?> violation : violations) {
            String field = fieldOf(violation.getPropertyPath());
            String constraint = violation.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName();
            errors.add(detail(field, constraint, violation.getConstraintDescriptor().getAttributes()));
        }
        return errors;
    }

    /**
     * Name of the field, written like the binding result writes it
     * (items[0].name), so a field has the same name whether it came in a
     * body or as a method parameter. The method node is left out: its name
     * is an internal detail.
     * @param path the property path of the violation
     * @return the field name
     */
    private static String fieldOf(Path path) {
        StringBuilder field = new StringBuilder();
        for (Path.Node node : path) {
            if (node.getKind() == ElementKind.METHOD || node.getKind() == ElementKind.CONSTRUCTOR) {
                continue;
            }
            if (node.getIndex() != null) {
                field.append('[').append(node.getIndex()).append(']');
            }
            if (node.getName() != null) {
                if (!field.isEmpty()) {
                    field.append('.');
                }
                field.append(node.getName());
            }
        }
        return field.toString();
    }

    private static FieldErrorDetail detail(String field, String constraint, Map<String, Object> attributes) {
        if (constraint == null) {
            return FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE);
        }
        if (REQUIRED.contains(constraint)) {
            return FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_REQUIRED);
        }
        if (RANGE.contains(constraint)) {
            return new FieldErrorDetail(field, FieldErrorCode.VALIDATION_OUT_OF_RANGE, limits(constraint, attributes));
        }
        if (FORMAT.contains(constraint)) {
            return FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_FORMAT);
        }
        return FieldErrorDetail.of(field, FieldErrorCode.VALIDATION_INVALID_VALUE);
    }

    /**
     * min and max of the rule, leaving out the defaults that mean "no limit".
     * @param constraint simple name of the constraint annotation
     * @param attributes attributes of the constraint
     * @return the limits, or empty
     */
    private static Map<String, Object> limits(String constraint, Map<String, Object> attributes) {
        Map<String, Object> params = new LinkedHashMap<>();
        switch (constraint) {
            case "Min", "DecimalMin" -> params.put(MIN, attributes.get("value"));
            case "Max", "DecimalMax" -> params.put(MAX, attributes.get("value"));
            case "Positive" -> params.put(MIN, 1);
            case "PositiveOrZero" -> params.put(MIN, 0);
            default -> {
                Object min = attributes.get(MIN);
                Object max = attributes.get(MAX);
                if (min instanceof Number number && number.longValue() > 0) {
                    params.put(MIN, min);
                }
                if (max instanceof Number number && number.longValue() < Integer.MAX_VALUE) {
                    params.put(MAX, max);
                }
            }
        }
        params.values().removeIf(value -> value == null);
        return params;
    }
}
