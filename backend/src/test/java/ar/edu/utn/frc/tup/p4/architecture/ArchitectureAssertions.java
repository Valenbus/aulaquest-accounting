package ar.edu.utn.frc.tup.p4.architecture;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchRule;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Prueba que una regla de arquitectura sirve: que falla sobre una clase armada
 * para romperla y que no falla sobre una que la cumple. Sin esto, una regla mal
 * escrita (un paquete con un error de tipeo, un nombre de metodo que no existe)
 * pasaria siempre sin controlar nada.
 *
 * <p>Las clases de prueba viven en {@code ar.edu.utn.frc.tup.archfixtures}, fuera
 * del paquete de la aplicacion: si estuvieran adentro, el escaneo de componentes y
 * de entidades de los tests de Spring levantaria sus controllers y entidades.
 */
final class ArchitectureAssertions {

    private ArchitectureAssertions() {
    }

    static JavaClasses importClasses(Class<?>... classes) {
        return new ClassFileImporter().importClasses(classes);
    }

    /**
     * La regla falla sobre las clases dadas y el mensaje nombra a la que la rompe.
     */
    static void assertViolates(ArchRule rule, Class<?> offender, Class<?>... others) {
        Class<?>[] all = new Class<?>[others.length + 1];
        all[0] = offender;
        System.arraycopy(others, 0, all, 1, others.length);
        AssertionError error = assertThrows(AssertionError.class, () -> rule.check(importClasses(all)),
                "the rule should reject " + offender.getSimpleName() + ": " + rule.getDescription());
        assertTrue(error.getMessage().contains(offender.getSimpleName()),
                "the violation should name " + offender.getSimpleName() + ": " + error.getMessage());
    }

    /**
     * La regla no falla sobre las clases dadas: no rechaza lo que esta bien. Una
     * clase exceptuada (el adaptador del Gateway, una clase Metrics) no entra en el
     * that() de su regla, asi que aca se permite que la regla no analice ninguna.
     */
    static void assertAccepts(ArchRule rule, Class<?>... classes) {
        assertDoesNotThrow(() -> rule.allowEmptyShould(true).check(importClasses(classes)),
                "the rule should accept " + classes.length + " compliant classes: " + rule.getDescription());
    }
}
