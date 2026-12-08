package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which multiplier of ITEM_CONFIRMED can be stored (tpi-accounting#439). The message is read
 * with the mapper of Kafka, because that mapper decides how a decimal arrives.
 */
class ItemConfirmedMultiplierTest {

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @ParameterizedTest
    @CsvSource({"1.10, 1.10", "2.75, 2.75", "2.750, 2.75", "1.01, 1.01", "2, 2.00", "1e1, 10.00",
        "9999.99, 9999.99"})
    void aValidFactorIsKeptWithTwoDecimals(String raw, String stored) throws Exception {
        ItemConfirmed confirmed = boost(",\"multiplier\":" + raw);

        assertTrue(confirmed.multiplierValid());
        assertEquals(new BigDecimal(stored), confirmed.validMultiplier());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "\"2.00\"", "true", "{}", "1", "1.00", "0.99", "0", "-2.50", "1.005",
        "10000.00", "10000", "1e400"})
    void aBoostWithAnInvalidFactorCannotBeStored(String raw) throws Exception {
        ItemConfirmed confirmed = boost(",\"multiplier\":" + raw);

        assertFalse(confirmed.multiplierValid());
        assertThrows(IllegalArgumentException.class, confirmed::validMultiplier);
    }

    @Test
    void aBoostThatDoesNotSendTheFactorCannotBeStored() throws Exception {
        assertFalse(boost("").multiplierValid());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", ",\"multiplier\":null", ",\"multiplier\":2.00", ",\"multiplier\":\"text\""})
    void anItemThatIsNotABoostIgnoresTheMultiplier(String field) throws Exception {
        ItemConfirmed confirmed = item("ABSORB_FAILURE", field);

        assertTrue(confirmed.multiplierValid());
        assertNull(confirmed.validMultiplier());
    }

    @Test
    void theEffectDecidesAndNotTheItemType() throws Exception {
        assertFalse(item("BOOST_XP", "").multiplierValid());
        assertTrue(item("boost_xp", "").multiplierValid());
    }

    private ItemConfirmed boost(String multiplierField) throws Exception {
        return item("BOOST_COINS", multiplierField);
    }

    private ItemConfirmed item(String effect, String multiplierField) throws Exception {
        return mapper.readValue("{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"order_id\":\"ord-7\","
                + "\"catalog_item_id\":\"42\",\"item_name\":\"Item\",\"item_type\":\"SHIELD\","
                + "\"effect\":\"" + effect + "\",\"max_charges\":2" + multiplierField + "}", ItemConfirmed.class);
    }
}
