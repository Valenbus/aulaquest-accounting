package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.KafkaTopicCheck;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El manejador de errores tambien escribe en el DLT de cada topico de entrada:
 * si falta, un mensaje fallido traba su particion. El chequeo lo nombra.
 */
class KafkaTopicCheckInboundDeadLetterTest {

    private static final List<String> INBOUND_DLTS = List.of("courses.events.DLT", "challenges.events.DLT",
            "market.events.DLT");

    /** Chequeo con un broker simulado que tiene solo los topicos indicados. */
    private static final class FakeBrokerCheck extends KafkaTopicCheck {

        private final Set<String> existing;
        private final List<Collection<String>> queries = new ArrayList<>();

        FakeBrokerCheck(Set<String> existingTopics) {
            super(null, new MessagingProperties());
            this.existing = existingTopics;
        }

        @Override
        public List<String> missingTopics(Collection<String> expected) {
            queries.add(List.copyOf(expected));
            return expected.stream().filter(topic -> !existing.contains(topic)).toList();
        }
    }

    @Test
    @DisplayName("espera el DLT de cada topico que Accounting consume")
    void expectsTheDeadLetterTopicOfEveryInboundTopic() {
        assertEquals(INBOUND_DLTS, new FakeBrokerCheck(Set.of()).expectedInboundDeadLetterTopics());
    }

    @Test
    @DisplayName("el DLT de Cursos sale del topico configurado, no del nombre fijo")
    void theCoursesDeadLetterTopicFollowsTheConfiguredTopic() {
        MessagingProperties properties = new MessagingProperties();
        properties.setCoursesTopic("courses.events.v2");

        assertEquals(List.of("courses.events.v2.DLT", "challenges.events.DLT", "market.events.DLT"),
                new KafkaTopicCheck(null, properties).expectedInboundDeadLetterTopics());
    }

    @Test
    @DisplayName("si falta el DLT de un topico de entrada, avisa CRITICAL nombrandolo y vuelve a chequear")
    void aMissingInboundDeadLetterTopicIsCritical() {
        FakeBrokerCheck check = new FakeBrokerCheck(Set.of("accounting.events", "accounting.events.DLT",
                "courses.events.DLT", "market.events.DLT"));

        try (LogCapture logs = LogCapture.start(KafkaTopicCheck.class, Level.INFO)) {
            check.checkAccountingTopics();

            List<LogCapture.Line> errors = logs.lines(Level.ERROR);
            assertEquals(1, errors.size(), "un solo aviso: los propios estan todos");
            assertTrue(errors.get(0).message().contains("[challenges.events.DLT]"), errors.get(0).message());
            assertTrue(errors.get(0).message().contains("particion queda trabada"), errors.get(0).message());
        }

        check.checkAccountingTopics();
        assertEquals(2, check.queries.size(), "mientras falte uno, sigue chequeando");
    }

    @Test
    @DisplayName("con todos los topicos, una sola consulta al broker y no vuelve a chequear")
    void withEveryTopicPresentItStopsChecking() {
        List<String> all = new ArrayList<>(List.of("accounting.events", "accounting.events.DLT"));
        all.addAll(INBOUND_DLTS);
        FakeBrokerCheck check = new FakeBrokerCheck(Set.copyOf(all));

        try (LogCapture logs = LogCapture.start(KafkaTopicCheck.class, Level.INFO)) {
            check.checkAccountingTopics();
            check.checkAccountingTopics();

            assertTrue(logs.lines(Level.ERROR).isEmpty());
        }
        assertEquals(1, check.queries.size());
        assertEquals(all, List.copyOf(check.queries.get(0)));
    }
}
