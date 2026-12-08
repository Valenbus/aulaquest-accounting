package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaStudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountAccessServiceImpl;
import ar.edu.utn.frc.tup.p4.support.ReadCommittedStatementInspector;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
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

/** Test-only account context: real H2 and production DDL, no Boot application or other modules. */
@TestConfiguration
@EnableTransactionManagement
@Import({JpaStudentAccountRepository.class, AccountAccessServiceImpl.class})
class AccountPersistenceConfiguration {

    @Bean
    DataSource dataSource() {
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:h2:mem:accounts_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/accounts/h2/001_student_accounts.sql"),
                new ClassPathResource("db/accounts/h2/003_cohort_archive_jobs.sql")).execute(source);
        return source;
    }

    @Bean
    LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource source) {
        LocalContainerEntityManagerFactoryBean factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(source);
        factory.setPackagesToScan(StudentAccountEntity.class.getPackageName());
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
