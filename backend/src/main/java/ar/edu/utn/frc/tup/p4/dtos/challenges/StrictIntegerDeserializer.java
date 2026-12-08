package ar.edu.utn.frc.tup.p4.dtos.challenges;

import lombok.NoArgsConstructor;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Reads an integer without Jackson's coercion: only a JSON integer literal
 * ({@code 1}) that fits an {@code int} is accepted. A text ({@code "1"}) or a
 * decimal ({@code 1.5}) is rejected, so the request ends in 400 and a value
 * Motor did not mean is never truncated. Jackson 3, the one Spring MVC uses.
 */
@NoArgsConstructor
public class StrictIntegerDeserializer extends ValueDeserializer<Integer> {

    /**
     * {@inheritDoc}
     */
    @Override
    public Integer deserialize(JsonParser parser, DeserializationContext context) {
        if (parser.currentToken() == JsonToken.VALUE_NUMBER_INT
                && parser.getNumberType() == JsonParser.NumberType.INT) {
            return parser.getIntValue();
        }
        return (Integer) context.handleUnexpectedToken(Integer.class, parser);
    }
}
