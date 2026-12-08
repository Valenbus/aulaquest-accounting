package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.messaging.ConsumerRetryPolicy;
import ar.edu.utn.frc.tup.p4.services.messaging.DeadLetterMetricsRecoverer;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.MalformedInboundFailures;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.SslConfigs;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.Serializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.kafka.autoconfigure.SslBundleSslEngineFactory;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.kafka.config.ContainerCustomizer;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;

/**
 * Formato de cable y politica de errores de la mensajeria del servicio.
 * El formato del mensaje se define aca y no en application.properties a
 * proposito: es el contrato que ven los otros microservicios, y el
 * application.properties de test tapa al de main, asi que un test podria
 * pasar con una serializacion distinta de la que corre en produccion.
 */
@Configuration
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: one @param per bean argument
public class KafkaMessagingConfig {

    /**
     * Productor del relay: clave y valor String, sin headers de tipo, como
     * pide contratos-kafka v3. El sobre llega armado desde KafkaEventPublisher.
     * @param kafkaProperties configuracion spring.kafka.* del entorno
     * @param properties timeout de publicacion del relay
     * @param connectionDetails servidores, protocolo y SSL bundle que resuelve Spring Boot
     * @param customizers los de Spring Boot, entre ellos el de las metricas de Micrometer
     * @return la fabrica de productores del servicio
     */
    @Bean
    @Primary
    public ProducerFactory<String, String> accountingProducerFactory(
            KafkaProperties kafkaProperties, MessagingProperties properties,
            ObjectProvider<KafkaConnectionDetails> connectionDetails,
            ObjectProvider<DefaultKafkaProducerFactoryCustomizer> customizers) {
        return customized(new DefaultKafkaProducerFactory<>(
                producerConfig(kafkaProperties, connectionDetails.getIfAvailable(), properties),
                new StringSerializer(), new StringSerializer()), customizers);
    }

    // Boot solo aplica sus customizers a la fabrica que arma el: estas se arman
    // aca, asi que se aplican a mano (sin eso no hay metricas del productor).
    private static <V> DefaultKafkaProducerFactory<String, V> customized(
            DefaultKafkaProducerFactory<String, V> factory,
            ObjectProvider<DefaultKafkaProducerFactoryCustomizer> customizers) {
        customizers.orderedStream().forEach(customizer -> customizer.customize(factory));
        return factory;
    }

    // El DLT republica el valor tal como llego: String si lo leyo el
    // StringDeserializer, byte[] si nunca se pudo deserializar. En ningun caso
    // se vuelve a serializar, asi el DLT guarda los bytes originales.
    /**
     * Productor exclusivo del DLT: republica sin re-serializar.
     * @param kafkaProperties configuracion spring.kafka.* del entorno
     * @param properties timeout de publicacion
     * @param connectionDetails servidores, protocolo y SSL bundle que resuelve Spring Boot
     * @param customizers los de Spring Boot, entre ellos el de las metricas de Micrometer
     * @return la fabrica de productores que usa el DLT
     */
    @Bean
    public ProducerFactory<String, Object> deadLetterProducerFactory(
            KafkaProperties kafkaProperties, MessagingProperties properties,
            ObjectProvider<KafkaConnectionDetails> connectionDetails,
            ObjectProvider<DefaultKafkaProducerFactoryCustomizer> customizers) {
        Map<Class<?>, Serializer<?>> byType = new LinkedHashMap<>();
        byType.put(String.class, new StringSerializer());
        byType.put(byte[].class, new ByteArraySerializer());
        return customized(new DefaultKafkaProducerFactory<>(
                producerConfig(kafkaProperties, connectionDetails.getIfAvailable(), properties),
                new StringSerializer(), new DelegatingByTypeSerializer(byType, true)), customizers);
    }

