package ar.edu.utn.frc.tup.p4.services.messaging;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * Parametros de los jobs de mensajeria.
 * Las dos cadencias se leen ademas como placeholder en las anotaciones
 * Scheduled, que no pueden inyectar este bean. Un valor fuera de rango
 * frena el arranque: es mejor que un relay que no publica o un listener que
 * manda todo al DLT sin reintentar, sin que nadie lo note.
 */
@Getter
@Setter
@NoArgsConstructor
@Component
@Validated
@ConfigurationProperties(prefix = "accounting.messaging")
public class MessagingProperties {

    /** Filas por corrida del relay si nadie configura otra cosa. */
    private static final int DEFAULT_BATCH_SIZE = 100;

    // #440: una compra directa de Mercado encadena tres saltos y cada uno
    // espera una corrida. La consulta de pendientes tiene indice
    // (idx_outbox_events_published_id): correr cada 250 ms sale barato.
    /**
     * Milisegundos entre corridas del relay si nadie configura otra cosa.
     * Un flujo encadenado espera una corrida por cada evento que publica.
     * Igual al default del placeholder de OutboxRelay, que es el que rige.
     */
    private static final long DEFAULT_FIXED_DELAY = 250L;

    /** Un minuto entre chequeos de topicos. */
    private static final long DEFAULT_TOPIC_CHECK_DELAY = 60_000L;

    /** Dias de retencion del outbox si nadie configura otra cosa. */
    private static final int DEFAULT_RETENTION_DAYS = 7;

    // Tandas cortas: cada una toma y suelta sus locks rapido (B19). Mismo orden
    // que la retencion de auditoria (app.audit.retention.batch-size).
    /** Filas por tanda de la limpieza del outbox si nadie configura otra cosa. */
    private static final int DEFAULT_CLEANUP_BATCH_SIZE = 1000;

    /** Segundos de espera de la confirmacion del broker por defecto. */
    private static final int DEFAULT_PUBLISH_TIMEOUT_SECONDS = 10;

    /** Intentos de un consumidor antes del DLT, contando el primero. */
    private static final long DEFAULT_RETRY_ATTEMPTS = 3L;

    /** Milisegundos entre reintentos: 2000, como pide contratos-kafka v9. */
    private static final long DEFAULT_RETRY_BACKOFF_MILLIS = 2000L;

    /** Primera espera ante una dependencia caida, en milisegundos. */
    private static final long DEFAULT_DEPENDENCY_RETRY_INITIAL_MILLIS = 2000L;

    /** Cuanto crece cada espera respecto de la anterior. */
    private static final double DEFAULT_DEPENDENCY_RETRY_MULTIPLIER = 2.0;

    /** Espera maxima entre dos reintentos ante una dependencia caida. */
    private static final long DEFAULT_DEPENDENCY_RETRY_MAX_INTERVAL_MILLIS = 30_000L;

    /** Tope configurable de la espera entre dos reintentos: dos minutos. */
    private static final long MAX_DEPENDENCY_RETRY_INTERVAL_MILLIS = 120_000L;

    /** Tope de espera acumulada ante una dependencia caida: un minuto. */
    private static final long DEFAULT_DEPENDENCY_RETRY_MAX_ELAPSED_MILLIS = 60_000L;

    /** Treinta segundos entre lecturas del backlog del outbox. */
    private static final long DEFAULT_METRICS_REFRESH_DELAY = 30_000L;

    /** Minutos que puede esperar una fila antes de que el outbox quede DELAYED. */
    private static final long DEFAULT_OUTBOX_HEALTH_MAX_PENDING_MINUTES = 5L;

    /**
     * Hilos del listener comun. Igual al default del placeholder de
     * InboundEventsListener.
     */
    private static final int DEFAULT_INBOUND_CONCURRENCY = 3;

    /**
     * Hilos del listener de challenges.events. Igual al default del
     * placeholder de ChallengeEventsListener.
     */
    private static final int DEFAULT_CHALLENGES_CONCURRENCY = 3;

    /**
     * Hilos del listener de market.events. Igual al default del placeholder
     * de InboundEventsListener.onMarketMessage.
     */
    private static final int DEFAULT_MARKET_CONCURRENCY = 3;

