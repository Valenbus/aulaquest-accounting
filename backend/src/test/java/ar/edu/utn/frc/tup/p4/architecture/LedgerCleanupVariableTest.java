package ar.edu.utn.frc.tup.p4.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * El trigger BEFORE DELETE de coins_ledgers y lives_ledgers deja pasar un borrado solo si la
 * conexion prendio la variable de sesion accounting_ledger_cleanup, y el BEFORE UPDATE no deja
 * pasar nada (V20261117184244__ledgers_db_immutability.sql). Dos controles, sobre el texto de las
 * fuentes porque el SQL a mano no lo ve ArchUnit (igual que PhysicalDeleteStatementsTest):
 *
 * <ul>
 *   <li>Nada de lo que se despliega nombra la variable: ni el codigo de src/main/java, ni un recurso
 *   de src/main/resources (un SQL, una propiedad), ni un archivo de .compose, de .tpi/platform (el
 *   compose de la plataforma) o de .github (la CI). Si lo hiciera, podria
 *   borrar un asiento sin que la base lo frene. Solo se exceptuan las migraciones de
 *   src/main/resources/db/migration, que crean los triggers que la leen.</li>
 *   <li>Un test borra asientos solo con LedgerCleanup. Un DELETE o un UPDATE escrito directo sobre
 *   un ledger falla contra MySQL, y sin este control recien se ve al correr ese test. Las unicas
 *   excepciones son las de {@link #DIRECT_WRITES_ALLOWED}, cada una con su motivo.</li>
 * </ul>
 *
 * <p>Limite: un SQL partido, armado en tiempo de ejecucion o con alias
 * ({@code DELETE l FROM coins_ledgers l}) no se ve. TRUNCATE y DROP TABLE no disparan el trigger
 * de DELETE y este control no los busca: ningun test los usa sobre un ledger, y frenarlos en la
 * base queda en manos de los permisos del usuario, no de los triggers. Las excepciones de
 * {@link #DIRECT_WRITES_ALLOWED} eximen el archivo entero: un DELETE nuevo en uno de ellos no se
 * ve.</p>
 */
class LedgerCleanupVariableTest {

    private static final Path MAIN_SOURCES = Path.of("src", "main", "java");
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");
    private static final Path MIGRATIONS = MAIN_RESOURCES.resolve(Path.of("db", "migration"));
    private static final Path COMPOSE = Path.of(".compose");
    private static final Path PLATFORM = Path.of(".tpi", "platform");
    private static final Path CI = Path.of(".github");
    private static final Path TEST_SOURCES = Path.of("src", "test", "java");
    private static final String VARIABLE = "accounting_ledger_cleanup";

    /** Un DELETE o un UPDATE de un ledger dentro de un literal, en cualquier caso. */
    private static final Pattern DIRECT_WRITE = Pattern.compile(
            "\\b(?:DELETE\\s+FROM|UPDATE)\\s+`?(?:coins|lives)_ledgers\\b", Pattern.CASE_INSENSITIVE);

    /** Lo que va justo antes del literal cuando el borrado pasa por el helper. */
    private static final Pattern THROUGH_CLEANUP = Pattern.compile("LedgerCleanup\\.delete\\(\\s*\\w+\\s*,\\s*\"$");

    /** Archivos de test que escriben un ledger directo, a proposito, por su ruta bajo src/test/java. */
    private static final Map<String, String> DIRECT_WRITES_ALLOWED = Map.of(
            "ar/edu/utn/frc/tup/p4/coins/integration/CoinsLedgerEdgeCasesMySqlIntegrationTest.java",
            "prueba que la base rechaza el UPDATE y el DELETE directos",
            "ar/edu/utn/frc/tup/p4/coins/CoinsLedgerPersistenceTest.java",
            "corre sobre H2, que no tiene los triggers, y fija created_datetime de un asiento para ordenar");

    /** Este mismo archivo nombra las sentencias en sus patrones y su javadoc. */
    private static final String THIS_FILE = "ar/edu/utn/frc/tup/p4/architecture/LedgerCleanupVariableTest.java";

    @Test
    void noProductionSourceNamesTheLedgerCleanupVariable() throws IOException {
        List<Path> deployed = new ArrayList<>(javaSources(MAIN_SOURCES));
        deployed.addAll(files(MAIN_RESOURCES).stream().filter(path -> !path.startsWith(MIGRATIONS)).toList());
        deployed.addAll(files(COMPOSE));
        deployed.addAll(files(PLATFORM));
        deployed.addAll(files(CI));
        List<String> offenders = deployed.stream()
                .filter(source -> read(source).toLowerCase(Locale.ROOT).contains(VARIABLE))
                .map(source -> source.toString().replace('\\', '/'))
                .sorted()
                .toList();

        assertEquals(List.of(), offenders, "only the test cleanup may enable a ledger delete");
    }

    @Test
    void everyAllowedDirectWriteStillExists() {
        List<String> missing = DIRECT_WRITES_ALLOWED.keySet().stream()
                .filter(path -> !Files.isRegularFile(TEST_SOURCES.resolve(path)))
                .sorted()
                .toList();

        assertEquals(List.of(), missing, "an exception of DIRECT_WRITES_ALLOWED names a file that no longer exists");
    }

    @Test
    void testsWriteTheLedgersOnlyThroughLedgerCleanup() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path source : javaSources(TEST_SOURCES)) {
            String path = relative(TEST_SOURCES, source);
            if (DIRECT_WRITES_ALLOWED.containsKey(path) || THIS_FILE.equals(path)) {
                continue;
            }
            String code = read(source);
            Matcher write = DIRECT_WRITE.matcher(code);
            while (write.find()) {
                String before = code.substring(Math.max(0, write.start() - 120), write.start());
                if (!THROUGH_CLEANUP.matcher(before).find()) {
                    offenders.add(path + ":" + lineOf(code, write.start()) + " " + write.group());
                }
            }
        }
        offenders.sort(null);

        assertEquals(List.of(), offenders,
                "a test deletes ledger entries with LedgerCleanup.delete; a direct DELETE or UPDATE fails on MySQL");
    }

    private static List<Path> javaSources(Path root) throws IOException {
        try (Stream<Path> sources = Files.walk(root)) {
            return sources.filter(path -> path.toString().endsWith(".java")).toList();
        }
    }

    private static List<Path> files(Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).toList();
        }
    }

    private static String relative(Path root, Path source) {
        return root.relativize(source).toString().replace('\\', '/');
    }

    private static int lineOf(String code, int offset) {
        int line = 1;
        for (int index = 0; index < offset; index++) {
            if (code.charAt(index) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static String read(Path source) {
        try {
            return Files.readString(source, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalStateException("Cannot read " + source, error);
        }
    }
}
