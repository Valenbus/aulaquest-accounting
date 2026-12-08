package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * docs/app_doc/feature-flags.md is where people look when something "does not arrive". A row for a
 * property the code does not read sends them after a switch that does nothing (it happened with a
 * legacy-organization window removed from the code and kept in the catalog). Every flag in the first
 * column of a table must be a key of an application*.properties or be read by the code (a flag with
 * {@code matchIfMissing} and no line in the properties).
 */
class FeatureFlagsCatalogTest {

    private static final Path CATALOG = Path.of("docs/app_doc/feature-flags.md");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path MAIN_SOURCES = Path.of("src/main/java");
    private static final Pattern FLAG_ROW = Pattern.compile("^\\| `([a-zA-Z0-9._-]+)`", Pattern.MULTILINE);

    @Test
    void everyDocumentedFlagExistsInTheCode() throws IOException {
        Set<String> flags = documentedFlags();
        assertFalse(flags.isEmpty(), "No flag rows found in " + CATALOG);

        Set<String> keys = propertyKeys();
        String sources = mainSources();
        List<String> missing = new ArrayList<>();
        for (String flag : flags) {
            if (!keys.contains(flag) && !sources.contains(flag)) {
                missing.add(flag);
            }
        }
        assertTrue(missing.isEmpty(), CATALOG + " documents flags the code does not have: " + missing);
    }

    private static Set<String> documentedFlags() throws IOException {
        Matcher matcher = FLAG_ROW.matcher(Files.readString(CATALOG));
        Set<String> flags = new TreeSet<>();
        while (matcher.find()) {
            flags.add(matcher.group(1));
        }
        return flags;
    }

    private static Set<String> propertyKeys() throws IOException {
        Set<String> keys = new TreeSet<>();
        try (Stream<Path> files = Files.list(RESOURCES)) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("application.*\\.properties")).toList()) {
                for (String line : Files.readAllLines(file)) {
                    int equals = line.indexOf('=');
                    if (!line.startsWith("#") && equals > 0) {
                        keys.add(line.substring(0, equals).trim());
                    }
                }
            }
        }
        return keys;
    }

    private static String mainSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN_SOURCES)) {
            return files.filter(p -> p.toString().endsWith(".java")).map(FeatureFlagsCatalogTest::read)
                    .collect(Collectors.joining("\n"));
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + file, e);
        }
    }
}
