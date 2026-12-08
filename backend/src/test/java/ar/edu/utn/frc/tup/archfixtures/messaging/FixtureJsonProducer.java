package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.apache.kafka.common.serialization.Serializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

/** Un productor que serializa con el JSON tipado de spring-kafka. */
public class FixtureJsonProducer {

    public Serializer<Object> valueSerializer() {
        return new JacksonJsonSerializer<>();
    }
}
