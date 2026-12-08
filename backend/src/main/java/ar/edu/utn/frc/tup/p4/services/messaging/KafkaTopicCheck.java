package ar.edu.utn.frc.tup.p4.services.messaging;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.ListTopicsOptions;
import org.apache.kafka.common.KafkaException;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// El bus de T11 no crea topicos solos. Si falta uno, el productor espera la
// metadata hasta agotar el timeout, el relay lo toma como transporte caido y
// corta cada corrida en la primera fila: todo el outbox queda trabado con un
// WARN generico. Este chequeo nombra los topicos que faltan.
/**
 * Avisa con log CRITICAL si al broker le falta algun topico de AccountingTopic
 * o su Dead Letter Topic, o el Dead Letter Topic de algun topico de entrada.
 * Nunca frena el arranque ni el relay: solo informa, hasta que esten todos.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KafkaTopicCheck {

    /** Espera extra del get() sobre el timeout propio de la consulta. */
    private static final long GET_MARGIN_MILLIS = 2000L;

    /** Configuracion de conexion al broker, la misma que usa el productor. */
    private final KafkaAdmin kafkaAdmin;

    /** Timeout de la consulta al broker y sufijo del DLT. */
    private final MessagingProperties properties;

    /** Deja de consultar una vez que estan todos los topicos. */
    private final AtomicBoolean allTopicsPresent = new AtomicBoolean();

    /**
     * Corre apenas levanta el scheduler y repite hasta encontrar todos los
     * topicos. Si el broker no responde, avisa y reintenta en la proxima vuelta.
     */
    @Scheduled(fixedDelayString = "${accounting.messaging.topic-check-fixed-delay:60000}")
    public void checkAccountingTopics() {
        if (allTopicsPresent.get()) {
            return;
        }
        try {
            List<String> inboundDlts = expectedInboundDeadLetterTopics();
            List<String> allMissing = missingTopics(
                    Stream.concat(expectedTopics().stream(), inboundDlts.stream()).toList());
            List<String> missing = allMissing.stream().filter(topic -> !inboundDlts.contains(topic)).toList();
            List<String> missingInboundDlts = allMissing.stream().filter(inboundDlts::contains).toList();
            if (missing.isEmpty() && missingInboundDlts.isEmpty()) {
                allTopicsPresent.set(true);
                log.info("Todos los topicos de Accounting existen en el broker");
            }
            if (!missing.isEmpty()) {
                log.error("CRITICAL: faltan en el broker los topicos {}; el relay no puede publicar "
                        + "y el outbox queda trabado hasta que existan", missing);
            }
            if (!missingInboundDlts.isEmpty()) {
                log.error("CRITICAL: faltan en el broker los topicos {}; un mensaje que no se pueda "
                        + "procesar no tiene adonde ir y su particion queda trabada hasta que existan",
                        missingInboundDlts);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | KafkaException e) {
            log.warn("No se pudo verificar los topicos de Accounting en el broker; se reintenta: {}",
                    e.toString());
        }
    }

    /**
     * Topicos que Tema 11 tiene que haber creado para Accounting. El DLT
     * tambien: sin el, un mensaje fallido no tiene adonde ir.
     * @return cada topico propio seguido de su Dead Letter Topic
     */
    public List<String> expectedTopics() {
        return Arrays.stream(AccountingTopic.values())
                .map(AccountingTopic::topicName)
                .flatMap(topic -> Stream.of(topic, topic + properties.getDeadLetterSuffix()))
                .toList();
    }

    /**
     * Dead Letter Topics de los topicos que Accounting consume (el de Cursos, del
     * topico configurado). El manejador de errores manda cada mensaje fallido a su
     * topico + sufijo; si ese DLT falta, el envio falla, el mensaje se vuelve a
     * leer y la particion no avanza: por eso se verifican igual que los propios.
     * @return el Dead Letter Topic de cada topico de entrada
     */
    public List<String> expectedInboundDeadLetterTopics() {
        return Arrays.stream(InboundTopic.values())
                .map(topic -> inboundTopicName(topic) + properties.getDeadLetterSuffix())
                .toList();
    }

    private String inboundTopicName(InboundTopic topic) {
        return topic == InboundTopic.COURSES_EVENTS ? properties.getCoursesTopic() : topic.topicName();
    }

    /**
     * Devuelve, en el orden recibido, los topicos que no existen en el broker.
     * @param expected topicos que tienen que existir
     * @return los que faltan; vacia si estan todos
     * @throws ExecutionException si el broker rechaza la consulta
     * @throws InterruptedException si se interrumpe la espera
     * @throws TimeoutException si el broker no responde a tiempo
     */
    public List<String> missingTopics(Collection<String> expected)
            throws ExecutionException, InterruptedException, TimeoutException {
        long timeoutMillis = TimeUnit.SECONDS.toMillis(properties.getPublishTimeoutSeconds());
        // La consulta lleva su propio timeout: close() espera las consultas
        // pendientes, y sin el timeout un broker caido frenaria al scheduler.
        // El get() espera un poco mas, asi el vencimiento siempre llega por la
        // consulta y se informa igual, como TimeoutException.
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            Set<String> existing = admin.listTopics(new ListTopicsOptions().timeoutMs((int) timeoutMillis))
                    .names().get(timeoutMillis + GET_MARGIN_MILLIS, TimeUnit.MILLISECONDS);
            return expected.stream().filter(topic -> !existing.contains(topic)).toList();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof org.apache.kafka.common.errors.TimeoutException) {
                TimeoutException timeout = new TimeoutException("El broker no respondio a tiempo");
                timeout.initCause(e);
                throw timeout;
            }
            throw e;
        }
    }
}
