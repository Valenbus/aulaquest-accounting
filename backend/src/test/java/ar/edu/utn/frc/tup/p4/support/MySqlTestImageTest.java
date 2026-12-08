package ar.edu.utn.frc.tup.p4.support;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Los tests corren contra la misma version de MySQL que despliega la plataforma
 * (#530, TEST-06). Si la plataforma cambia de version, este test pide cambiar
 * MySqlTestImage en el mismo PR.
 */
class MySqlTestImageTest {

    private static final Path PLATFORM_DATABASE = Path.of(".tpi", "platform", "db", "mysql.yml");
    private static final Pattern IMAGE = Pattern.compile("^\\s*image:\\s*(\\S+)\\s*$");

    @Test
    void theTestsUseTheMySqlVersionThePlatformDeploys() throws IOException {
        List<String> images = Files.readAllLines(PLATFORM_DATABASE, StandardCharsets.UTF_8).stream()
                .map(IMAGE::matcher)
                .filter(Matcher::matches)
                .map(matcher -> matcher.group(1))
                .toList();

        assertEquals(List.of(MySqlTestImage.NAME), images,
                "MySqlTestImage must match the image of " + PLATFORM_DATABASE);
    }
}