    /** Un hilo en courses.events hasta que entre COIN-01 (review de #595). */
    private static final int DEFAULT_COURSES_CONCURRENCY = 1;

    /** Mensajes por lectura de cada listener que no fija el suyo. */
    private static final int DEFAULT_MAX_POLL_RECORDS = 10;

    /**
     * Mensajes por lectura de courses.events. Igual al default del
     * placeholder de CoursesEventsListener.
     */
    private static final int DEFAULT_COURSES_MAX_POLL_RECORDS = 10;

    /** Cantidad maxima de filas que el relay toma por corrida. */
    @Min(1)
    private int relayBatchSize = DEFAULT_BATCH_SIZE;

    /** Milisegundos entre el fin de una corrida del relay y la siguiente. */
    private long relayFixedDelay = DEFAULT_FIXED_DELAY;

    /** Milisegundos entre chequeos de topicos, mientras falte alguno. */
    private long topicCheckFixedDelay = DEFAULT_TOPIC_CHECK_DELAY;

    /** Dias que se conservan las filas ya publicadas antes de borrarlas. */
    private int cleanupRetentionDays = DEFAULT_RETENTION_DAYS;

    /** Cadencia del job de limpieza, en formato cron de Spring. */
    private String cleanupCron = "0 0 3 * * *";

    /** Filas que borra la limpieza por tanda, cada una en su propia transaccion. */
    @Min(1)
    private int cleanupBatchSize = DEFAULT_CLEANUP_BATCH_SIZE;

    /** Segundos que el relay espera la confirmacion del broker. */
    @Min(1)
    private int publishTimeoutSeconds = DEFAULT_PUBLISH_TIMEOUT_SECONDS;

    /**
     * Intentos totales de un consumidor antes de mandar el mensaje al DLT.
     * Con 1 no hay reintentos, tampoco la espera ante una dependencia caida.
     */
    @Min(1)
    private long retryMaxAttempts = DEFAULT_RETRY_ATTEMPTS;

    /** Milisegundos de espera fija entre reintentos de un consumidor. */
    private long retryBackoffMillis = DEFAULT_RETRY_BACKOFF_MILLIS;

    /**
     * Primera espera, en milisegundos, cuando falla una dependencia que
     * vuelve sola (Cursos sin responder). Reemplaza a la espera fija para
     * esas fallas: ver ConsumerRetryPolicy.
     */
    @Min(1)
    private long dependencyRetryInitialMillis = DEFAULT_DEPENDENCY_RETRY_INITIAL_MILLIS;

    /** Factor de crecimiento de la espera ante una dependencia caida. */
    @DecimalMin("1.0")
    private double dependencyRetryMultiplier = DEFAULT_DEPENDENCY_RETRY_MULTIPLIER;

    /**
     * Espera maxima entre dos reintentos ante una dependencia caida, en ms.
     * Cada reintento es una lectura nueva: solo una espera cuenta contra
     * max.poll.interval.ms (300 s), por eso el tope es de 120 s.
     */
    @Min(1)
    @Max(MAX_DEPENDENCY_RETRY_INTERVAL_MILLIS)
    private long dependencyRetryMaxIntervalMillis = DEFAULT_DEPENDENCY_RETRY_MAX_INTERVAL_MILLIS;

    /**
     * Espera acumulada maxima ante una dependencia caida, en ms, antes del
     * DLT: suma solo las esperas, no lo que dura cada intento. Frena las
     * particiones del container, por eso no se sube de un minuto.
     */
    @Min(1)
    private long dependencyRetryMaxElapsedMillis = DEFAULT_DEPENDENCY_RETRY_MAX_ELAPSED_MILLIS;

    /**
     * Milisegundos entre lecturas del backlog del outbox. Lo usa el Scheduled
     * de OutboxBacklogMetricsJob como placeholder, y el health para saber
     * cuando una lectura ya es vieja.
     */
    @Min(1)
    private long metricsRefreshFixedDelay = DEFAULT_METRICS_REFRESH_DELAY;

