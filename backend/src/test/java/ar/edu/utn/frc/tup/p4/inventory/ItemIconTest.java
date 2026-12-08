package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemIcon;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The icon of an ITEM_CONFIRMED (tpi-accounting#390): what is kept and what is dropped. */
class ItemIconTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static JsonNode json(String value) throws Exception {
        return MAPPER.readTree(value);
    }

    @ParameterizedTest
    @CsvSource({"SHIELD, 1", "SHIELD, 4", "BOOST_XP, 1", "BOOST_XP, 3", "BOOST_COINS, 3"})
    void aShapeWithinTheTopOfItsItemTypeIsKept(String itemType, int shape) throws Exception {
        ItemIcon icon = ItemIcon.from(itemType, json(String.valueOf(shape)), null);

        assertEquals(shape, icon.shape());
        assertEquals(List.of(), icon.ignoredFields());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "SHIELD | 0", "SHIELD | 5", "BOOST_XP | 4", "BOOST_COINS | -1",
        "SHIELD | 2.5", "SHIELD | \"2\"", "SHIELD | true", "SHIELD | {}",
        "LIFE | 1", "SHIELD | 99999999999"})
    void aShapeOutOfRangeOfAnotherTypeOrOnAnItemWithoutShapesIsDropped(String itemType, String shape)
            throws Exception {
        ItemIcon icon = ItemIcon.from(itemType, json(shape), null);

        assertNull(icon.shape());
        assertEquals(List.of("icon_shape"), icon.ignoredFields());
    }

    @ParameterizedTest
    @CsvSource({"default", "azure", "amethyst", "amber", "emerald", "crimson"})
    void everyColorOfTheUiKitIsKept(String variant) throws Exception {
        ItemIcon icon = ItemIcon.from("SHIELD", null, json("\"" + variant + "\""));

        assertEquals(variant, icon.variant());
        assertEquals(List.of(), icon.ignoredFields());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"\"pink\"", "\"Azure\"", "\"\"", "3", "[\"azure\"]"})
    void aColorThatIsNotExactlyOneOfTheKitIsDropped(String variant) throws Exception {
        ItemIcon icon = ItemIcon.from("SHIELD", null, json(variant));

        assertNull(icon.variant());
        assertEquals(List.of("icon_variant"), icon.ignoredFields());
    }

    @Test
    void absentOrNullFieldsAreNoIconAndNothingToReport() throws Exception {
        assertEquals(ItemIcon.NONE, ItemIcon.from("SHIELD", null, null));
        assertEquals(ItemIcon.NONE, ItemIcon.from("SHIELD", json("null"), json("null")));
    }

    @Test
    void eachFieldIsCheckedOnItsOwn() throws Exception {
        ItemIcon icon = ItemIcon.from("SHIELD", json("9"), json("\"emerald\""));

        assertNull(icon.shape());
        assertEquals("emerald", icon.variant());
        assertEquals(List.of("icon_shape"), icon.ignoredFields());
    }
}
