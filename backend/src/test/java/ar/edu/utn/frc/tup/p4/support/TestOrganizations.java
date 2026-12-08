package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import org.apache.kafka.clients.producer.ProducerRecord;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadFactory;

/**
 * Organizations used by tests to prove that accounts do not cross organization scopes.
 */
public final class TestOrganizations {

    /** Test organization used by fixtures and request headers. */
    public static final String TEST_ORGANIZATION_ID = "11111111-1111-4111-8111-111111111111";

    /** A second test organization. */
    public static final String OTHER = "7b1f9a2c-3d4e-4f50-8a6b-9c0d1e2f3a4b";

    /** Threads for test pools, each running inside the test organization. */
    public static final ThreadFactory TEST_ORGANIZATION_THREADS = task -> new Thread(inTestOrganization(task));

    private TestOrganizations() {
    }

    /**
     * A task that runs inside the test organization, for a thread a test creates.
     * @param task what the thread runs
     * @return the same task, inside the test organization
     */
    public static Runnable inTestOrganization(Runnable task) {
        return () -> {
            try (OrganizationContext.Scope ignored = OrganizationContext.open(TEST_ORGANIZATION_ID)) {
                task.run();
            }
        };
    }

    /**
     * Runs work inside the test organization on the current thread.
     * @param work what the thread does
     * @param <T> its result
     * @return the result of the work
     * @throws Exception whatever the work throws
     */
    public static <T> T inTestOrganization(Callable<T> work) throws Exception {
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TEST_ORGANIZATION_ID)) {
            return work.call();
        }
    }

    /**
     * A Kafka record of the test organization, with the {@code organization_id} header that the listeners require.
     * @param topic the topic
     * @param key the message key
     * @param value the message
     * @return the record, with the header of the test organization
     */
    public static ProducerRecord<String, String> kafkaRecord(String topic, String key, String value) {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, value);
        record.headers().add(OrganizationContext.KAFKA_HEADER, TEST_ORGANIZATION_ID.getBytes(StandardCharsets.UTF_8));
        return record;
    }
}
