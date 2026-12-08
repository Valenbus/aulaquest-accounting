package ar.edu.utn.frc.tup.p4.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;

import java.util.Set;

/**
 * Piezas comunes de las reglas de arquitectura: el paquete que se analiza y los
 * predicados que usan varias clases.
 */
final class ArchitectureRules {

    /** Solo src/main: cada clase de reglas lo combina con DoNotIncludeTests. */
    static final String BASE_PACKAGE = "ar.edu.utn.frc.tup.p4";

    private ArchitectureRules() {
    }

    /** Una llamada a un metodo de esa clase (o de un subtipo) con ese nombre. */
    static DescribedPredicate<JavaCall<?>> callTo(Class<?> owner, String... methodNames) {
        Set<String> names = Set.of(methodNames);
        return DescribedPredicate.describe(owner.getSimpleName() + "." + String.join("/", methodNames),
                call -> call.getTargetOwner().isAssignableTo(owner) && names.contains(call.getName()));
    }

    /**
     * Una clase con alguno de esos nombres completos, o una clase anidada de una
     * de ellas (RestClient$Builder). Por nombre y no por Class: asi la regla vale
     * aunque la libreria no este en el classpath.
     */
    static DescribedPredicate<JavaClass> namedOrNestedIn(String... fullyQualifiedNames) {
        Set<String> names = Set.of(fullyQualifiedNames);
        return DescribedPredicate.describe("any of " + names, javaClass -> {
            String name = javaClass.getName();
            int nested = name.indexOf('$');
            return names.contains(nested < 0 ? name : name.substring(0, nested));
        });
    }
}
