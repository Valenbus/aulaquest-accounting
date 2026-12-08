package ar.edu.utn.frc.tup.p4.dtos.challenges;

import lombok.NoArgsConstructor;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/**
 * Lee un booleano sin la coercion de Jackson: solo acepta los literales JSON
 * {@code true} y {@code false}. Un texto ({@code "true"}) o un numero
 * ({@code 1}, {@code 0}) se rechazan, asi el pedido termina en 400 y no se
 * interpreta un valor que Motor no quiso mandar. Es de Jackson 3, el que usa
 * Spring MVC: el de Jackson 2 (MappersConfig) no pasa por los controllers.
 */
@NoArgsConstructor
public class StrictBooleanDeserializer extends ValueDeserializer<Boolean> {

    /**
     * {@inheritDoc}
     */
    @Override
    public Boolean deserialize(JsonParser parser, DeserializationContext context) {
        JsonToken token = parser.currentToken();
        if (token == JsonToken.VALUE_TRUE) {
            return Boolean.TRUE;
        }
        if (token == JsonToken.VALUE_FALSE) {
            return Boolean.FALSE;
        }
        return (Boolean) context.handleUnexpectedToken(Boolean.class, parser);
    }
}
