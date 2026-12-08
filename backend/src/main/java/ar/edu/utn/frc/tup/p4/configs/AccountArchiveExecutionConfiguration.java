package ar.edu.utn.frc.tup.p4.configs;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/** Dedicated bounded execution for durable cohort archive jobs. */
@Configuration
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountArchiveExecutionConfiguration {
    /** Bean name used to inject only the cohort archive executor. */
    public static final String ACCOUNT_ARCHIVE_EXECUTOR = "accountArchiveExecutor";

    /** A single worker preserves bounded, predictable database pressure. */
    private static final int WORKER_COUNT = 1;
    /** Accepted jobs beyond this bound remain durable for scheduled recovery. */
    private static final int QUEUE_CAPACITY = 100;

    /**
     * Serializes accepted archive jobs outside Kafka's consumer thread. Rejected
     * work remains durable as PENDING and is recovered by the scheduled retry.
     * @return the dedicated account archive executor
     */
    @Bean(name = ACCOUNT_ARCHIVE_EXECUTOR)
    public ThreadPoolTaskExecutor accountArchiveExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(WORKER_COUNT);
        executor.setMaxPoolSize(WORKER_COUNT);
        executor.setQueueCapacity(QUEUE_CAPACITY);
        executor.setThreadNamePrefix("account-archive-");
        executor.setWaitForTasksToCompleteOnShutdown(false);
        return executor;
    }
}
