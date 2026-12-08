package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.coding.FixtureErrorHandler;
import ar.edu.utn.frc.tup.archfixtures.coding.FixtureFieldInjectedService;
import ar.edu.utn.frc.tup.archfixtures.coding.FixtureHandMadeError;
import ar.edu.utn.frc.tup.archfixtures.coding.FixtureLegacyDateService;
import ar.edu.utn.frc.tup.archfixtures.coding.FixtureStringDateEntity;
import ar.edu.utn.frc.tup.archfixtures.coding.FixtureTypedDateEntity;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import jakarta.persistence.Entity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.fields;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

/**
 * Normas de la catedra que se pueden ver en el bytecode: errores con ErrorApi.of,
 * fechas con java.time y nunca como texto, e inyeccion por constructor.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class CodingRulesArchTest {

    @ArchTest
    static final ArchRule ERROR_API_IS_BUILT_WITH_OF = noClasses()
            .that(not(ArchitectureRules.namedOrNestedIn(ErrorApi.class.getName())))
            .should().callConstructorWhere(ArchitectureRules.callTo(ErrorApi.class, "<init>"))
            .because("ErrorApi.of fills the timestamp and the request_id from the X-Request-Id; a hand-built "
                    + "ErrorApi loses them (CLAUDE.md, Normas de la catedra - Backend)");

    @ArchTest
    static final ArchRule NO_LEGACY_DATE_TYPES = noClasses()
            .should().dependOnClassesThat(ArchitectureRules.namedOrNestedIn(
                    "java.util.Date", "java.util.Calendar", "java.util.GregorianCalendar",
                    "java.sql.Date", "java.sql.Time", "java.sql.Timestamp"))
            .because("dates are LocalDate, LocalDateTime or ZonedDateTime (CLAUDE.md, Normas de la catedra)");

    @ArchTest
    static final ArchRule ENTITY_DATES_ARE_NOT_TEXT = fields()
            .that().areDeclaredInClassesThat().areAnnotatedWith(Entity.class)
            .and().haveNameMatching(".*(Date|Datetime|DateTime|At)")
            .should().notHaveRawType(String.class)
            .because("a date column is never a String (CLAUDE.md, Normas de la catedra - Backend)");

    // PAT-04: habia tres lectores de la identidad con reglas distintas (token anonimo,
    // scopes, roles). El filtro la escribe, GatewayActors la lee y el interceptor de
    // organizacion solo distingue persona de servicio antes de que corra el handler.
    @ArchTest
    static final ArchRule ONLY_GATEWAY_ACTORS_READS_THE_IDENTITY = noClasses()
            .that(not(ArchitectureRules.namedOrNestedIn(
                    "ar.edu.utn.frc.tup.p4.configs.GatewayActors",
                    "ar.edu.utn.frc.tup.p4.configs.GatewayIdentityFilter",
                    "ar.edu.utn.frc.tup.p4.configs.OrganizationContextInterceptor")))
            .should().dependOnClassesThat(ArchitectureRules.namedOrNestedIn(
                    "org.springframework.security.core.context.SecurityContextHolder"))
            .because("the identity of a request is read only through GatewayActors, so every domain sees the "
                    + "same subject, roles and scopes (PAT-04, docs/architecture-rules.md)");

    @ArchTest
    static final ArchRule NO_FIELD_INJECTION = noFields()
            .should().beAnnotatedWith(Autowired.class)
            .because("dependencies come through the constructor, so a bean can be built in a unit test "
                    + "without Spring");

    @Test
    @DisplayName("Un ErrorApi armado con new fuera de ErrorApi no pasa")
    void rejectsAHandMadeErrorApi() {
        ArchitectureAssertions.assertViolates(ERROR_API_IS_BUILT_WITH_OF, FixtureHandMadeError.class);
        ArchitectureAssertions.assertAccepts(ERROR_API_IS_BUILT_WITH_OF, ErrorApi.class, FixtureErrorHandler.class);
    }

    @Test
    @DisplayName("java.util.Date o una fecha de entidad como String no pasan")
    void rejectsLegacyAndTextDates() {
        ArchitectureAssertions.assertViolates(NO_LEGACY_DATE_TYPES, FixtureLegacyDateService.class);
        ArchitectureAssertions.assertViolates(ENTITY_DATES_ARE_NOT_TEXT, FixtureStringDateEntity.class);
        ArchitectureAssertions.assertAccepts(ENTITY_DATES_ARE_NOT_TEXT, FixtureTypedDateEntity.class);
    }

    @Test
    @DisplayName("Un @Autowired sobre un campo no pasa")
    void rejectsFieldInjection() {
        ArchitectureAssertions.assertViolates(NO_FIELD_INJECTION, FixtureFieldInjectedService.class);
    }
}
