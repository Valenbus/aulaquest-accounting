package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.boundaries.FixtureCommandParser;
import ar.edu.utn.frc.tup.archfixtures.boundaries.configs.FixtureConfig;
import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.coinholds.FixtureHoldRepository;
import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.coins.FixtureLedgerRepository;
import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.messaging.FixtureIdempotencyRepository;
import ar.edu.utn.frc.tup.archfixtures.boundaries.services.impl.coins.FixtureCrossDomainService;
import ar.edu.utn.frc.tup.archfixtures.boundaries.services.impl.coins.FixtureOwnDomainService;
import ar.edu.utn.frc.tup.archfixtures.boundaries.shared.FixtureLeakyShared;
import ar.edu.utn.frc.tup.archfixtures.boundaries.shared.FixturePureShared;
import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Limites entre dominios (#519). Cada dominio lee lo de otro por una consulta
 * con nombre de negocio de ese dominio, nunca por su repositorio (ARQ-02); los
 * lectores de payloads de otros equipos viven en listeners (ARQ-07); el paquete
 * shared no depende de nada del servicio (ARQ-05); y dentro de cada capa los
 * dominios no forman ciclos. Lo que no se controla, en docs/architecture-rules.md.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class DomainBoundariesArchTest {

    /** Repositorios que cualquier dominio usa: la idempotencia y el outbox. */
    private static final String SHARED_REPOSITORIES = "messaging";

    private static final Pattern SERVICE_DOMAIN = Pattern.compile("\\.services\\.impl\\.(\\w+)(\\.|$)");
    private static final Pattern REPOSITORY_DOMAIN = Pattern.compile("\\.repositories\\.(\\w+)(\\.|$)");

    @ArchTest
    static final ArchRule SERVICES_READ_ONLY_THEIR_OWN_REPOSITORIES = classes()
            .that().resideInAPackage("..services.impl..")
            .should(readOnlyTheirOwnRepositories())
            .because("a domain reads another one through a query of that domain (CoinHoldLookup, "
                    + "LivesLedgerLookup...), never through its repository (#519, ARQ-02)");

    @ArchTest
    static final ArchRule PAYLOAD_READERS_LIVE_IN_LISTENERS = classes()
            .that().haveSimpleNameEndingWith("Parser").or().haveSimpleNameEndingWith("PayloadReader")
            .should().resideInAPackage("..listeners..")
            .because("what another team sends is read in listeners/<domain>, next to its handler (#519, ARQ-07)");

    @ArchTest
    static final ArchRule SHARED_DEPENDS_ON_NOTHING_ELSE = classes()
            .that().resideInAPackage("..shared..")
            .should().onlyDependOnClassesThat(JavaClass.Predicates.resideOutsideOfPackage("ar.edu.utn.frc.tup..")
                    .or(JavaClass.Predicates.resideInAPackage("..shared..")))
            .because("the shared kernel is what every domain uses, so it cannot use any of them (#519, ARQ-05)");

    @ArchTest
    static final ArchRule SERVICE_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".services.impl.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule SERVICE_CONTRACTS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".services.(*)").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule REPOSITORY_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".repositories.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule ENTITY_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".entity.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule DTO_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".dtos.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule LISTENER_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".listeners.(*)..").should().beFreeOfCycles();

    @ArchTest
    static final ArchRule CONTROLLER_DOMAINS_WITHOUT_CYCLES = slices()
            .matching(ArchitectureRules.BASE_PACKAGE + ".controllers.(*)..").should().beFreeOfCycles();

    @Test
    @DisplayName("Un servicio que lee el repositorio de otro dominio no pasa; el suyo y el de mensajeria, si")
    void rejectsAServiceReadingAnotherDomainsRepository() {
        ArchitectureAssertions.assertViolates(SERVICES_READ_ONLY_THEIR_OWN_REPOSITORIES,
                FixtureCrossDomainService.class, FixtureHoldRepository.class);
        ArchitectureAssertions.assertAccepts(SERVICES_READ_ONLY_THEIR_OWN_REPOSITORIES,
                FixtureOwnDomainService.class, FixtureLedgerRepository.class, FixtureIdempotencyRepository.class);
    }

    @Test
    @DisplayName("Un lector de payloads fuera de listeners no pasa")
    void rejectsAParserOutsideListeners() {
        ArchitectureAssertions.assertViolates(PAYLOAD_READERS_LIVE_IN_LISTENERS, FixtureCommandParser.class);
    }

    @Test
    @DisplayName("Un tipo de shared que usa otra parte del servicio no pasa; uno que solo usa el JDK, si")
    void rejectsASharedTypeWithDependencies() {
        ArchitectureAssertions.assertViolates(SHARED_DEPENDS_ON_NOTHING_ELSE,
                FixtureLeakyShared.class, FixtureConfig.class);
        ArchitectureAssertions.assertAccepts(SHARED_DEPENDS_ON_NOTHING_ELSE, FixturePureShared.class);
    }

    private static ArchCondition<JavaClass> readOnlyTheirOwnRepositories() {
        return new ArchCondition<>("read only the repositories of their own domain or of messaging") {
            @Override
            public void check(JavaClass item, ConditionEvents events) {
                Optional<String> own = domainOf(SERVICE_DOMAIN, item.getPackageName());
                for (Dependency dependency : item.getDirectDependenciesFromSelf()) {
                    Optional<String> target = domainOf(REPOSITORY_DOMAIN,
                            dependency.getTargetClass().getPackageName());
                    if (own.isPresent() && target.isPresent() && !target.get().equals(own.get())
                            && !SHARED_REPOSITORIES.equals(target.get())) {
                        events.add(SimpleConditionEvent.violated(dependency, dependency.getDescription()));
                    }
                }
            }
        };
    }

    private static Optional<String> domainOf(Pattern pattern, String packageName) {
        Matcher matcher = pattern.matcher(packageName);
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }
}