    /**
     * Parte de spring.kafka.* (SASL, SSL, client.id, como los consumidores) y
     * fija lo que es del contrato: acks=all e idempotencia. Los tres plazos van
     * al timeout del relay (MSG-03): con delivery.timeout.ms en 120 s, una fila
     * que el relay dejo de esperar seguia en el buffer y salia otra vez en cada
     * corrida. Asi, cuando el relay deja de esperar, el productor ya la descarto.
     * linger.ms en 0: Kafka exige delivery &gt;= linger + request.
     * @param kafkaProperties configuracion spring.kafka.* del entorno
     * @param connectionDetails los de Spring Boot, o null si no hay
     * @param properties timeout de publicacion
     * @return la configuracion comun de los productores del servicio
     */
    static Map<String, Object> producerConfig(KafkaProperties kafkaProperties,
                                              KafkaConnectionDetails connectionDetails,
                                              MessagingProperties properties) {
        Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
        applyConnectionDetails(config, connectionDetails);
        int timeoutMillis = Math.toIntExact(TimeUnit.SECONDS.toMillis(properties.getPublishTimeoutSeconds()));
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, Boolean.TRUE);
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, (long) timeoutMillis);
        config.put(ProducerConfig.LINGER_MS_CONFIG, 0);
        config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, timeoutMillis);
        config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, timeoutMillis);
        return config;
    }

    // Revision de #540: en Spring Boot 4 el SSL bundle (spring.kafka.ssl.bundle),
    // el protocolo y los servidores no salen de buildProducerProperties sino de
    // KafkaConnectionDetails, que aplica la fabrica que arma Boot. Estas fabricas
    // las arma Accounting, asi que se aplican igual que en Boot: sin esto, con un
    // bundle, el relay y el DLT salian sin truststore y no conectaban.
    private static void applyConnectionDetails(Map<String, Object> config, KafkaConnectionDetails details) {
        if (details == null) {
            return;
        }
        KafkaConnectionDetails.Configuration producer = details.getProducer();
        config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, producer.getBootstrapServers());
        if (producer.getSecurityProtocol() != null) {
            config.put(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG, producer.getSecurityProtocol());
        }
        SslBundle bundle = producer.getSslBundle();
        if (bundle != null) {
            config.put(SslConfigs.SSL_ENGINE_FACTORY_CLASS_CONFIG, SslBundleSslEngineFactory.class);
            config.put(SslBundle.class.getName(), bundle);
        }
    }

    /**
     * Copia del mapper comun, asi lo que se le agregue al del servicio llega
     * tambien a los mensajes, sin tocar el que usa REST.
     * @param objectMapper mapper comun del servicio
     * @return el mapper con el que se serializa el sobre
     */
    public static ObjectMapper envelopeObjectMapper(ObjectMapper objectMapper) {
        // El timestamp del sobre viaja como fecha ISO, no como numero epoch.
        // Por defecto Jackson serializa OffsetDateTime como epoch y los
        // consumidores lo parsearian mal: el PDF especifica 2026-09-19T20:22:00Z.
        return objectMapper.copy()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * Plantilla que usa el relay para publicar.
     * @param producerFactory fabrica de productores del servicio
     * @return la plantilla de Kafka del servicio
     */
    @Bean
    public KafkaTemplate<String, String> kafkaTemplate(ProducerFactory<String, String> producerFactory) {
        return new KafkaTemplate<>(producerFactory);
    }

    /**
     * Consumo comun de los listeners: grupo del servicio, earliest, texto plano,
     * offset por lectura, mensajes por lectura y la traza del header
     * traceparent en el MDC. En codigo: el properties de test tapa al de main.
     * @param properties grupo de consumidores y mensajes por lectura del servicio
     * @return el ajuste que Spring Boot aplica a cada contenedor de listener
     */
    @Bean
    public ContainerCustomizer<Object, Object, ConcurrentMessageListenerContainer<Object, Object>>
            sharedConsumerSettings(MessagingProperties properties) {
        return container -> {
            ContainerProperties containerProperties = container.getContainerProperties();
            if (containerProperties.getGroupId() == null) {
                containerProperties.setGroupId(properties.getConsumerGroupId());
            }
            // SCALE-05: un commit de offsets por lectura, no uno por mensaje. Sale
            // despues de procesar el lote entero, asi que sigue siendo posterior al
            // commit de cada transaccion local; ante una falla, el manejador de
            // errores confirma los anteriores al que fallo. Si el servicio se cae a
            // mitad de lote, lo ya procesado vuelve y lo descarta la idempotencia.
            containerProperties.setAckMode(ContainerProperties.AckMode.BATCH);
            Properties consumer = containerProperties.getKafkaConsumerProperties();
            consumer.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, Boolean.FALSE.toString());
            consumer.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            consumer.setProperty(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            consumer.setProperty(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                    StringDeserializer.class.getName());
            // Un listener que fija el suyo en la anotacion (courses.events) lo conserva.
            consumer.putIfAbsent(ConsumerConfig.MAX_POLL_RECORDS_CONFIG,
                    String.valueOf(properties.getMaxPollRecords()));
            container.setRecordInterceptor(new KafkaTraceRecordInterceptor());
        };
    }

    /**
     * Reintenta unas veces y despues lo manda a topico.DLT, sin bloquear.
     * @param deadLetterProducerFactory productor que republica al DLT
     * @param properties intentos, backoff y sufijo del DLT
     * @param metrics cuenta cada mensaje que termina en el DLT
     * @param auditLogger audita cada mensaje que termina en el DLT
     * @param dispatcher avisa al handler cuando se agotan los reintentos
     * @return el manejador de errores que heredan todos los listeners
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(
            @Qualifier("deadLetterProducerFactory") ProducerFactory<String, Object> deadLetterProducerFactory,
            MessagingProperties properties, MessagingMetrics metrics, AuditLogger auditLogger,
            ObjectProvider<InboundEventDispatcher> dispatcher) {
        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(
                new KafkaTemplate<>(deadLetterProducerFactory),
                (record, exception) -> new TopicPartition(
                        record.topic() + properties.getDeadLetterSuffix(), -1));
        DefaultErrorHandler handler = new DefaultErrorHandler(new DeadLetterMetricsRecoverer(recoverer, metrics,
                auditLogger, (record, cause) -> dispatcher.ifAvailable(d -> d.onRetriesExhausted(record, cause))),
                ConsumerRetryPolicy.backOffFor(properties, null));
        // Una dependencia que no responde espera mas (exponencial, con tope);
        // el resto, la espera fija de siempre.
        handler.setBackOffFunction((record, failure) -> ConsumerRetryPolicy.backOffFor(properties, failure));
        // Un mensaje mal formado no se arregla reintentando: va directo al DLT.
        // La lista incluye las excepciones de validacion de cada listener.
        handler.addNotRetryableExceptions(MalformedInboundFailures.types());
        // Un rechazo definitivo tampoco: lo lanza solo quien sabe que lo es, en su
        // propio listener (o el despacho, con HandlerDisabledException), para no
        // cortar los reintentos de otro topico.
        handler.addNotRetryableExceptions(RejectedInboundEventException.class);
        return handler;
    }
}
