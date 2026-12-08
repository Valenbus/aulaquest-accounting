package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.api.FixtureControllerClient;
import ar.edu.utn.frc.tup.archfixtures.api.FixtureHardcodedPathController;
import ar.edu.utn.frc.tup.archfixtures.api.FixturePrivateController;
import ar.edu.utn.frc.tup.archfixtures.api.FixtureRepositoryController;
import ar.edu.utn.frc.tup.archfixtures.api.FixtureTransactionalClassController;
import ar.edu.utn.frc.tup.archfixtures.api.FixtureTransactionalController;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

/**
 * Los controllers: la ruta base sale de la configuracion, nunca escrita a mano,
 * y son solo la capa HTTP (CLAUDE.md, "Reglas de arquitectura" e "Integracion
 * con el API Gateway"). La autorizacion de cada endpoint la controla
 * EndpointPermissionMatrixTest, no esta clase.
 */
@AnalyzeClasses(packages = ArchitectureRules.BASE_PACKAGE, importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class ApiLayerArchTest {

    private static final String PRIVATE_PATH = "${app.api.private-path";
    private static final String PUBLIC_PATH = "${app.api.public-path";
    /** El unico controller bajo la ruta publica: el ping de la plataforma. */
    private static final String PUBLIC_HEALTH_CONTROLLER =
            ArchitectureRules.BASE_PACKAGE + ".controllers.PublicHealthController";

    @ArchTest
    static final ArchRule CONTROLLER_PATHS_COME_FROM_CONFIGURATION = classes()
            .that().areAnnotatedWith(RestController.class)
            .should(mapEveryPathUnderTheConfiguredBase())
            .because("the base path is app.api.private-path and is never written by hand; only "
                    + "PublicHealthController uses app.api.public-path (CLAUDE.md, Integracion con el API Gateway)");

    @ArchTest
    static final ArchRule CONTROLLERS_ARE_NOT_TRANSACTIONAL = noClasses()
            .that().areAnnotatedWith(RestController.class)
            .should().beAnnotatedWith(Transactional.class)
            .orShould().beAnnotatedWith(jakarta.transaction.Transactional.class)
            .because("the transaction belongs to the use case: a controller only translates HTTP");

    @ArchTest
    static final ArchRule CONTROLLER_METHODS_ARE_NOT_TRANSACTIONAL = noMethods()
            .that().areDeclaredInClassesThat().areAnnotatedWith(RestController.class)
            .should().beAnnotatedWith(Transactional.class)
            .orShould().beAnnotatedWith(jakarta.transaction.Transactional.class)
            .because("the transaction belongs to the use case: a controller only translates HTTP");

    @ArchTest
    static final ArchRule CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE = noClasses()
            .that().areAnnotatedWith(RestController.class)
            .should().dependOnClassesThat().resideInAnyPackage("..p4.entity..", "..p4.repositories..")
            .because("a controller goes through a service; entities and repositories never reach the HTTP "
                    + "layer (capas api / application / domain / infrastructure)");

    @ArchTest
    static final ArchRule NOTHING_DEPENDS_ON_CONTROLLERS = noClasses()
            .that().resideOutsideOfPackage("..p4.controllers..")
            .should().dependOnClassesThat().resideInAPackage("..p4.controllers..")
            .because("the HTTP layer is the outermost one: no service, listener or config depends on it");

    /**
     * Cada valor de @RequestMapping a nivel de clase empieza con el placeholder de
     * la ruta privada, o el de la publica en el unico controller que la usa.
     */
    private static ArchCondition<JavaClass> mapEveryPathUnderTheConfiguredBase() {
        return new ArchCondition<>("map every path under ${app.api.private-path}") {
            @Override
            public void check(JavaClass controller, ConditionEvents events) {
                boolean isPublicHealth = PUBLIC_HEALTH_CONTROLLER.equals(controller.getName());
                String expected = isPublicHealth ? PUBLIC_PATH : PRIVATE_PATH;
                if (!controller.isAnnotatedWith(RequestMapping.class)) {
                    events.add(SimpleConditionEvent.violated(controller,
                            controller.getName() + " has no class-level @RequestMapping with " + expected + "}"));
                    return;
                }
                RequestMapping mapping = controller.getAnnotationOfType(RequestMapping.class);
                String[] paths = mapping.value().length > 0 ? mapping.value() : mapping.path();
                boolean valid = paths.length > 0 && Arrays.stream(paths).allMatch(path -> path.startsWith(expected));
                String message = controller.getName() + " maps " + Arrays.toString(paths)
                        + (valid ? " under " : " outside ") + expected + "}";
                events.add(new SimpleConditionEvent(controller, valid, message));
            }
        };
    }

    @Test
    @DisplayName("Una ruta escrita a mano, o un controller sin @RequestMapping, no pasa")
    void rejectsAHardcodedPath() {
        ArchitectureAssertions.assertViolates(CONTROLLER_PATHS_COME_FROM_CONFIGURATION,
                FixtureHardcodedPathController.class);
        ArchitectureAssertions.assertAccepts(CONTROLLER_PATHS_COME_FROM_CONFIGURATION,
                FixturePrivateController.class);
    }

    @Test
    @DisplayName("Un controller con @Transactional no pasa")
    void rejectsATransactionalController() {
        ArchitectureAssertions.assertViolates(CONTROLLER_METHODS_ARE_NOT_TRANSACTIONAL,
                FixtureTransactionalController.class);
        ArchitectureAssertions.assertAccepts(CONTROLLER_METHODS_ARE_NOT_TRANSACTIONAL, FixturePrivateController.class);
        ArchitectureAssertions.assertViolates(CONTROLLERS_ARE_NOT_TRANSACTIONAL,
                FixtureTransactionalClassController.class);
        ArchitectureAssertions.assertAccepts(CONTROLLERS_ARE_NOT_TRANSACTIONAL, FixturePrivateController.class);
    }

    @Test
    @DisplayName("Una clase fuera de controllers que usa un controller no pasa")
    void rejectsADependencyOnAController() {
        ArchitectureAssertions.assertViolates(NOTHING_DEPENDS_ON_CONTROLLERS, FixtureControllerClient.class);
        ArchitectureAssertions.assertAccepts(NOTHING_DEPENDS_ON_CONTROLLERS, FixturePrivateController.class);
    }

    @Test
    @DisplayName("Un controller que usa un repositorio no pasa")
    void rejectsAControllerThatUsesARepository() {
        ArchitectureAssertions.assertViolates(CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE, FixtureRepositoryController.class);
        ArchitectureAssertions.assertAccepts(CONTROLLERS_DO_NOT_TOUCH_PERSISTENCE, FixturePrivateController.class);
    }
}
