package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.OwnedInboundTypes;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.ReflectionUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El catalogo de tipos propios de entrada y los handlers dicen lo mismo: un
 * handler nuevo, o un tipo nuevo en uno existente, tiene que sumarse al
 * catalogo, o su flag apagado volveria a perder los mensajes (MSG-06).
 */
class OwnedInboundTypesTest {

    private static final String HANDLERS_PACKAGE = "ar.edu.utn.frc.tup.p4";

    @Test
    @DisplayName("Los tipos de todos los handlers, por topico, son exactamente los del catalogo")
    void catalogMatchesWhatTheHandlersDeclare() throws Exception {
        Map<String, Set<String>> declared = new HashMap<>();
        for (InboundEventHandler handler : handlers()) {
            declared.computeIfAbsent(handler.topic(), t -> new HashSet<>()).addAll(handler.eventTypes());
        }

        assertEquals(OwnedInboundTypes.all(), declared);
    }

    @Test
    @DisplayName("Un tipo ajeno, uno propio publicado y un valor nulo no son comandos propios")
    void foreignAndPublishedTypesAreNotOwned() {
        assertFalse(OwnedInboundTypes.owns("accounting.events", "SOMETHING_FROM_ANOTHER_TEAM"));
        assertFalse(OwnedInboundTypes.owns("accounting.events", "HOLD_CREATED"));
        assertFalse(OwnedInboundTypes.owns("accounting.events", null));
        assertFalse(OwnedInboundTypes.owns("unknown.topic", "HOLD_CREATE_REQUESTED"));
        assertTrue(OwnedInboundTypes.owns("accounting.events", "HOLD_CREATE_REQUESTED"));
    }

    // Los handlers se instancian sin constructor: eventTypes() solo lee
    // constantes, salvo el de challenges, que depende del flag de rectificacion.
    private static Set<InboundEventHandler> handlers() throws Exception {
        AssignableTypeFilter isHandler = new AssignableTypeFilter(InboundEventHandler.class);
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false) {
            // Sin evaluar @ConditionalOnProperty: justo los apagados importan.
            @Override
            protected boolean isCandidateComponent(MetadataReader reader) throws IOException {
                return isHandler.match(reader, getMetadataReaderFactory());
            }
        };
        Set<InboundEventHandler> handlers = new HashSet<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(HANDLERS_PACKAGE)) {
            Class<?> type = Class.forName(candidate.getBeanClassName());
            // Solo los de produccion: los de los tests son dobles.
            boolean fromTests = type.getProtectionDomain().getCodeSource().getLocation().getPath()
                    .contains("test-classes");
            if (fromTests || type.isInterface() || java.lang.reflect.Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            InboundEventHandler handler = (InboundEventHandler) Mockito.mock(type,
                    Mockito.withSettings().defaultAnswer(Mockito.CALLS_REAL_METHODS));
            if (ReflectionUtils.findField(type, "rectificationEnabled") != null) {
                ReflectionTestUtils.setField(handler, "rectificationEnabled", true);
            }
            handlers.add(handler);
        }
        assertTrue(handlers.size() >= 10, "se esperan los 10 handlers de entrada, hay " + handlers.size());
        return handlers;
    }
}
