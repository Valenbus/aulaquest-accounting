package ar.edu.utn.frc.tup.p4.dtos.messaging;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import lombok.NoArgsConstructor;

/**
 * Contracara de JsonRawValue para leer: toma el valor JSON que venga (un
 * objeto anidado, normalmente) y lo guarda como texto JSON, sin mapearlo a
 * ninguna clase. Sin esto, un sobre publicado por el relay no se podria
 * volver a leer como EventEnvelope.
 */
@NoArgsConstructor
public class RawJsonDeserializer extends JsonDeserializer<String> {

    /**
     * {@inheritDoc}
     */
    @Override
    public String deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        JsonNode node = parser.readValueAsTree();
        return node.toString();
    }
}
