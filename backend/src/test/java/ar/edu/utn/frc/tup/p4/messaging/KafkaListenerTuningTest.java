package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.listeners.accounts.CoursesEventsListener;
import ar.edu.utn.frc.tup.p4.listeners.challenges.ChallengeEventsListener;
import ar.edu.utn.frc.tup.p4.listeners.messaging.InboundEventsListener;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Los hilos del listener comun y el lote de courses.events se leen como
 * placeholder en la anotacion KafkaListener, que no puede inyectar
 * MessagingProperties. Su default tiene que ser el mismo de MessagingProperties:
 * si no, un ambiente sin la propiedad usa un valor y el bean informa otro.
 */
class KafkaListenerTuningTest {

    private final MessagingProperties defaults = new MessagingProperties();

    @Test
    @DisplayName("El listener comun corre con inbound-concurrency hilos, por defecto 3")
    void inboundListenerConcurrencyComesFromTheProperty() throws Exception {
        Method onMessage = InboundEventsListener.class.getMethod("onMessage", ConsumerRecord.class);
        KafkaListener listener = onMessage.getAnnotation(KafkaListener.class);

        assertEquals("${accounting.messaging.inbound-concurrency:" + defaults.getInboundConcurrency() + "}",
                listener.concurrency());
        assertEquals(3, defaults.getInboundConcurrency());
    }

    @Test
    @DisplayName("challenges.events corre en su propio listener con challenges-concurrency hilos, por defecto 3")
    void challengesListenerConcurrencyComesFromTheProperty() throws Exception {
        Method onMessage = ChallengeEventsListener.class.getMethod("onMessage", ConsumerRecord.class);
        KafkaListener listener = onMessage.getAnnotation(KafkaListener.class);

        assertEquals("accounting-challenges", listener.id());
        assertEquals("${accounting.messaging.challenges-concurrency:" + defaults.getChallengesConcurrency() + "}",
                listener.concurrency());
        assertEquals(3, defaults.getChallengesConcurrency());
    }

    @Test
    @DisplayName("El relay corre cada relay-fixed-delay ms, por defecto 250 (#440)")
    void relayFixedDelayComesFromTheProperty() throws Exception {
        Scheduled scheduled = OutboxRelay.class.getMethod("publishPending").getAnnotation(Scheduled.class);

        assertEquals("${accounting.messaging.relay-fixed-delay:" + defaults.getRelayFixedDelay() + "}",
                scheduled.fixedDelayString());
        assertEquals(250L, defaults.getRelayFixedDelay());
    }

    @Test
    @DisplayName("courses.events lee courses-max-poll-records mensajes por vez, por defecto 10")
    void coursesListenerMaxPollRecordsComesFromTheProperty() throws Exception {
        Method onCourseRecord = CoursesEventsListener.class.getMethod("onCourseRecord", ConsumerRecord.class);
        KafkaListener listener = onCourseRecord.getAnnotation(KafkaListener.class);

        assertArrayEquals(new String[] {"max.poll.records=${accounting.messaging.courses-max-poll-records:"
                + defaults.getCoursesMaxPollRecords() + "}"}, listener.properties(),
                Arrays.toString(listener.properties()));
        assertEquals(10, defaults.getCoursesMaxPollRecords());
    }

    @Test
    @DisplayName("El resto de los listeners lee 10 mensajes por vez")
    void sharedMaxPollRecordsDefaultsTo10() {
        assertEquals(10, defaults.getMaxPollRecords());
    }
}
