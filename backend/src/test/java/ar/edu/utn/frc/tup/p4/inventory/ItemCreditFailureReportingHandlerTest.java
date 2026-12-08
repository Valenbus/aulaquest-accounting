package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderItemMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderRevokedException;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemCreditFailureReportingHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * The answer to Market when an ITEM_CONFIRMED cannot be credited: a business failure is answered
 * with ITEM_CREDIT_FAILED, anything else goes up as before.
 */
class ItemCreditFailureReportingHandlerTest {

    private static final String EVENT = "evt-1";
    private static final String TYPE = "ITEM_CONFIRMED";
    private static final String PRODUCER = "market-service";
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

    private final ItemConfirmedHandler delegate = mock(ItemConfirmedHandler.class);
    private final ItemCreditFailureReporter reporter = mock(ItemCreditFailureReporter.class);
    private final ItemCreditFailureReportingHandler handler =
            new ItemCreditFailureReportingHandler(delegate, reporter);

    @Test
    @DisplayName("an item that can be credited goes to the handler and nothing is answered")
    void aCreditableItemIsDelegated() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("an order that Market already revoked is answered with ORDER_REVOKED and the message is confirmed")
    void aRevokedOrderIsAnswered() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);
        doThrow(new OrderRevokedException("ord-7")).when(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.ORDER_REVOKED);
    }

    @Test
    @DisplayName("an order already credited with another item is answered with ORDER_ITEM_MISMATCH")
    void anOrderWithAnotherItemIsAnswered() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);
        doThrow(new OrderItemMismatchException("ord-7")).when(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.ORDER_ITEM_MISMATCH);
    }

    @Test
    @DisplayName("an account that does not exist is answered with ACCOUNT_NOT_FOUND and the message is confirmed")
    void aMissingAccountIsAnswered() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);
        doThrow(new AccountNotFoundException("s", "c")).when(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_NOT_FOUND);
    }

    @Test
    @DisplayName("an inactive account is answered with ACCOUNT_INACTIVE")
    void anInactiveAccountIsAnswered() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);
        doThrow(new AccountInactiveException(ACCOUNT)).when(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_INACTIVE);
    }

    @Test
    @DisplayName("a technical failure is not answered: it goes up so Kafka retries it")
    void aTechnicalFailureGoesUp() {
        ItemConfirmed confirmed = item("Escudo", "SHIELD", "ABSORB_FAILURE", 2);
        IllegalStateException failure = new IllegalStateException("database down");
        doThrow(failure).when(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> handler.handle(EVENT, TYPE, PRODUCER, confirmed));

        assertSame(failure, thrown);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("a time-based boost with a valid duration and factor is credited and nothing is answered")
    void aTimeBasedBoostIsDelegated() {
        ItemConfirmed xp = timeBased("BOOST_XP", factor(), number(60));
        ItemConfirmed coins = timeBased("BOOST_COINS", factor(), number(60));

        handler.handle(EVENT, TYPE, PRODUCER, xp);
        handler.handle(EVENT, TYPE, PRODUCER, coins);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, xp);
        verify(delegate).handle(EVENT, TYPE, PRODUCER, coins);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("the duration edges: 1 and 525600 minutes are credited, 0 and 525601 are INVALID_ITEM")
    void theDurationEdges() {
        ItemConfirmed min = timeBased("BOOST_XP", factor(), number(1));
        ItemConfirmed max = timeBased("BOOST_XP", factor(), number(ItemConfirmed.MAX_DURATION_MINUTES));
        ItemConfirmed zero = timeBased("BOOST_XP", factor(), number(0));
        ItemConfirmed over = timeBased("BOOST_XP", factor(), number(ItemConfirmed.MAX_DURATION_MINUTES + 1));

        List.of(min, max, zero, over).forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        verify(delegate).handle(EVENT, TYPE, PRODUCER, min);
        verify(delegate).handle(EVENT, TYPE, PRODUCER, max);
        verify(reporter).report(EVENT, TYPE, PRODUCER, zero, ItemCreditFailureReason.INVALID_ITEM);
        verify(reporter).report(EVENT, TYPE, PRODUCER, over, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("a duration that is a decimal, text or a negative is answered with INVALID_ITEM, never the DLT")
    void anInvalidDurationIsInvalid() {
        JsonNodeFactory json = JsonNodeFactory.instance;
        List<ItemConfirmed> invalid = List.of(timeBased("BOOST_XP", factor(), json.numberNode(1.5d)),
                timeBased("BOOST_XP", factor(), json.textNode("60")),
                timeBased("BOOST_XP", factor(), number(-5)),
                timeBased("BOOST_XP", factor(), json.booleanNode(true)));

        invalid.forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        invalid.forEach(item -> verify(reporter).report(EVENT, TYPE, PRODUCER, item, ItemCreditFailureReason.INVALID_ITEM));
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a time-based item that is not a boost is answered with INVALID_ITEM")
    void aTimeBasedItemThatIsNotABoostIsInvalid() {
        ItemConfirmed shield = timeBased("ABSORB_FAILURE", null, number(60));

        handler.handle(EVENT, TYPE, PRODUCER, shield);

        verify(reporter).report(EVENT, TYPE, PRODUCER, shield, ItemCreditFailureReason.INVALID_ITEM);
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a time-based boost without a valid factor is answered with INVALID_ITEM")
    void aTimeBasedBoostWithoutAFactorIsInvalid() {
        ItemConfirmed noFactor = timeBased("BOOST_XP", null, number(60));
        ItemConfirmed lowFactor = timeBased("BOOST_XP", JsonNodeFactory.instance.numberNode(1), number(60));

        handler.handle(EVENT, TYPE, PRODUCER, noFactor);
        handler.handle(EVENT, TYPE, PRODUCER, lowFactor);

        verify(reporter).report(EVENT, TYPE, PRODUCER, noFactor, ItemCreditFailureReason.INVALID_ITEM);
        verify(reporter).report(EVENT, TYPE, PRODUCER, lowFactor, ItemCreditFailureReason.INVALID_ITEM);
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("charges and a duration together are answered with INVALID_ITEM")
    void bothModesTogetherAreInvalid() {
        ItemConfirmed both = new ItemConfirmed("s", "c", "ord-7", "cat-42", "Boost", "BOOST_XP", "BOOST_XP", 2,
                "ALL", null, null, null, factor(), number(60), BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, both);

        verify(reporter).report(EVENT, TYPE, PRODUCER, both, ItemCreditFailureReason.INVALID_ITEM);
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("without charges and without a duration it is INVALID_ITEM, no longer UNSUPPORTED_ITEM_MODE")
    void neitherModeIsInvalid() {
        ItemConfirmed neither = timeBased("BOOST_XP", factor(), null);

        handler.handle(EVENT, TYPE, PRODUCER, neither);

        verify(reporter).report(EVENT, TYPE, PRODUCER, neither, ItemCreditFailureReason.INVALID_ITEM);
        verify(reporter, never()).report(any(), any(), any(), any(), eq(ItemCreditFailureReason.UNSUPPORTED_ITEM_MODE));
    }

    @Test
    @DisplayName("a time-based boost ignores its consumption rule, even one that is not valid")
    void aTimeBasedBoostIgnoresItsConsumptionRule() {
        ItemConfirmed odd = new ItemConfirmed("s", "c", "ord-7", "cat-42", "Boost", "BOOST_XP", "BOOST_XP", null,
                "ALL", null, null, JsonNodeFactory.instance.textNode("CONSUME_ON_FRIDAYS"), factor(), number(60), BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, odd);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, odd);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("usable_in_exams absent, null or not a boolean is answered with INVALID_ITEM, never the DLT")
    void aUsableInExamsThatIsNotABooleanIsInvalid() {
        List<JsonNode> values = new ArrayList<>();
        values.add(null);
        values.add(JsonNodeFactory.instance.nullNode());
        values.add(JsonNodeFactory.instance.textNode("true"));
        values.add(number(1));
        values.add(JsonNodeFactory.instance.objectNode());
        List<ItemConfirmed> invalid = values.stream().map(ItemCreditFailureReportingHandlerTest::withExams).toList();

        invalid.forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        invalid.forEach(item -> verify(reporter).report(EVENT, TYPE, PRODUCER, item, ItemCreditFailureReason.INVALID_ITEM));
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("usable_in_exams false is a valid item: it is credited")
    void anItemNotUsableInExamsIsDelegated() {
        ItemConfirmed confirmed = withExams(BooleanNode.FALSE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);
        verify(reporter, never()).report(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("an item name longer than the column is answered with INVALID_ITEM")
    void aTooLongNameIsInvalid() {
        ItemConfirmed confirmed = item("x".repeat(51), "SHIELD", "ABSORB_FAILURE", 2);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a name, type and effect exactly at the limit are credited")
    void theLimitsAreInclusive() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "ord-7", "c".repeat(36), "n".repeat(50),
                "t".repeat(50), "e".repeat(50), 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("a missing or blank effect is answered with INVALID_ITEM")
    void aMissingEffectIsInvalid() {
        ItemConfirmed noEffect = item("Escudo", "SHIELD", null, 2);
        ItemConfirmed blankEffect = item("Escudo", "SHIELD", "  ", 2);

        handler.handle(EVENT, TYPE, PRODUCER, noEffect);
        handler.handle(EVENT, TYPE, PRODUCER, blankEffect);

        verify(reporter).report(EVENT, TYPE, PRODUCER, noEffect, ItemCreditFailureReason.INVALID_ITEM);
        verify(reporter).report(EVENT, TYPE, PRODUCER, blankEffect, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("a catalog item id longer than 36 characters is answered with INVALID_ITEM")
    void aTooLongCatalogItemIsInvalid() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "ord-7", "c".repeat(37), "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("an order id longer than 36 characters is answered with INVALID_ITEM")
    void aTooLongOrderIdIsInvalid() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "o".repeat(37), "cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("a scope that is not in the list is answered with INVALID_ITEM")
    void anUnknownScopeIsInvalid() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "ord-7", "cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ONLY_FRIDAYS", null, null, null, null, null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("a missing scope is answered with INVALID_ITEM: every item is ALL, PRACTICAL_ONLY or THEORETICAL_ONLY")
    void aMissingScopeIsInvalid() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "ord-7", "cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, null, null, null, null, null, null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(reporter).report(EVENT, TYPE, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a consumption rule that is not ALWAYS_CONSUME or CONSUME_ON_PASS_ONLY is answered with INVALID_ITEM")
    void anUnknownConsumptionRuleIsInvalid() {
        List<ItemConfirmed> unknown = List.of(boost("CONSUME_ON_FRIDAYS"), boost("consume_on_pass_only"),
                boost(""), boost(" ALWAYS_CONSUME"));

        unknown.forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        unknown.forEach(item -> verify(reporter).report(EVENT, TYPE, PRODUCER, item, ItemCreditFailureReason.INVALID_ITEM));
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a consumption rule that is not text is answered with INVALID_ITEM, never sent to the DLT")
    void aConsumptionRuleThatIsNotTextIsInvalid() {
        List<ItemConfirmed> notText = List.of(boostRaw(JsonNodeFactory.instance.objectNode().put("a", 1)),
                boostRaw(JsonNodeFactory.instance.arrayNode().add("ALWAYS_CONSUME")),
                boostRaw(JsonNodeFactory.instance.numberNode(1)),
                boostRaw(JsonNodeFactory.instance.booleanNode(true)));

        notText.forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        notText.forEach(item -> verify(reporter).report(EVENT, TYPE, PRODUCER, item, ItemCreditFailureReason.INVALID_ITEM));
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a known or absent consumption rule is credited")
    void aKnownOrAbsentConsumptionRuleIsDelegated() {
        ItemConfirmed always = boost("ALWAYS_CONSUME");
        ItemConfirmed passOnly = boost("CONSUME_ON_PASS_ONLY");
        ItemConfirmed absent = boostRaw(null);
        ItemConfirmed explicitNull = boostRaw(JsonNodeFactory.instance.nullNode());

        handler.handle(EVENT, TYPE, PRODUCER, always);
        handler.handle(EVENT, TYPE, PRODUCER, passOnly);
        handler.handle(EVENT, TYPE, PRODUCER, absent);
        handler.handle(EVENT, TYPE, PRODUCER, explicitNull);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, always);
        verify(delegate).handle(EVENT, TYPE, PRODUCER, passOnly);
        verify(delegate).handle(EVENT, TYPE, PRODUCER, absent);
        verify(delegate).handle(EVENT, TYPE, PRODUCER, explicitNull);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("a boost without a valid factor is answered with INVALID_ITEM, never sent to the DLT")
    void aBoostWithoutAValidFactorIsInvalid() {
        JsonNodeFactory json = JsonNodeFactory.instance;
        List<ItemConfirmed> invalid = List.of(boostWithFactor(null), boostWithFactor(json.nullNode()),
                boostWithFactor(json.textNode("2.00")), boostWithFactor(json.numberNode(1)),
                boostWithFactor(json.numberNode(0.99d)), boostWithFactor(json.numberNode(1.005d)),
                boostWithFactor(json.numberNode(10000.00d)),
                boostWithFactor(json.numberNode(Double.POSITIVE_INFINITY)));

        invalid.forEach(item -> handler.handle(EVENT, TYPE, PRODUCER, item));

        invalid.forEach(item -> verify(reporter).report(EVENT, TYPE, PRODUCER, item, ItemCreditFailureReason.INVALID_ITEM));
        verify(delegate, never()).handle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("a boost with a valid factor is credited")
    void aBoostWithAValidFactorIsDelegated() {
        ItemConfirmed confirmed = boostWithFactor(JsonNodeFactory.instance.numberNode(2.75d));

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("an item that is not a boost is credited whatever multiplier it brings")
    void theFactorOfAnItemThatIsNotABoostIsIgnored() {
        ItemConfirmed confirmed = new ItemConfirmed("s", "c", "ord-7", "cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ALL", null, null, null, JsonNodeFactory.instance.textNode("no es un factor"), null, BooleanNode.TRUE);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(delegate).handle(EVENT, TYPE, PRODUCER, confirmed);
        verifyNoInteractions(reporter);
    }

    @Test
    @DisplayName("charges that are zero or negative are answered with INVALID_ITEM")
    void nonPositiveChargesAreInvalid() {
        ItemConfirmed zero = item("Escudo", "SHIELD", "ABSORB_FAILURE", 0);
        ItemConfirmed negative = item("Escudo", "SHIELD", "ABSORB_FAILURE", -1);

        handler.handle(EVENT, TYPE, PRODUCER, zero);
        handler.handle(EVENT, TYPE, PRODUCER, negative);

        verify(reporter).report(EVENT, TYPE, PRODUCER, zero, ItemCreditFailureReason.INVALID_ITEM);
        verify(reporter).report(EVENT, TYPE, PRODUCER, negative, ItemCreditFailureReason.INVALID_ITEM);
    }

    @Test
    @DisplayName("a message without student, course or order cannot be answered and goes through unchanged")
    void aMessageWithoutIdentityIsNotAnswered() {
        ItemConfirmed noOrder = new ItemConfirmed("s", "c", " ", "cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE);
        doThrow(new AccountInactiveException(ACCOUNT)).when(delegate).handle(EVENT, TYPE, PRODUCER, noOrder);

        assertThrows(AccountInactiveException.class, () -> handler.handle(EVENT, TYPE, PRODUCER, noOrder));

        verifyNoInteractions(reporter);
    }

    private static ItemConfirmed boostWithFactor(JsonNode multiplier) {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", "Boost", "BOOST_COINS", "BOOST_COINS", 3, "ALL",
                null, null, null, multiplier, null, BooleanNode.TRUE);
    }

    private static ItemConfirmed boost(String consumptionRule) {
        return boostRaw(JsonNodeFactory.instance.textNode(consumptionRule));
    }

    private static ItemConfirmed boostRaw(JsonNode consumptionRule) {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", "Boost", "BOOST_COINS", "BOOST_COINS", 3, "ALL",
                null, null, consumptionRule, InventoryItemFixtures.factorNodeFor("BOOST_COINS"), null, BooleanNode.TRUE);
    }

    private static ItemConfirmed item(String name, String type, String effect, Integer charges) {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", name, type, effect, charges, "ALL", null, null, null, InventoryItemFixtures.factorNodeFor(effect), null, BooleanNode.TRUE);
    }

    private static ItemConfirmed withExams(JsonNode usableInExams) {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", "Escudo", "SHIELD", "ABSORB_FAILURE", 2, "ALL", null,
                null, null, null, null, usableInExams);
    }

    private static JsonNode number(int value) {
        return JsonNodeFactory.instance.numberNode(value);
    }

    private static JsonNode factor() {
        return InventoryItemFixtures.factorNodeFor("BOOST_XP");
    }

    // No max_charges: a time based message, with the effect, factor and duration given.
    private static ItemConfirmed timeBased(String effect, JsonNode factor, JsonNode duration) {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", "Boost", effect.startsWith("BOOST") ? effect : "SHIELD",
                effect, null, "ALL", null, null, null, factor, duration, BooleanNode.TRUE);
    }
}
