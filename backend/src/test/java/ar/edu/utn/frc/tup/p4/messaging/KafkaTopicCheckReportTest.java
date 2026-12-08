package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.KafkaTopicCheck;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.List;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.kafka.core.KafkaAdmin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Que avisa el chequeo de topicos segun lo que falte, sin broker: la consulta
 * al broker (missingTopics) se reemplaza y se mira solo la decision.
 * KafkaTopicCheckTest prueba esa consulta contra un Kafka real.
 */
class KafkaTopicCheckReportTest {

    private final KafkaTopicCheck check = spy(new KafkaTopicCheck(mock(KafkaAdmin.class), new MessagingProperties()));

    @AfterEach
    void clearInterruptFlag() {
        Thread.interrupted();
    }

    private String firstOutboundTopic() {
        return check.expectedTopics().get(0);
    }

    private String firstInboundDeadLetter() {
        return check.expectedInboundDeadLetterTopics().get(0);
    }

    private List<LogCapture.Line> runCapturing(Level level) {
        try (LogCapture log = LogCapture.start(KafkaTopicCheck.class, level)) {
            check.checkAccountingTopics();
            return log.lines(level);
        }
    }

    @Test
    @DisplayName("Cada topico propio lleva su DLT, y los entrantes solo aportan su DLT")
    void expectsEachOwnTopicWithItsDeadLetterAndOnlyTheInboundDeadLetters() {
        List<String> own = check.expectedTopics();
        assertEquals(0, own.size() % 2, "every topic comes with its .DLT");
        for (int i = 0; i < own.size(); i += 2) {
            assertEquals(own.get(i) + ".DLT", own.get(i + 1));
        }
        assertTrue(check.expectedInboundDeadLetterTopics().stream().allMatch(topic -> topic.endsWith(".DLT")));
    }

    @Test
    @DisplayName("Si falta un topico propio, avisa CRITICAL que el outbox queda trabado y vuelve a revisar")
    void missingOwnTopicIsCriticalAndIsCheckedAgain() throws Exception {
        String missing = firstOutboundTopic();
        doReturn(List.of(missing)).when(check).missingTopics(anyCollection());

        List<LogCapture.Line> errors = runCapturing(Level.ERROR);
        check.checkAccountingTopics();

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).message().contains(missing), errors.get(0).message());
        assertTrue(errors.get(0).message().contains("el outbox queda trabado"), errors.get(0).message());
        verify(check, times(2)).missingTopics(anyCollection());
    }

    @Test
    @DisplayName("Si falta una DLT entrante, el aviso CRITICAL habla de la particion trabada, no del outbox")
    void missingInboundDeadLetterHasItsOwnWarning() throws Exception {
        String missing = firstInboundDeadLetter();
        doReturn(List.of(missing)).when(check).missingTopics(anyCollection());

        List<LogCapture.Line> errors = runCapturing(Level.ERROR);

        assertEquals(1, errors.size());
        assertTrue(errors.get(0).message().contains(missing), errors.get(0).message());
        assertTrue(errors.get(0).message().contains("su particion queda trabada"), errors.get(0).message());
    }

    @Test
    @DisplayName("Si faltan de los dos tipos, deja las dos alertas, cada una con sus topicos")
    void bothKindsMissingLeaveBothWarnings() throws Exception {
        String own = firstOutboundTopic();
        String inbound = firstInboundDeadLetter();
        doReturn(List.of(own, inbound)).when(check).missingTopics(anyCollection());

        List<LogCapture.Line> errors = runCapturing(Level.ERROR);

        assertEquals(2, errors.size());
        assertTrue(errors.get(0).message().contains(own) && !errors.get(0).message().contains(inbound));
        assertTrue(errors.get(1).message().contains(inbound) && !errors.get(1).message().contains(own));
    }

    @Test
    @DisplayName("Con todos los topicos presentes deja de consultar al broker")
    void onceEverythingExistsItStopsAsking() throws Exception {
        doReturn(List.of()).when(check).missingTopics(anyCollection());

        check.checkAccountingTopics();
        check.checkAccountingTopics();
        check.checkAccountingTopics();

        verify(check, times(1)).missingTopics(anyCollection());
    }

    @Test
    @DisplayName("Un broker que no responde a tiempo deja un WARN y se reintenta en la proxima corrida")
    void brokerTimeoutIsAWarningAndIsRetried() throws Exception {
        doThrow(new TimeoutException("El broker no respondio a tiempo")).doReturn(List.of())
                .when(check).missingTopics(anyCollection());

        List<LogCapture.Line> warnings = runCapturing(Level.WARN);
        check.checkAccountingTopics();

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("se reintenta"), warnings.get(0).message());
        verify(check, times(2)).missingTopics(anyCollection());
    }

    @Test
    @DisplayName("Una interrupcion no lanza y deja marcado el hilo del scheduler")
    void interruptionRestoresTheFlag() throws Exception {
        doThrow(new InterruptedException("shutdown")).when(check).missingTopics(anyCollection());

        assertDoesNotThrow(check::checkAccountingTopics);

        assertTrue(Thread.currentThread().isInterrupted());
    }
}
