package ar.edu.utn.frc.tup.p4.configs;

import java.nio.charset.StandardCharsets;
import lombok.NoArgsConstructor;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.springframework.kafka.listener.RecordInterceptor;

// Va en todos los contenedores (KafkaMessagingConfig), asi cubre el despacho
// comun y los listeners propios sin tocarlos. Spring Kafka (4.0.0) llama al
// manejador de errores antes de afterRecord, asi que el recoverer del DLT corre
// con esta traza todavia abierta.
/**
 * Continua en el consumo la traza del header traceparent: la pone en el MDC
 * antes del listener y la saca despues. Un header ausente o que no es W3C no
 * cambia nada, porque el contrato lo define como opcional.
 */
@NoArgsConstructor
public final class KafkaTraceRecordInterceptor implements RecordInterceptor<Object, Object> {

    /** Traza abierta en cada hilo consumidor, hasta que termina su mensaje. */
    private final ThreadLocal<TraceContext.Scope> openScopes = new ThreadLocal<>();

    /**
     * Lee el traceparent de un mensaje.
     * @param record mensaje tal como llego
     * @return el valor del ultimo header traceparent, o null si no vino
     */
    public static String traceparentOf(ConsumerRecord<?, ?> record) {
        Header header = record.headers().lastHeader(TraceContext.HEADER);
        return header == null || header.value() == null
                ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    /**
     * Abre la traza del mensaje antes de entregarlo al listener.
     * @param record mensaje recibido
     * @param consumer consumidor de Kafka
     * @return el mismo mensaje, sin cambios
     */
    @Override
    public ConsumerRecord<Object, Object> intercept(ConsumerRecord<Object, Object> record,
                                                    Consumer<Object, Object> consumer) {
        closeOpenScope();
        openScopes.set(TraceContext.open(traceparentOf(record)));
        return record;
    }

    /**
     * Saca la traza del MDC al terminar el mensaje, haya salido bien o no.
     * @param record mensaje procesado
     * @param consumer consumidor de Kafka
     */
    @Override
    public void afterRecord(ConsumerRecord<Object, Object> record, Consumer<Object, Object> consumer) {
        closeOpenScope();
    }

    /**
     * Saca cualquier traza que haya quedado cuando el hilo deja de consumir.
     * @param consumer consumidor de Kafka
     */
    @Override
    public void clearThreadState(Consumer<?, ?> consumer) {
        closeOpenScope();
    }

    // El alcance se abre en intercept y se cierra aca: cruza dos llamadas.
    @SuppressWarnings("PMD.CloseResource")
    private void closeOpenScope() {
        TraceContext.Scope scope = openScopes.get();
        if (scope != null) {
            openScopes.remove();
            scope.close();
        }
    }
}
