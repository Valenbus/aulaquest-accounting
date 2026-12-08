package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.controllers.accounts.CourseEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.accounts.PlatformEconomyController;
import ar.edu.utn.frc.tup.p4.controllers.coins.CoinGrantOrganizationController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesReconciliationController;
import ar.edu.utn.frc.tup.p4.shared.AnalyticRead;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.GetMapping;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SCALE-04 (#528): the teacher and admin reads that walk a whole cohort or organization share the
 * limit of AnalyticReadLimiter, and only reads do. A new read of that kind is added here and marked.
 */
class AnalyticReadEndpointsTest {

    /** The controllers with an analytic read, and every route of theirs that is one. */
    private static final List<Class<?>> CONTROLLERS = List.of(CourseEconomyController.class,
            PlatformEconomyController.class, CoinGrantOrganizationController.class,
            CoinsReconciliationController.class, LivesReconciliationController.class);

    private static final Set<String> ANALYTIC = Set.of(
            "CourseEconomyController.summary", "CourseEconomyController.studentSummary",
            "CourseEconomyController.timeline", "CourseEconomyController.movements",
            "PlatformEconomyController.summary",
            "CoinGrantOrganizationController.entries",
            "CoinsReconciliationController.cohortReport",
            "LivesReconciliationController.cohortReport");

    @Test
    void theAnalyticReadsAreExactlyTheseAndAllAreGets() {
        Set<String> marked = new TreeSet<>();
        for (Class<?> controller : CONTROLLERS) {
            for (Method method : controller.getDeclaredMethods()) {
                if (method.isAnnotationPresent(AnalyticRead.class)) {
                    assertTrue(method.isAnnotationPresent(GetMapping.class),
                            name(method) + " limits a route that is not a read");
                    marked.add(name(method));
                }
            }
        }

        assertEquals(new TreeSet<>(ANALYTIC), marked);
    }

    @Test
    void everyListedReadExists() {
        Set<String> declared = CONTROLLERS.stream()
                .flatMap(controller -> Arrays.stream(controller.getDeclaredMethods()))
                .map(AnalyticReadEndpointsTest::name)
                .collect(Collectors.toSet());

        assertTrue(declared.containsAll(ANALYTIC), "missing: " + ANALYTIC.stream()
                .filter(name -> !declared.contains(name)).toList());
    }

    private static String name(Method method) {
        return method.getDeclaringClass().getSimpleName() + "." + method.getName();
    }
}
