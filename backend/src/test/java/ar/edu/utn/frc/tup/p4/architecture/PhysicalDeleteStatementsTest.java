package ar.edu.utn.frc.tup.p4.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * El SQL escrito a mano no lo ve ArchUnit, asi que este test lee cada fuente de src/main como
 * texto: solo dos clases escriben un borrado fisico, las dos excepciones de CLAUDE.md a la regla
 * de no borrar. La limpieza del outbox (JpaOutboxEventRepository) y la retencion de auditoria
 * (JdbcAuditRetentionPurger). Mira el archivo entero, no solo el comienzo de un literal: un
 * DELETE ... FROM (tambien DELETE t FROM, en cualquier caso), un TRUNCATE o un DROP TABLE en un
 * literal, un text block o un comentario cuentan. Limite: un SQL partido para esquivarlo
 * ("DELE" + "TE") no se ve (docs/architecture-rules.md).
 */
class PhysicalDeleteStatementsTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");
    private static final Pattern DELETE_STATEMENT =
            Pattern.compile("\\bDELETE\\s+(?:\\w+\\s+)?FROM\\b", Pattern.CASE_INSENSITIVE);
    // En mayusculas: en minusculas, truncate es un nombre de metodo comun y no SQL.
    private static final Pattern DESTRUCTIVE_DDL = Pattern.compile("\\bTRUNCATE\\b|\\bDROP\\s+TABLE\\b");
    private static final Set<String> ALLOWED = Set.of("JpaOutboxEventRepository.java", "JdbcAuditRetentionPurger.java");

    @Test
    void onlyTheTwoDocumentedExceptionsWriteADelete() throws IOException {
        Set<String> deleters = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(MAIN_SOURCES)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String code = Files.readString(source, StandardCharsets.UTF_8);
                if (DELETE_STATEMENT.matcher(code).find() || DESTRUCTIVE_DDL.matcher(code).find()) {
                    deleters.add(source.getFileName().toString());
                }
            }
        }

        assertEquals(new TreeSet<>(ALLOWED), deleters,
                "A physical DELETE is an exception of CLAUDE.md: only the outbox cleanup and the audit retention");
    }

    @Test
    void thePatternsSeeTheVariantsTheyClaimToSee() {
        for (String sql : new String[] {"delete from t", "x = \"... DELETE t FROM t JOIN u\"", "DELETE\n  FROM t"}) {
            assertEquals(true, DELETE_STATEMENT.matcher(sql).find(), sql);
        }
        assertEquals(true, DESTRUCTIVE_DDL.matcher("TRUNCATE TABLE x").find());
        assertEquals(true, DESTRUCTIVE_DDL.matcher("DROP TABLE x").find());
        assertEquals(false, DESTRUCTIVE_DDL.matcher("truncate(reason)").find());
        assertEquals(false, DELETE_STATEMENT.matcher("the audit tables have no DELETE triggers").find());
    }
}
