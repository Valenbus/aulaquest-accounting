package ar.edu.utn.frc.tup.p4.configs;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

// SCALE-04 (#528): una lectura de docentes o ADMIN rechazada no escribio nada y
// el cliente reintenta, asi que solo la ve esta cuenta. Un aumento sostenido de
// busy pide subir app.analytics.max-concurrent (con el pool, ver
// ConnectionLimitsConfigTest); uno de timeout, revisar la consulta o su indice.
/** Teacher and admin reads that got a 503 instead of an answer (SCALE-04). */
@Component
@RequiredArgsConstructor
public class AnalyticReadMetrics {

    /** One read rejected, by why. */
    public static final String REJECTED = "accounting.analytics.rejected";

    /** Why a read was rejected. */
    public enum Reason {
        /**
         * app.analytics.max-concurrent reads were running for the whole permit
         * wait.
         */
        BUSY,
        /** One of its queries ran past app.analytics.query-timeout. */
        TIMEOUT
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /** Creates the zero-valued series before the first rejection. */
    @PostConstruct
    public void initializeMeters() {
        for (Reason reason : Reason.values()) {
            counter(reason);
        }
    }

    /**
     * Counts one rejected read.
     * @param reason why it was rejected
     */
    public void countRejection(Reason reason) {
        counter(reason).increment();
    }

    private Counter counter(Reason reason) {
        return Counter.builder(REJECTED)
                .description("Teacher and admin reads answered with a 503, by reason")
                .tag("reason", reason.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
