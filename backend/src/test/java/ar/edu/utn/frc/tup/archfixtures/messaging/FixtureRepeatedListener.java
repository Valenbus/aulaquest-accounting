package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.springframework.kafka.annotation.KafkaListener;

/** Dos listeners repetidos en un metodo: compilan como un @KafkaListeners. */
public class FixtureRepeatedListener {

    @KafkaListener(topics = "market.events")
    @KafkaListener(topics = "challenges.events")
    public void onMessage(String message) {
        // cada uno compite por las particiones con el listener comun
    }
}
