package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.springframework.kafka.annotation.KafkaListener;

/** Dos listeners repetidos sobre la clase: compilan como un @KafkaListeners. */
@KafkaListener(topics = "market.events")
@KafkaListener(topics = "challenges.events")
public class FixtureRepeatedClassListener {
}
