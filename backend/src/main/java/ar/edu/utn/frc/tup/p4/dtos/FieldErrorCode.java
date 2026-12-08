package ar.edu.utn.frc.tup.p4.dtos;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Code of one invalid field inside the errors list of ErrorApi, from the
 * shared error contract (tpi-accounting#247). The value the client sent is
 * never echoed: the limits go in params (min, max).
 */
@Schema(enumAsRef = true)
public enum FieldErrorCode {
    /** The field or parameter is missing or blank. */
    VALIDATION_REQUIRED,
    /** Number or length out of range; params.min and params.max if the rule has them. */
    VALIDATION_OUT_OF_RANGE,
    /** The value does not have the expected format (a date, a UUID, a number). */
    VALIDATION_INVALID_FORMAT,
    /** Any other rule of the field. */
    VALIDATION_INVALID_VALUE,
    /** History window inverted or empty: from is not before to. */
    ACCOUNTING_TIME_WINDOW_INVALID
}
