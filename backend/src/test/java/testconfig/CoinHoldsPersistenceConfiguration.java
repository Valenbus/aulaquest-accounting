package testconfig;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.JpaCoinHoldRepository;
import ar.edu.utn.frc.tup.p4.support.ReadCommittedStatementInspector;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.UUID;

/**
 * Test-only coin-holds context: real H2 and the coin_holds DDL, no Boot application or other modules.
 * Lives outside the component-scanned package so the full Spring Boot context never picks it up.
 * Same pattern as the coins and life holds persistence configurations.
 */
@Configuration
@EnableTransactionManagement
@Import(JpaCoinHoldRepository.class)
public class CoinHoldsPersistenceConfiguration {

    @Bean
    DataSource dataSource() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:coinholds_" + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/coinholds/h2/001_coin_holds.sql")).execute(source);
        return source;
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan(CoinHoldEntity.class.getPackageName());
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(ReadCommittedStatementInspector.h2JpaProperties());
        return factory;
    }

    @Bean
    EntityManager entityManager(EntityManagerFactory factory) {
        return SharedEntityManagerCreator.createSharedEntityManager(factory);
    }

    @Bean
    PlatformTransactionManager transactionManager(EntityManagerFactory factory) {
        JpaTransactionManager manager = new JpaTransactionManager(factory);
        manager.setValidateExistingTransaction(true);
        return manager;
    }
}
