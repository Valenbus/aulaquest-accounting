package ar.edu.utn.frc.tup.p4.architecture;

import ar.edu.utn.frc.tup.archfixtures.transactions.FixtureDefaultIsolationLocker;
import ar.edu.utn.frc.tup.archfixtures.transactions.FixtureLockPort;
import ar.edu.utn.frc.tup.archfixtures.transactions.FixtureReadCommittedLocker;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnit;
import com.tngtech.archunit.core.domain.JavaModifier;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Todo flujo que bloquea la cuenta y despues lee corre en READ COMMITTED (#579).
 * Una transaccion que abre un @Transactional sin aislamiento queda en REPEATABLE
 * READ en MySQL, y una lectura posterior al lock puede ver datos viejos (#55, #209).
 * Este test cubre lo que se ve en el bytecode: los puntos de entrada con
 * @Transactional. Lo que abre un TransactionTemplate o una cadena con funciones
 * lo controla ReadCommittedStatementInspector, en runtime (ver architecture-rules).
 */
class ReadCommittedArchTest {

    private static final String PREFIX = "ar.edu.utn.frc.tup";
    private static final String LOCK_MODE = "jakarta.persistence.LockModeType";

    /** Punto de entrada que se deja en el aislamiento por defecto, con el motivo. */
    static final Map<String, String> EXCEPTIONS = Map.of();

    @Test
    @DisplayName("Ningun @Transactional sin aislamiento llega a un lock")
    void noEntryPointLocksWithoutReadCommitted() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .withImportOption(new ImportOption.DoNotIncludeJars())
                .importPackages(ArchitectureRules.BASE_PACKAGE);
        Set<String> violations = new TreeSet<>(violations(classes));
        violations.removeIf(line -> EXCEPTIONS.keySet().stream().anyMatch(line::startsWith));
        assertTrue(violations.isEmpty(), "These flows lock without READ_COMMITTED: set "
                + "isolation = Isolation.READ_COMMITTED or add them to EXCEPTIONS with a reason:\n"
                + String.join("\n", violations));
    }

    @Test
    @DisplayName("Las excepciones siguen siendo puntos de entrada que bloquean")
    void exceptionsAreNotStale() {
        JavaClasses classes = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .withImportOption(new ImportOption.DoNotIncludeJars())
                .importPackages(ArchitectureRules.BASE_PACKAGE);
        Set<String> found = violations(classes);
        EXCEPTIONS.forEach((entry, reason) -> assertTrue(
                found.stream().anyMatch(line -> line.startsWith(entry)) && !reason.isBlank(),
                entry + " is no longer a default-isolation flow that locks: remove it"));
    }

    @Test
    @DisplayName("La regla rechaza un @Transactional sin aislamiento que bloquea y acepta el resto")
    void detectsTheViolationInTheFixtures() {
        JavaClasses bad = ArchitectureAssertions.importClasses(FixtureDefaultIsolationLocker.class,
                FixtureLockPort.class);
        JavaClasses good = ArchitectureAssertions.importClasses(FixtureReadCommittedLocker.class,
                FixtureLockPort.class);
        Set<String> found = violations(bad);
        assertEquals(1, found.size(), found.toString());
        assertTrue(found.iterator().next().startsWith("FixtureDefaultIsolationLocker.run"), found.toString());
        assertTrue(violations(good).isEmpty(), violations(good).toString());
    }

    static Set<String> violations(JavaClasses classes) {
        Set<String> found = new TreeSet<>();
        for (JavaClass javaClass : classes) {
            for (JavaCodeUnit unit : javaClass.getCodeUnits()) {
                Transactional tx = transactional(unit);
                if (tx == null || !isEntryPoint(unit, javaClass) || tx.readOnly()
                        || tx.isolation() != Isolation.DEFAULT
                        || tx.propagation() != Propagation.REQUIRED && tx.propagation() != Propagation.REQUIRES_NEW) {
                    continue;
                }
                List<String> path = pathToLock(unit);
                if (path != null) {
                    found.add(label(unit) + " via " + String.join(" -> ", path));
                }
            }
        }
        return found;
    }

    private static boolean isEntryPoint(JavaCodeUnit unit, JavaClass owner) {
        String name = unit.getName();
        if (name.startsWith("lambda$") || name.startsWith("<")) {
            return false;
        }
        return unit.tryGetAnnotationOfType(Transactional.class).isPresent()
                || unit.getModifiers().contains(JavaModifier.PUBLIC)
                && owner.tryGetAnnotationOfType(Transactional.class).isPresent();
    }

    private static Transactional transactional(JavaCodeUnit unit) {
        return unit.tryGetAnnotationOfType(Transactional.class)
                .orElseGet(() -> unit.getOwner().tryGetAnnotationOfType(Transactional.class).orElse(null));
    }

    private static boolean startsOwnTransaction(JavaCodeUnit unit) {
        Transactional tx = transactional(unit);
        return tx != null && (tx.propagation() == Propagation.REQUIRES_NEW
                || tx.propagation() == Propagation.NOT_SUPPORTED);
    }

    private static boolean isLock(JavaCall<?> call) {
        if (call.getTargetOwner().getPackageName().startsWith(PREFIX) && call.getName().startsWith("lock")) {
            return true;
        }
        return call.getTarget().getRawParameterTypes().stream().anyMatch(type -> LOCK_MODE.equals(type.getName()));
    }

    /** El metodo llamado y, si es de una interfaz, sus implementaciones (por nombre y aridad). */
    private static List<JavaCodeUnit> resolve(JavaCall<?> call) {
        JavaClass owner = call.getTargetOwner();
        if (!owner.getPackageName().startsWith(PREFIX)) {
            return List.of();
        }
        Set<JavaClass> scope = new LinkedHashSet<>();
        scope.add(owner);
        scope.addAll(owner.getAllSubclasses());
        scope.addAll(owner.getAllRawSuperclasses());
        scope.addAll(owner.getAllRawInterfaces());
        int arity = call.getTarget().getRawParameterTypes().size();
        List<JavaCodeUnit> found = new ArrayList<>();
        for (JavaClass candidate : scope) {
            if (!candidate.getPackageName().startsWith(PREFIX)) {
                continue;
            }
            for (JavaCodeUnit unit : candidate.getCodeUnits()) {
                if (unit.getName().equals(call.getName()) && unit.getRawParameterTypes().size() == arity) {
                    found.add(unit);
                }
            }
        }
        return found;
    }

    /** Las lambdas de un metodo son metodos sinteticos de su clase, sin llamada visible. */
    private static List<JavaCodeUnit> lambdasOf(JavaCodeUnit unit) {
        String prefix = "lambda$" + ("<init>".equals(unit.getName()) ? "new" : unit.getName()) + "$";
        List<JavaCodeUnit> lambdas = new ArrayList<>();
        for (JavaCodeUnit candidate : unit.getOwner().getCodeUnits()) {
            if (candidate.getName().startsWith(prefix)) {
                lambdas.add(candidate);
            }
        }
        return lambdas;
    }

    /** La cadena mas corta de llamadas hasta un lock, o null si ninguna llega. */
    private static List<String> pathToLock(JavaCodeUnit root) {
        Map<JavaCodeUnit, JavaCodeUnit> parent = new HashMap<>();
        Deque<JavaCodeUnit> queue = new ArrayDeque<>();
        parent.put(root, null);
        queue.add(root);
        while (!queue.isEmpty()) {
            JavaCodeUnit current = queue.poll();
            for (JavaCall<?> call : current.getCallsFromSelf()) {
                if (isLock(call)) {
                    List<String> chain = new ArrayList<>();
                    for (JavaCodeUnit step = current; step != null; step = parent.get(step)) {
                        chain.add(label(step));
                    }
                    Collections.reverse(chain);
                    chain.add(call.getTargetOwner().getSimpleName() + "." + call.getName());
                    return chain;
                }
                for (JavaCodeUnit next : resolve(call)) {
                    if (!parent.containsKey(next) && !startsOwnTransaction(next)) {
                        parent.put(next, current);
                        queue.add(next);
                    }
                }
            }
            for (JavaCodeUnit lambda : lambdasOf(current)) {
                if (!parent.containsKey(lambda)) {
                    parent.put(lambda, current);
                    queue.add(lambda);
                }
            }
        }
        return null;
    }

    private static String label(JavaCodeUnit unit) {
        return unit.getOwner().getSimpleName() + "." + unit.getName();
    }
}
