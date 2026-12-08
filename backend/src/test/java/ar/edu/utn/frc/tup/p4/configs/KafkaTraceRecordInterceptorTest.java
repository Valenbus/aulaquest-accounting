package ar.edu.utn.frc.tup.p4.configs;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** The consumer continues the trace of the traceparent header and never leaks it to the next message. */
class KafkaTraceRecordInterceptorTest {

    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    private final KafkaTraceRecordInterceptor interceptor = new KafkaTraceRecordInterceptor();

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private static ConsumerRecord<Object, Object> record(String... traceparents) {
        ConsumerRecord<Object, Object> record = new ConsumerRecord<>("accounting.events", 0, 0L, "stu:crs", "{}");
        for (String traceparent : traceparents) {
            record.headers().add(TraceContext.HEADER, traceparent.getBytes(StandardCharsets.UTF_8));
        }
        return record;
    }

    @Test
    @DisplayName("El listener ve la traza del header, y al terminar el mensaje sale del MDC")
    void theListenerSeesTheTraceUntilTheMessageEnds() {
        ConsumerRecord<Object, Object> record = record(TRACEPARENT);

        assertSame(record, interceptor.intercept(record, null), "el mensaje pasa sin cambios");
        assertEquals(TRACE_ID, MDC.get("traceId"));

        interceptor.afterRecord(record, null);
        assertNull(MDC.get("traceId"));
        assertNull(MDC.get("traceparent"));
    }

    @Test
    @DisplayName("Sin header, o con uno que no es W3C, el mensaje se procesa igual y sin traza")
    void aMissingOrInvalidHeaderLeavesNoTrace() {
        for (ConsumerRecord<Object, Object> record : List.of(record(), record("no-es-una-traza"))) {
            interceptor.intercept(record, null);
            assertNull(MDC.get("traceId"));
            interceptor.afterRecord(record, null);
        }
    }

    @Test
    @DisplayName("Si llegan dos headers traceparent, vale el ultimo")
    void theLastHeaderWins() {
        String other = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

        assertEquals(other, KafkaTraceRecordInterceptor.traceparentOf(record(TRACEPARENT, other)));
        assertNull(KafkaTraceRecordInterceptor.traceparentOf(record()));
    }

    @Test
    @DisplayName("Una traza que quedo abierta no pasa al mensaje siguiente ni sobrevive al hilo")
    void aLeftoverTraceNeverReachesTheNextMessage() {
        interceptor.intercept(record(TRACEPARENT), null);

        interceptor.intercept(record(), null);
        assertNull(MDC.get("traceId"), "el mensaje sin traza no hereda la del anterior");

        interceptor.intercept(record(TRACEPARENT), null);
        interceptor.clearThreadState(null);
        assertNull(MDC.get("traceId"));
    }
}
