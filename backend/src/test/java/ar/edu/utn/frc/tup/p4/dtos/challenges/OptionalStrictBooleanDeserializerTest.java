package ar.edu.utn.frc.tup.p4.dtos.challenges;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * An optional strict boolean: the literals are read, absent is {@code null}, and an
 * explicit {@code null}, a text or a number are rejected.
 */
class OptionalStrictBooleanDeserializerTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    private record Holder(@JsonDeserialize(using = OptionalStrictBooleanDeserializer.class) Boolean flag) { }

    @Test
    void theLiteralsAreRead() {
        assertEquals(Boolean.TRUE, mapper.readValue("{\"flag\": true}", Holder.class).flag());
        assertEquals(Boolean.FALSE, mapper.readValue("{\"flag\": false}", Holder.class).flag());
    }

    @Test
    void anAbsentFieldIsNull() {
        assertNull(mapper.readValue("{}", Holder.class).flag());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"true\"", "\"false\"", "1", "0", "1.5", "{}", "[]"})
    void anythingThatIsNotALiteralIsRejected(String value) {
        assertThrows(JacksonException.class, () -> mapper.readValue("{\"flag\": " + value + "}", Holder.class));
    }
}
