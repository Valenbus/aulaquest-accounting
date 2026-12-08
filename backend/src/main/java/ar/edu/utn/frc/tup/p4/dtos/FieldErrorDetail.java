package ar.edu.utn.frc.tup.p4.dtos;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One invalid field of an HTTP error, inside ErrorApi.errors.
 * @param field name of the field, parameter or header
 * @param code what is wrong with it
 * @param params limits of the rule (min, max), never the rejected value
 */
public record FieldErrorDetail(String field, FieldErrorCode code, Map<String, Object> params) {

    /**
     * A field error without params.
     * @param field name of the field, parameter or header
     * @param code what is wrong with it
     * @return the error
     */
    public static FieldErrorDetail of(String field, FieldErrorCode code) {
        return new FieldErrorDetail(field, code, Map.of());
    }

    /**
     * A number out of range, for a validation made by hand.
     * @param field name of the field, parameter or header
     * @param min lower limit, or null when the rule has none
     * @param max upper limit, or null when the rule has none
     * @return the error, with the limits in params
     */
    public static FieldErrorDetail outOfRange(String field, Number min, Number max) {
        Map<String, Object> limits = new LinkedHashMap<>();
        if (min != null) {
            limits.put("min", min);
        }
        if (max != null) {
            limits.put("max", max);
        }
        return new FieldErrorDetail(field, FieldErrorCode.VALIDATION_OUT_OF_RANGE, Collections.unmodifiableMap(limits));
    }
}
