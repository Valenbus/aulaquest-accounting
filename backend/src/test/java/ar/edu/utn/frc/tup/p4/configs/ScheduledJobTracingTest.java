package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every run of a @Scheduled method gets its own span, and with it traceId and
 * spanId in the MDC, without code in the job. Runs a small application of its
 * own so the real jobs of Accounting are not started.
 */
class ScheduledJobTracingTest {

    @Test
    void everyRunOfAScheduledJobHasItsOwnTrace() throws Exception {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(JobApplication.class)
                .web(WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "management.tracing.sampling.probability=1.0")
                .run()) {
            ProbeJob job = context.getBean(ProbeJob.class);

            assertTrue(job.twoRuns.await(20, TimeUnit.SECONDS), "the job did not run twice");

            String first = job.traceIds.get(0);
            String second = job.traceIds.get(1);
            assertTrue(first.matches("[0-9a-f]{32}"), "first run without trace: " + first);
            assertTrue(second.matches("[0-9a-f]{32}"), "second run without trace: " + second);
            assertNotEquals(first, second, "each run is a trace of its own");
        }
    }

    /**
     * No @Configuration nor @SpringBootConfiguration on purpose: the component scan of the
     * real application and the other @SpringBootTest of this package must not pick it up.
     */
    @EnableAutoConfiguration
    @EnableScheduling
    static class JobApplication {
        @Bean
        ProbeJob probeJob() {
            return new ProbeJob();
        }
    }

    static class ProbeJob {
        private final List<String> traceIds = new CopyOnWriteArrayList<>();
        private final CountDownLatch twoRuns = new CountDownLatch(2);

        @Scheduled(fixedDelay = 50)
        void run() {
            traceIds.add(String.valueOf(MDC.get("traceId")));
            twoRuns.countDown();
        }
    }
}
