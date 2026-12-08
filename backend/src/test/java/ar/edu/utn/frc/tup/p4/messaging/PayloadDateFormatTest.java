package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreatedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventPayload;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Las fechas dentro de los payloads que van al outbox viajan como texto
 * ISO-8601, igual que el timestamp del sobre. Los dominios arman esos payloads
 * con el ObjectMapper comun, asi que este test usa ese mismo mapper.
 */
class PayloadDateFormatTest {

    private static final Instant WHEN = Instant.parse("2026-09-06T14:33:02Z");

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    private void assertIsoText(JsonNode json, String field) {
        assertTrue(json.get(field).isTextual(), field + " tiene que viajar como texto, no como numero epoch");
        assertEquals(WHEN, Instant.parse(json.get(field).asText()), field + " es una fecha ISO-8601");
    }

    @Test
    @DisplayName("HOLD_RELEASED: releasedAt viaja como texto ISO-8601")
    void holdReleasedDatesAreIsoText() throws Exception {
        HoldReleasedPayload payload = new HoldReleasedPayload("cmd-1", UUID.randomUUID(), "stu-1", "crs-1",
                "ord-1", HoldOrderType.AUCTION_BID, new BigDecimal("1800.00"), HoldStatus.RELEASED,
                HoldReleaseReason.AUCTION_LOST, WHEN);

        assertIsoText(mapper.readTree(mapper.writeValueAsString(payload)), "released_at");
    }

    @Test
    @DisplayName("HOLD_CREATED: expiresAt, createdAt y updatedAt viajan como texto ISO-8601")
    void holdCreatedDatesAreIsoText() throws Exception {
        HoldCreatedPayload payload = new HoldCreatedPayload("cmd-1", UUID.randomUUID(), "stu-1", "crs-1",
                "ord-1", HoldOrderType.DIRECT_PURCHASE, new BigDecimal("300.00"), HoldStatus.PENDING,
                WHEN, WHEN, WHEN);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(payload));

        assertIsoText(json, "expires_at");
        assertIsoText(json, "created_at");
        assertIsoText(json, "updated_at");
    }

    @Test
    @DisplayName("Ledger de monedas: createdDatetime viaja como texto ISO-8601")
    void coinLedgerDatesAreIsoText() throws Exception {
        CoinLedgerEventPayload payload = new CoinLedgerEventPayload(UUID.randomUUID(), "stu-1", "crs-1",
                UUID.randomUUID(), new BigDecimal("100.00"), new BigDecimal("400.00"),
                CoinMovementType.CHALLENGE_CREDIT, "chl-1", "Desafio aprobado", WHEN);

        assertIsoText(mapper.readTree(mapper.writeValueAsString(payload)), "created_datetime");
    }

    @Test
    @DisplayName("Una fecha ISO-8601 se vuelve a leer igual: el cambio no rompe el parseo")
    void isoDatesReadBack() throws Exception {
        HoldReleasedPayload payload = new HoldReleasedPayload("cmd-1", UUID.randomUUID(), "stu-1", "crs-1",
                "ord-1", HoldOrderType.AUCTION_BID, new BigDecimal("1800.00"), HoldStatus.RELEASED,
                HoldReleaseReason.AUCTION_LOST, WHEN);

        HoldReleasedPayload read = mapper.readValue(mapper.writeValueAsString(payload), HoldReleasedPayload.class);

        assertEquals(WHEN, read.releasedAt());
    }
}
