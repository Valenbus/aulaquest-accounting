package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The list of known targets is written by hand: this keeps it complete (review of #592). */
class ServiceTargetTest {

    @Test
    @DisplayName("knownTargets lists every ServiceTarget constant, so its series exist from startup")
    void knownTargetsListsEveryConstant() throws IllegalAccessException {
        Set<ServiceTarget> constants = new HashSet<>();
        for (Field field : ServiceTarget.class.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (field.getType() == ServiceTarget.class && Modifier.isPublic(modifiers)
                    && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)) {
                constants.add((ServiceTarget) field.get(null));
            }
        }

        assertEquals(constants, Set.copyOf(ServiceTarget.knownTargets()));
    }
}
