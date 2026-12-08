package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;

import java.util.Map;

/** Un productor como el de Accounting: texto, y bytes tal cual para el DLT. */
public class FixtureStringProducer {

    public DelegatingByTypeSerializer valueSerializer() {
        return new DelegatingByTypeSerializer(Map.of(String.class, new StringSerializer(),
                byte[].class, new ByteArraySerializer()), true);
    }
}
