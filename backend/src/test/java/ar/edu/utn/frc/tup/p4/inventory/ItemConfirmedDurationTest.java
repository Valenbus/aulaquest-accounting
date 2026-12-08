package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What ITEM_CONFIRMED says about the duration of a time based boost (tpi-accounting#447): the
 * valid range, what is not a duration, and when the message is a time based item.
 */
class ItemConfirmedDurationTest {

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"1", "60", "525600"})
    @DisplayName("a whole number from 1 to 525600 is a valid duration, edges included")
    void aWholeNumberInRangeIsValid(String duration) throws Exception {
        ItemConfirmed confirmed = confirmed("null", duration);

        assertTrue(confirmed.durationMinutesValid());
        assertEquals(Integer.valueOf(duration), confirmed.validDurationMinutes());
        assertTrue(confirmed.timeBased());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "525601", "2147483648", "1.5", "60.0", "\"60\"", "true", "{}", "[60]"})
    @DisplayName("zero, a negative, one over the limit, a decimal, text, a boolean, an object or an array are not")
    void anythingElseIsNotAValidDuration(String duration) throws Exception {
        ItemConfirmed confirmed = confirmed("null", duration);

        assertFalse(confirmed.durationMinutesValid());
        assertTrue(confirmed.durationPresent(), "it is still a time based message: it is answered, not dropped");
        assertTrue(confirmed.timeBased());
        assertThrows(IllegalArgumentException.class, confirmed::validDurationMinutes);
    }

    @Test
    @DisplayName("the limit is one year of minutes, in one constant")
    void theLimitIsOneYear() {
        assertEquals(365 * 24 * 60, ItemConfirmed.MAX_DURATION_MINUTES);
    }

    @Test
    @DisplayName("an absent or null duration is not a time based item and has nothing to store")
    void noDurationMeansNoTimeBasedItem() throws Exception {
        ItemConfirmed explicitNull = confirmed("2", "null");
        ItemConfirmed absent = mapper.readValue(
                "{\"student_id\":\"s\",\"order_id\":\"o\",\"effect\":\"BOOST_XP\",\"max_charges\":2}",
                ItemConfirmed.class);

        for (ItemConfirmed message : new ItemConfirmed[] {explicitNull, absent}) {
            assertFalse(message.durationPresent());
            assertFalse(message.timeBased());
            assertTrue(message.durationMinutesValid());
            assertNull(message.validDurationMinutes());
        }
    }

    @Test
    @DisplayName("with max_charges and a duration it is not a time based item: both modes together")
    void chargesAndDurationTogetherAreNotTimeBased() throws Exception {
        ItemConfirmed both = confirmed("2", "60");

        assertTrue(both.durationPresent());
        assertFalse(both.timeBased());
    }

    @Test
    @DisplayName("neither max_charges nor a duration is not a time based item")
    void neitherIsNotTimeBased() throws Exception {
        assertFalse(confirmed("null", "null").timeBased());
    }

    private ItemConfirmed confirmed(String maxCharges, String duration) throws Exception {
        return mapper.readValue("{\"student_id\":\"s\",\"course_id\":\"c\",\"order_id\":\"o\","
                + "\"catalog_item_id\":\"42\",\"item_name\":\"Boost\",\"item_type\":\"BOOST_XP\","
                + "\"effect\":\"BOOST_XP\",\"max_charges\":" + maxCharges + ",\"duration_minutes\":" + duration
                + ",\"multiplier\":1.5}", ItemConfirmed.class);
    }
}
