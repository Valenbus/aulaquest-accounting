package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.springframework.kafka.annotation.KafkaListener;

/** Un segundo listener sobre un topico que ya tiene dueno. */
public class FixtureTopicListener {

    @KafkaListener(topics = "market.events")
    public void onMessage(String message) {
        // las particiones se reparten con el listener comun
    }
}
