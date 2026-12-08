package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lector de resources.bonuses (#585): suma los bonos, no rechaza nunca y lee como
 * ilegible todo lo que no es un arreglo de objetos con monedas de cero o más.
 */
class ChallengeBonusReaderTest {

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    private ChallengeBonusReader.Bonuses read(String json) throws Exception {
        return ChallengeBonusReader.read(mapper.readTree(json));
    }

    private ChallengeClosure closure(String bonuses) throws Exception {
        String resources = "{\"coins\":214,\"bonuses\":" + bonuses + "}";
        JsonNode payload = mapper.readTree("{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\","
                + "\"challenge_type\":\"NORMAL\",\"result\":{\"status\":\"APPROVED\"},\"resources\":" + resources + "}");
        return ChallengeClosurePayloadReader.readCompleted(new InboundEvent("challenges.events", "k",
                "123e4567-e89b-12d3-a456-426614174000", "CHALLENGE_COMPLETED", "tema-03-challenges-service",
                "2026-11-23T10:00:00Z", payload));
    }

    @Test
    @DisplayName("Ausente o null no es un error: no hay bonos")
    void absentOrNullMeansNoBonuses() {
        assertEquals(ChallengeBonusReader.NONE, ChallengeBonusReader.read(null));
        assertEquals(ChallengeBonusReader.NONE, ChallengeBonusReader.read(mapper.nullNode()));
    }

    @Test
    @DisplayName("Suma las monedas de todos los bonos")
    void addsUpEveryBonus() throws Exception {
        ChallengeBonusReader.Bonuses bonuses = read(
                "[{\"type\":\"DAILY_GOAL\",\"coins\":100,\"xp\":1},{\"type\":\"STREAK\",\"coins\":14.5}]");

        assertEquals(0, new BigDecimal("114.50").compareTo(bonuses.coins()));
        assertFalse(bonuses.unreadable());
    }

    @Test
    @DisplayName("Un arreglo vacío o con un bono de 0 monedas vale cero y no es ilegible")
    void anEmptyListOrAZeroBonusIsZero() throws Exception {
        assertEquals(0, read("[]").coins().signum());
        assertFalse(read("[]").unreadable());
        assertEquals(0, read("[{\"type\":\"X\",\"coins\":0}]").coins().signum());
        assertFalse(read("[{\"type\":\"X\",\"coins\":0}]").unreadable());
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "\"DAILY_GOAL\"", "5", "[5]", "[{\"type\":\"X\"}]", "[{\"coins\":null}]",
            "[{\"coins\":\"10\"}]", "[{\"coins\":-1}]", "[{\"coins\":1.001}]", "[{\"coins\":1},{\"coins\":-1}]"})
    @DisplayName("Lo que no es un arreglo de bonos con monedas válidas es ilegible y vale cero")
    void anythingElseIsUnreadableAndZero(String json) throws Exception {
        ChallengeBonusReader.Bonuses bonuses = read(json);

        assertTrue(bonuses.unreadable());
        assertEquals(0, bonuses.coins().signum());
    }

    @Test
    @DisplayName("En el cierre, los bonos llegan al comando y nunca vuelven inválido el payload")
    void theClosureCarriesTheBonusesAndStaysValid() throws Exception {
        ChallengeClosure good = closure("[{\"type\":\"DAILY_GOAL\",\"coins\":114}]");
        ChallengeClosure bad = closure("\"broken\"");

        assertTrue(good.isValid());
        assertEquals(0, new BigDecimal("114").compareTo(good.bonusCoins()));
        assertFalse(good.bonusesUnreadable());
        assertTrue(bad.isValid());
        assertTrue(bad.bonusesUnreadable());
        assertEquals(0, bad.bonusCoins().signum());
    }
}
