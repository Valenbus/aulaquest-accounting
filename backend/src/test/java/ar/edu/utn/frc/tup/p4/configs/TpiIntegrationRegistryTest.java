package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * tpi-integration.yml is what the platform onboarding reads to grant scopes. If it misses one the
 * code uses, running the onboarding again drops it and those calls are rejected. This test keeps it
 * in step with the code: offers are the scopes of {@link ServiceScopes}, needs are the scopes of the
 * {@link ServiceTarget} constants.
 */
class TpiIntegrationRegistryTest {

    private static final Path REGISTRY = Path.of("tpi-integration.yml");
    private static final String SERVICE = "accounting-service";

    @Test
    void offersAreTheScopesTheControllersRequire() throws Exception {
        assertEquals(scopesOfServiceScopes(), registryList("offers"));
    }

    @Test
    void needsAreTheScopesTheGatewayAsksFor() throws Exception {
        assertEquals(scopesOfServiceTargets(), registryList("needs"));
    }

    private static Set<String> registryList(String key) throws IOException {
        try (Reader reader = Files.newBufferedReader(REGISTRY)) {
            Map<String, Map<String, Object>> root = new Yaml().load(reader);
            @SuppressWarnings("unchecked")
            List<String> values = (List<String>) root.get(SERVICE).get(key);
            return new TreeSet<>(values);
        }
    }

    /** The plain scope constants, without the {@code @PreAuthorize} expressions built from them. */
    private static Set<String> scopesOfServiceScopes() throws IllegalAccessException {
        Set<String> scopes = new TreeSet<>();
        for (Field field : ServiceScopes.class.getDeclaredFields()) {
            if (isPublicConstant(field, String.class)) {
                String value = (String) field.get(null);
                if (value.startsWith("accounting.")) {
                    scopes.add(value);
                }
            }
        }
        return scopes;
    }

    private static Set<String> scopesOfServiceTargets() throws IllegalAccessException {
        Set<String> scopes = new TreeSet<>();
        for (Field field : ServiceTarget.class.getDeclaredFields()) {
            if (isPublicConstant(field, ServiceTarget.class)) {
                scopes.add(((ServiceTarget) field.get(null)).scope());
            }
        }
        return scopes;
    }

    private static boolean isPublicConstant(Field field, Class<?> type) {
        int modifiers = field.getModifiers();
        return Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers) && field.getType() == type;
    }
}