    /**
     * Cuanto puede esperar la fila sin publicar mas vieja antes de que el
     * health del outbox informe DELAYED. Cinco minutos son cientos de
     * corridas del relay: no es una demora normal.
     */
    @NotNull
    @DurationMin(seconds = 1)
    private Duration outboxHealthMaxPendingAge = Duration.ofMinutes(DEFAULT_OUTBOX_HEALTH_MAX_PENDING_MINUTES);

    /**
     * Hilos del listener de accounting.events. No todos
     * los productores usan la clave studentId:courseId, asi que una misma
     * cuenta puede correr en paralelo: la consistencia la dan su lock y la
     * idempotencia por event_id. Mas hilos que particiones quedan ociosos y
     * cada hilo ocupa una conexion del pool.
     */
    @Min(1)
    private int inboundConcurrency = DEFAULT_INBOUND_CONCURRENCY;

    /**
     * Hilos del listener de market.events, aparte del de accounting.events
     * (MSG-02): la compra de vidas espera a Cursos por PAR-12 y, en el mismo
     * container, frenaba a los comandos de hold que caian en su hilo. Tres,
     * uno por particion (#589): una compra de vidas que espera a Cursos frena
     * solo su particion. Cada hilo ocupa una conexion mientras procesa.
     */
    @Min(1)
    private int marketConcurrency = DEFAULT_MARKET_CONCURRENCY;

    /**
     * Hilos del listener de challenges.events, aparte del comun para que la
     * espera a Cursos por PAR-12 no frene a los comandos de Mercado (#440).
     * Cada hilo ocupa una conexion del pool mientras procesa: con los del
     * listener comun, market.events y courses.events, 10 de las 30 por
     * defecto.
     */
    @Min(1)
    private int challengesConcurrency = DEFAULT_CHALLENGES_CONCURRENCY;

    /**
     * Hilos del listener de courses.events (#510, SCALE-01). Queda en 1
     * hasta que entre COIN-01 (review de #595): Cursos usa enrollmentId
     * como key, y con mas hilos una rematriculacion corre a la par de la
     * baja anterior. El PAR-12 se pide antes de la transaccion, sin
     * conexion tomada; las altas de una cohorte se ordenan con el lock de
     * su fila de control.
     */
    @Min(1)
    private int coursesConcurrency = DEFAULT_COURSES_CONCURRENCY;

    /**
     * Mensajes por lectura de un listener que no fija el suyo. El lote tiene
     * que terminar antes de max.poll.interval.ms (300 s) o se reprocesa. El
     * listener de challenges.events y la compra de vidas de market.events
     * llaman a Cursos por PAR-12: con Cursos lento, hasta 14 s por mensaje
     * (token y consulta, 2 s + 5 s cada una), 140 s con 10.
     */
    @Min(1)
    private int maxPollRecords = DEFAULT_MAX_POLL_RECORDS;

    /**
     * Mensajes por lectura de courses.events. Cada alta espera a Cursos por
     * PAR-12 (hasta 14 s con el token, el mismo calculo), y se ajusta aparte
     * del resto. Lo usa la anotacion KafkaListener como placeholder.
     */
    @Min(1)
    private int coursesMaxPollRecords = DEFAULT_COURSES_MAX_POLL_RECORDS;

    /**
     * Grupo de consumidores de todo Accounting, con el formato
     * tema-XX-service-group de contratos-kafka v9. Vive aca y no en
     * spring.kafka porque el application.properties de test lo taparia.
     */
    @NotBlank
    private String consumerGroupId = "tema-08-accounting-service-group";

    /**
     * Campo producer de todo lo que publica Accounting, con el formato
     * tema-XX-service-name de contratos-kafka v9. No sale de
     * spring.application.name: ese es el nombre de Eureka, no el del bus.
     */
    @NotBlank
    private String producer = "tema-08-accounting-service";

    /** Sufijo del Dead Letter Topic de cada topico de entrada. */
    private String deadLetterSuffix = ".DLT";

    /**
     * Topico de Cursos que lee CoursesEventsListener (COURSES_EVENTS_TOPIC).
     * KafkaTopicCheck deriva de aca su DLT, asi verifica el mismo que se usa.
     */
    @NotBlank
    private String coursesTopic = InboundTopic.COURSES_EVENTS.topicName();
}
