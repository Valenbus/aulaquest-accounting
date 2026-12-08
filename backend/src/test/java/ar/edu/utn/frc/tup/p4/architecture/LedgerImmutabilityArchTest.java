package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.audit.FixtureAuditRowPurger;
import ar.edu.utn.frc.tup.archfixtures.audit.FixtureDirectAuditRowPurger;
import ar.edu.utn.frc.tup.archfixtures.ledger.FixtureLedgerCleanup;
import ar.edu.utn.frc.tup.archfixtures.ledger.FixtureLedgerEntryEntity;
import ar.edu.utn.frc.tup.archfixtures.ledger.FixtureLedgerSpringDataRepository;
import ar.edu.utn.frc.tup.archfixtures.ledger.FixtureMutableLedgerEntryEntity;
import ar.edu.utn.frc.tup.archfixtures.ledger.FixtureRowRemover;
import ar.edu.utn.frc.tup.archfixtures.repositories.coins.FixtureLedgerWriter;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import org.hibernate.annotations.Immutable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.repository.Repository;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

/**
 * coins_ledgers y lives_ledgers son inmutables: nunca UPDATE ni DELETE, y una
 * correccion es un asiento compensatorio nuevo (CLAUDE.md, "Reglas del dinero").
 * Estas reglas cierran los caminos por los que el codigo Java podria cambiar o
 * borrar un asiento. El SQL escrito a mano en una consulta no lo ve ArchUnit.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class LedgerImmutabilityArchTest {

    private static final String LEDGER_ENTITY_SUFFIX = "LedgerEntryEntity";

    /** Una entidad de asiento: CoinsLedgerEntryEntity o LivesLedgerEntryEntity. */
    private static final DescribedPredicate<JavaClass> LEDGER_ENTITY = DescribedPredicate.describe(
            "a ledger entry entity", javaClass -> javaClass.getSimpleName().endsWith(LEDGER_ENTITY_SUFFIX)
                    && javaClass.isAnnotatedWith(Entity.class));

    private static final DescribedPredicate<JavaCall<?>> ENTITY_MANAGER_MERGE =
            ArchitectureRules.callTo(EntityManager.class, "merge");

    private static final DescribedPredicate<JavaCall<?>> ENTITY_MANAGER_REMOVE =
            ArchitectureRules.callTo(EntityManager.class, "remove");

    private static final DescribedPredicate<JavaCall<?>> SPRING_DATA_DELETE = DescribedPredicate.describe(
            "a delete method of a Spring Data repository",
            call -> call.getTargetOwner().isAssignableTo(Repository.class) && call.getName().startsWith("delete"));

    @ArchTest
    static final ArchRule LEDGER_ENTITIES_ARE_IMMUTABLE = classes()
            .that().haveSimpleNameEndingWith(LEDGER_ENTITY_SUFFIX).and().areAnnotatedWith(Entity.class)
            .should().beAnnotatedWith(Immutable.class)
            .because("a ledger row is never updated: @Immutable keeps Hibernate from emitting an UPDATE "
                    + "even if a field changes (CLAUDE.md, Reglas del dinero)");

    @ArchTest
    static final ArchRule LEDGER_ENTITIES_HAVE_NO_SETTERS = noMethods()
            .that().areDeclaredInClassesThat(LEDGER_ENTITY)
            .should().haveNameMatching("set[A-Z].*")
            .because("a ledger entry is built once by its factory method and never changed");

    @ArchTest
    static final ArchRule NO_SPRING_DATA_REPOSITORY_FOR_LEDGERS = noClasses()
            .that().areAssignableTo(Repository.class)
            .should().dependOnClassesThat(LEDGER_ENTITY)
            .because("a Spring Data repository brings save (which merges) and delete; the ledgers are "
                    + "append-only and their repositories only insert");

    @ArchTest
    static final ArchRule LEDGER_REPOSITORIES_NEVER_MERGE = noClasses()
            .that().resideInAnyPackage("..repositories.coins..", "..repositories.lives..")
            .should().callMethodWhere(ENTITY_MANAGER_MERGE)
            .because("merge writes an UPDATE over an existing ledger row; a correction is a new entry");

    @ArchTest
    static final ArchRule NOTHING_REMOVES_ENTITIES = noClasses()
            .should().callMethodWhere(ENTITY_MANAGER_REMOVE)
            .because("business tables use logical deletion (is_active): nothing is ever DELETEd through JPA");

    @ArchTest
    static final ArchRule ONLY_THE_OUTBOX_CLEANUP_DELETES_ROWS = noClasses()
            .that().doNotHaveFullyQualifiedName(ArchitectureRules.BASE_PACKAGE
                    + ".services.messaging.OutboxCleanupJob")
            .should().callMethodWhere(SPRING_DATA_DELETE)
            .because("the outbox cleanup job is the only physical delete through Spring Data (CLAUDE.md, "
                    + "Normas de la catedra - Base de datos)");

    @ArchTest
    static final ArchRule ONLY_THE_RETENTION_JOB_PURGES_AUDIT_ROWS = noClasses()
            .that().doNotHaveFullyQualifiedName(ArchitectureRules.BASE_PACKAGE
                    + ".services.impl.audit.AuditRetentionJob")
            .and().doNotHaveFullyQualifiedName(ArchitectureRules.BASE_PACKAGE
                    + ".repositories.audit.JdbcAuditRetentionPurger")
            .should().dependOnClassesThat().haveFullyQualifiedName(ArchitectureRules.BASE_PACKAGE
                    + ".repositories.audit.AuditRetentionPurger")
            .orShould().dependOnClassesThat().haveFullyQualifiedName(ArchitectureRules.BASE_PACKAGE
                    + ".repositories.audit.JdbcAuditRetentionPurger")
            .because("the audit retention is the second physical delete of the service, and only its job "
                    + "decides which cohort expired (docs/observability/audit.md, Retencion)");

    @Test
    @DisplayName("Una entidad de asiento sin @Immutable o con setters no pasa")
    void rejectsAMutableLedgerEntity() {
        ArchitectureAssertions.assertViolates(LEDGER_ENTITIES_ARE_IMMUTABLE, FixtureMutableLedgerEntryEntity.class);
        ArchitectureAssertions.assertViolates(LEDGER_ENTITIES_HAVE_NO_SETTERS, FixtureMutableLedgerEntryEntity.class);
        ArchitectureAssertions.assertAccepts(LEDGER_ENTITIES_ARE_IMMUTABLE, FixtureLedgerEntryEntity.class);
        ArchitectureAssertions.assertAccepts(LEDGER_ENTITIES_HAVE_NO_SETTERS, FixtureLedgerEntryEntity.class);
    }

    @Test
    @DisplayName("Un repositorio de Spring Data sobre una entidad de asiento no pasa")
    void rejectsASpringDataRepositoryOverALedger() {
        ArchitectureAssertions.assertViolates(NO_SPRING_DATA_REPOSITORY_FOR_LEDGERS,
                FixtureLedgerSpringDataRepository.class, FixtureLedgerEntryEntity.class);
    }

    @Test
    @DisplayName("Un merge en un repositorio de ledger, o un remove en cualquier clase, no pasa")
    void rejectsMergeAndRemove() {
        ArchitectureAssertions.assertViolates(LEDGER_REPOSITORIES_NEVER_MERGE, FixtureLedgerWriter.class);
        ArchitectureAssertions.assertViolates(NOTHING_REMOVES_ENTITIES, FixtureRowRemover.class);
    }

    @Test
    @DisplayName("Usar el purgador de auditoria fuera del job de retencion no pasa")
    void rejectsAnAuditPurgeOutsideTheRetentionJob() {
        ArchitectureAssertions.assertViolates(ONLY_THE_RETENTION_JOB_PURGES_AUDIT_ROWS, FixtureAuditRowPurger.class);
        ArchitectureAssertions.assertViolates(ONLY_THE_RETENTION_JOB_PURGES_AUDIT_ROWS,
                FixtureDirectAuditRowPurger.class);
    }

    @Test
    @DisplayName("Un delete de Spring Data fuera de la limpieza del outbox no pasa")
    void rejectsADeleteOutsideTheOutboxCleanup() {
        ArchitectureAssertions.assertViolates(ONLY_THE_OUTBOX_CLEANUP_DELETES_ROWS, FixtureLedgerCleanup.class);
    }
}
