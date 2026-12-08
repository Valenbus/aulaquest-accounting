package ar.edu.utn.frc.tup.p4.services.audit;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AuditLogger es el unico que escribe en accounting.audit: ninguna otra clase
 * de src/main pide ese logger por su cuenta, ni con getLogger ni con
 * {@code @Slf4j(topic = ...)}. Un logger propio saltea el formato unico y, con
 * el topic de Lombok, manda a la auditoria cualquier log tecnico de la clase.
 */
class AuditLoggerSingleWriterTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");
    /** El nombre del logger como literal, o la constante de AuditLogger usada desde afuera. */
    private static final Pattern OWN_AUDIT_LOGGER =
            Pattern.compile("\"accounting\\.audit\"|AuditLogger\\.LOGGER_NAME");

    // Sin lista de excepciones: las ultimas, las lineas provisorias de vidas, se
    // migraron el 2026-10-07 (docs/observability/audit.md).
    @Test
    void onlyAuditLoggerNamesTheAuditLogger() throws IOException {
        Set<String> offenders = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(MAIN_SOURCES)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String name = source.getFileName().toString();
                if (!"AuditLogger.java".equals(name)
                        && OWN_AUDIT_LOGGER.matcher(Files.readString(source, StandardCharsets.UTF_8)).find()) {
                    offenders.add(name);
                }
            }
        }

        assertTrue(offenders.isEmpty(),
                "Only AuditLogger may write to accounting.audit; use AuditLogger.record or recordNow: " + offenders);
    }
}
