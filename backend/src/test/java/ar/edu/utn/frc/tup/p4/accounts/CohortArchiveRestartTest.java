package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaCohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaStudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveUnit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountAccessServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveUnitImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveWorkerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortArchiveControlService;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
import ar.edu.utn.frc.tup.p4.support.ReadCommittedStatementInspector;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A pending archive survives context shutdown and resumes from the same on-disk H2 database. */
@ExtendWith(TestOrganizationExtension.class)
class CohortArchiveRestartTest {
    @TempDir
    Path tempDir;

    @Test
    void partialArchiveResumesAfterRestartWithoutRepeatingCompletedAccount() {
        String url = "jdbc:h2:file:" + tempDir.resolve("archive").toAbsolutePath().toString().replace('\\', '/');
        DataSource source = new DriverManagerDataSource(url, "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/accounts/h2/001_student_accounts.sql"),
                new ClassPathResource("db/accounts/h2/003_cohort_archive_jobs.sql")).execute(source);
        String cohort = UUID.randomUUID().toString();
        AccountKey first = new AccountKey(UUID.randomUUID().toString(), cohort);
        AccountKey second = new AccountKey(UUID.randomUUID().toString(), cohort);
        UUID firstId;
        try (AnnotationConfigApplicationContext context = context(source)) {
            firstId = create(context, first);
            create(context, second);
            context.getBean(CohortArchiveControl.class).accept(new CourseCohortArchivedEvent(
                    UUID.randomUUID().toString(), "COURSE_COHORT_ARCHIVED", cohort, "courses", Instant.now()));
            context.getBean(AccountArchiveUnit.class).archive(firstId, Instant.now());
            assertEquals("PENDING", status(source, cohort));
        }
        DataSource reopenedSource = new DriverManagerDataSource(url, "sa", "");
        try (AnnotationConfigApplicationContext reopened = context(reopenedSource)) {
            // What the recovery does after a restart: run every durable PENDING job again.
            AccountArchiveWorker archiveWorker = reopened.getBean(AccountArchiveWorker.class);
            reopened.getBean(CohortArchiveControl.class).pendingWork()
                    .forEach(work -> archiveWorker.runCohort(work.courseCohortId()));
            AccountAccessService accounts = reopened.getBean(AccountAccessService.class);
            assertFalse(accounts.findByKey(first).isActive());
            assertFalse(accounts.findByKey(second).isActive());
            assertEquals(AccountDeletionReason.COURSE_ARCHIVED, accounts.findByKey(first).getDeletionReason());
            assertEquals(AccountDeletionReason.COURSE_ARCHIVED, accounts.findByKey(second).getDeletionReason());
            assertEquals("COMPLETED", status(reopenedSource, cohort));
        }
    }

    private UUID create(AnnotationConfigApplicationContext context, AccountKey key) {
        AccountAccessService accounts = context.getBean(AccountAccessService.class);
        CohortEnrollmentGuardPort guard = context.getBean(CohortEnrollmentGuardPort.class);
        TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        return transaction.execute(status -> {
            guard.requireOpen(key.courseCohortId());
            StudentAccount account = accounts.create(key, UUID.randomUUID().toString(), "courses");
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    private String status(DataSource source, String cohort) {
        return new JdbcTemplate(source).queryForObject(
                "SELECT status FROM cohort_archive_jobs WHERE course_cohort_id = ?", String.class, cohort);
    }

    private AnnotationConfigApplicationContext context(DataSource source) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("archive-test",
                Map.of("app.accounts.lifecycle-enabled", "true")));
        context.registerBean(DataSource.class, () -> source);
        context.register(PersistenceConfiguration.class);
        context.refresh();
        return context;
    }

    @Configuration
    @EnableTransactionManagement
    @Import({JpaStudentAccountRepository.class, AccountAccessServiceImpl.class,
            JpaCohortArchiveJobRepository.class, CohortArchiveControlService.class,
            AccountArchiveUnitImpl.class, AccountArchiveWorkerImpl.class, AccountDeactivationResourcesImpl.class,
            AccountLifecycleAudit.class, AccountLifecycleMetrics.class, AuditLogger.class})
    static class PersistenceConfiguration {
        @Bean
        MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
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
            return new JpaTransactionManager(factory);
        }

        @Bean
        AccountEventClaimPort claims() { return (eventId, eventType, sourceService) -> true; }
        @Bean
        AccountCoinReservationsPort coins() { return (account, context) -> { }; }
        @Bean
        AccountLifeReservationsPort lives() { return (account, context) -> { }; }
        @Bean
        AccountInventoryPort inventory() {
            return new AccountInventoryPort() {
                @Override
                public void deactivate(StudentAccount account) { }
                @Override
                public void reactivate(StudentAccount account) { }
            };
        }
    }
}
