package ar.edu.utn.frc.tup.p4.catalog;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogEntry;
import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogEntry.IntegerRules;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Forces a manual bump of CATALOG_VERSION whenever the declared list changes
 * (CONTRATOS_PARAMETROS_DINAMICOS 5.8 and 6.5): the pair below is the last
 * published snapshot. Changing the list means updating BOTH constants.
 */
class ParameterCatalogVersionGuardTest {

    /** Version that goes with {@link #SNAPSHOT}. */
    private static final long SNAPSHOT_VERSION = 5L;

    /** The declared list serialized as published with SNAPSHOT_VERSION. */
    private static final String SNAPSHOT = "[{\"param_key\":\"t08.holds.direct_purchase_ttl_seconds\","
            + "\"name\":\"TTL de la compra directa\",\"description\":\"Segundos que vive la reserva de monedas "
            + "de una compra directa antes de vencer\",\"parameter_type\":\"SYSTEM\",\"scope\":\"ORGANIZATION\",\"value_type\":\"INTEGER\","
            + "\"default_value\":300,\"validation_rules\":{\"min\":60,\"max\":86400},\"readiness\":\"READY\"},"
            + "{\"param_key\":\"t08.holds.auction_max_ttl_seconds\",\"name\":\"TTL maximo de una subasta\","
            + "\"description\":\"Tope en segundos del vencimiento de la reserva de una puja de subasta\","
            + "\"parameter_type\":\"SYSTEM\",\"scope\":\"ORGANIZATION\",\"value_type\":\"INTEGER\",\"default_value\":1382400,"
            + "\"validation_rules\":{\"min\":300,\"max\":2592000},\"readiness\":\"READY\"},"
            + "{\"param_key\":\"t08.holds.collective_max_ttl_seconds\",\"name\":\"TTL maximo de una meta colectiva\","
            + "\"description\":\"Tope en segundos del vencimiento de la reserva de una compra colectiva\","
            + "\"parameter_type\":\"SYSTEM\",\"scope\":\"ORGANIZATION\",\"value_type\":\"INTEGER\",\"default_value\":5443200,"
            + "\"validation_rules\":{\"min\":300,\"max\":7776000},\"readiness\":\"READY\"},"
            + "{\"param_key\":\"t08.coin_grants.max_amount\",\"name\":\"Tope de monedas por ajuste\","
            + "\"description\":\"Maximo de monedas que una persona puede acreditar o descontar a cada alumno "
            + "en un ajuste manual\",\"parameter_type\":\"SYSTEM\",\"scope\":\"ORGANIZATION\",\"value_type\":\"INTEGER\","
            + "\"default_value\":1000000,\"validation_rules\":{\"min\":1,\"max\":1000000},"
            + "\"readiness\":\"READY\"}]";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Test
    @DisplayName("The list changed: raise CATALOG_VERSION and update the snapshot of this test")
    void listChangeRequiresVersionBump() throws Exception {
        String current = mapper.writeValueAsString(ParameterCatalog.declared());

        assertEquals(SNAPSHOT, current,
                "The declared list changed: raise ParameterCatalog.CATALOG_VERSION and update SNAPSHOT");
        assertEquals(SNAPSHOT_VERSION, ParameterCatalog.CATALOG_VERSION,
                "CATALOG_VERSION and the guarded snapshot must move together");
    }

    @Test
    @DisplayName("The declared list satisfies the contract rules Backoffice enforces")
    void declaredListIsValid() {
        assertEquals(List.of(), ParameterCatalog.problemsOf(ParameterCatalog.declared()));
        assertEquals(4, ParameterCatalog.declared().size());
        assertEquals("T08_ACCOUNTING", ParameterCatalog.OWNER_MICROSERVICE);
    }

    @Test
    @DisplayName("Reserved PAR-/SYS- keys, other owners' prefixes and bad defaults are rejected")
    void invalidEntriesAreRejected() {
        assertTrue(rejects(entry("PAR-30", 5)));
        assertTrue(rejects(entry("SYS-01", 5)));
        assertTrue(rejects(entry("t10.unit.characters_limit", 5)));
        assertTrue(rejects(entry("t08.holds." + "x".repeat(45), 5)));
        assertTrue(rejects(entry("t08.holds.bad key", 5)));
        assertTrue(rejects(entry("t08.holds.default_out_of_range", 5_000)));
        // A PLATFORM value would apply to every organization: Accounting declares none.
        assertTrue(rejects(new ParameterCatalogEntry("t08.holds.platform", "Name", "Description", "SYSTEM",
                "PLATFORM", "INTEGER", 5, new IntegerRules(1, 1_000), "PLANNED")));
        assertEquals(List.of(), ParameterCatalog.problemsOf(List.of(entry("t08.holds.ok", 5))));
        assertTrue(rejects(entry("t08.holds.ok", 5), entry("t08.holds.ok", 6)));
    }

    @Test
    @DisplayName("Each default equals the real value of its app.holds property")
    void defaultsMatchApplicationProperties() throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            properties.load(in);
        }
        assertEquals(defaultOf("t08.holds.direct_purchase_ttl_seconds"),
                Long.parseLong(properties.getProperty("app.holds.direct-purchase-ttl-seconds")));
        assertEquals(defaultOf("t08.holds.auction_max_ttl_seconds"),
                Long.parseLong(properties.getProperty("app.holds.auction-max-ttl-seconds")));
        assertEquals(defaultOf("t08.holds.collective_max_ttl_seconds"),
                Long.parseLong(properties.getProperty("app.holds.collective-max-ttl-seconds")));
    }

    private static long defaultOf(String key) {
        return ParameterCatalog.declared().stream().filter(entry -> entry.paramKey().equals(key))
                .map(entry -> ((Number) entry.defaultValue()).longValue()).findFirst().orElseThrow();
    }

    private static boolean rejects(ParameterCatalogEntry... entries) {
        return !ParameterCatalog.problemsOf(List.of(entries)).isEmpty();
    }

    private static ParameterCatalogEntry entry(String key, long defaultValue) {
        return new ParameterCatalogEntry(key, "Name", "Description", "SYSTEM", "ORGANIZATION", "INTEGER", defaultValue,
                new IntegerRules(1, 1_000), "PLANNED");
    }
}
