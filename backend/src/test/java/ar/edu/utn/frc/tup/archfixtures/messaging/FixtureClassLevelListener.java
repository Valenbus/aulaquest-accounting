package ar.edu.utn.frc.tup.archfixtures.messaging;

import org.springframework.kafka.annotation.KafkaListener;

/** Un listener declarado sobre la clase. */
@KafkaListener(topics = "challenges.events")
public class FixtureClassLevelListener {
}
