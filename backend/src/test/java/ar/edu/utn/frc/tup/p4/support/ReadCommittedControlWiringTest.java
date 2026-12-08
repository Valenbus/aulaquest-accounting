package ar.edu.utn.frc.tup.p4.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.Extension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Falla si el control de runtime de READ COMMITTED queda desconectado sin aviso (#586). */
class ReadCommittedControlWiringTest {

    @Test
    @DisplayName("La extension corre antes de cada test: esta registrada y la autodeteccion esta prendida")
    void theGuardExtensionRuns() {
        assertTrue(ReadCommittedGuardExtension.runs() > 0, "ReadCommittedGuardExtension did not run");
        assertTrue(ServiceLoader.load(Extension.class).stream()
                .anyMatch(provider -> provider.type() == ReadCommittedGuardExtension.class));
    }

    @Test
    @DisplayName("Los tests de Spring Boot prenden el inspector con la propiedad que lee Hibernate")
    void bootTestsSetTheInspector() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/application.properties")) {
            properties.load(in);
        }
        assertEquals(ReadCommittedStatementInspector.class.getName(),
                properties.getProperty("spring.jpa.properties." + ReadCommittedStatementInspector.HIBERNATE_PROPERTY));
    }

    @Test
    @DisplayName("Todo test que arma su propio EntityManagerFactory usa las propiedades con el inspector")
    void everyOwnEntityManagerFactoryUsesTheInspector() throws IOException {
        List<Path> sources;
        try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
            sources = files.filter(path -> path.toString().endsWith(".java")).collect(Collectors.toList());
        }
        for (Path source : sources) {
            String text = Files.readString(source);
            if (text.contains("setJpaPropertyMap(") && !source.endsWith("ReadCommittedStatementInspector.java")) {
                assertTrue(text.contains("ReadCommittedStatementInspector.h2JpaProperties()"),
                        source + " builds its own EntityManagerFactory without the READ COMMITTED inspector");
            }
        }
    }
}
