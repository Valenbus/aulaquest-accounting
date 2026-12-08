package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

/**
 * Habilita los jobs en segundo plano.
 * El relay del outbox y su limpieza corren por tiempo, igual que los
 * vencimientos de holds que van a necesitar otros dominios.
 * Se puede apagar por propiedad para que los tests disparen los jobs a mano
 * y no compitan con el scheduler.
 */
// JOB-03: el relay corre en un hilo propio. Con el broker caido cada corrida
// espera hasta el timeout de publicacion y se vuelve a lanzar enseguida, y en
// el pool comun (spring.task.scheduling.pool.size) le sacaba un hilo a los
// demas jobs. Un segundo scheduler apaga el que arma Spring Boot, asi que el
// comun se arma aca con el mismo builder: sigue leyendo spring.task.scheduling.*.
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "accounting.messaging.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class MessagingSchedulingConfig {

    /** Prefijo del hilo del relay. */
    static final String RELAY_THREAD_PREFIX = "outbox-relay-";

    /**
     * El scheduler de los jobs, el mismo que armaria Spring Boot. Se llama
     * taskScheduler: es el que toma un Scheduled sin scheduler propio.
     * @param builder el de Spring Boot, con spring.task.scheduling.*
     * @return el scheduler comun
     */
    @Bean
    @Primary
    public ThreadPoolTaskScheduler taskScheduler(ObjectProvider<ThreadPoolTaskSchedulerBuilder> builder) {
        return builder.getIfAvailable(ThreadPoolTaskSchedulerBuilder::new).build();
    }

    /**
     * Un hilo solo para el relay: sus corridas nunca se pisan y no le sacan
     * lugar a los demas jobs.
     * @param builder el de Spring Boot, por el apagado ordenado
     * @return el scheduler del relay
     */
    @Bean(OutboxRelay.SCHEDULER)
    public ThreadPoolTaskScheduler outboxRelayScheduler(ObjectProvider<ThreadPoolTaskSchedulerBuilder> builder) {
        return builder.getIfAvailable(ThreadPoolTaskSchedulerBuilder::new).poolSize(1).threadNamePrefix(RELAY_THREAD_PREFIX).build();
    }
}
