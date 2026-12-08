package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.coins.CoinReversalInboundHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * What the inbound handler of a coins reversal request lets through. It only checks the shape of the
 * message (UUIDs, a number, text): every business rule belongs to the handler behind it. A message of
 * the wrong shape is malformed and must never reach that handler.
 */
class CoinReversalInboundHandlerEdgeCasesTest {

    private static final String ENTRY = "7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b31";
    private static final String ACTOR = "b2f4a6c8-1d3e-4f5a-8b7c-9e0d1c2b3a4f";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CoinReversalRequestHandler domain = mock(CoinReversalRequestHandler.class);
    private final CoinReversalInboundHandler handler = new CoinReversalInboundHandler(domain);

    @Test
    void aWellFormedMessageReachesTheDomainWithEveryFieldAsSent() throws Exception {
        handler.handle(event(valid()));

        CoinLedgerReversalRequest request = theRequest();
        assertEquals("evt-1", request.eventId());
        assertEquals("tema-12-backoffice", request.producer());
        assertEquals(UUID.fromString(ENTRY), request.ledgerEntryId());
        assertEquals(0, new BigDecimal("300.00").compareTo(request.expectedAmount()));
        assertEquals("Compra duplicada", request.description());
        assertEquals(UUID.fromString(ACTOR), request.actorId());
        assertEquals("ADMIN", request.actorRole());
    }

    @Test
    void itListensOnlyToTheReversalRequestOfTheAccountingTopic() {
        assertEquals(Set.of("COIN_LEDGER_REVERSAL_REQUESTED"), handler.eventTypes());
        assertEquals("accounting.events", handler.topic());
    }

    // ---- the three mandatory fields ----

    @ParameterizedTest
    @ValueSource(strings = {"ledger_entry_id", "actor_id", "expected_amount"})
    void aMessageMissingAMandatoryFieldIsMalformedAndNeverReachesTheDomain(String field) throws Exception {
        String json = valid().replace("\"" + field + "\"", "\"renamed_" + field + "\"");

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event(json)));

        verify(domain, never()).handle(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "\"ledger_entry_id\":null", "\"ledger_entry_id\":123", "\"ledger_entry_id\":true",
            "\"ledger_entry_id\":[\"" + ENTRY + "\"]", "\"ledger_entry_id\":{\"id\":\"" + ENTRY + "\"}",
            "\"actor_id\":null", "\"actor_id\":123", "\"actor_id\":false",
            "\"expected_amount\":null", "\"expected_amount\":\"300.00\"", "\"expected_amount\":true",
            "\"expected_amount\":[300]", "\"expected_amount\":{\"v\":300}", "\"expected_amount\":\"\""})
    void aMandatoryFieldOfTheWrongTypeIsMalformed(String replacement) throws Exception {
        String field = replacement.substring(1, replacement.indexOf('"', 1));
        String json = valid().replaceAll("\"" + field + "\":(\"[^\"]*\"|[0-9.]+)", replacement.replace("\\", "\\\\"));

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event(json)));

        verify(domain, never()).handle(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "not-a-uuid", "7c1e5b0a3d2f4c6e9a1b0f8d2e4a6b31", "7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b3g", " 7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b31",
            "{7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b31}", "null"})
    void anIdThatIsNotAUuidIsMalformedForBothIds(String badId) throws Exception {
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event(valid().replace(ENTRY, badId))));
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event(valid().replace(ACTOR, badId))));

        verify(domain, never()).handle(any());
    }

    @Test
    void aUuidInCapitalsIsAcceptedAndMeansTheSameEntry() throws Exception {
        handler.handle(event(valid().replace(ENTRY, ENTRY.toUpperCase())));

        assertEquals(UUID.fromString(ENTRY), theRequest().ledgerEntryId());
    }

    // ---- the amount: any number passes, the business rule judges it later ----

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-300", "-0.01", "300.123456789", "1E+2",
            "1e-9"})
    void anyJsonNumberIsPassedOnAsTheExpectedAmount(String number) throws Exception {
        handler.handle(event(valid().replace("300.00", number)));

        assertEquals(0, new BigDecimal(number).compareTo(theRequest().expectedAmount()));
    }

    /**
     * The mapper reads decimals as double, so 1E+1000000000 becomes Infinity and decimalValue() throws
     * NumberFormatException. amount() turns it into a malformed event, like ChallengeCoinsReader (#530).
     */
    @ParameterizedTest
    @ValueSource(strings = {"1E+1000000000", "-1E+1000000000", "1e400", "-1e400"})
    void anAmountTooBigForADoubleIsAMalformedEventNotARawFailure(String number) {
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event(
                valid().replace("300.00", number))));

        verify(domain, never()).handle(any());
    }

    /**
     * UUID.fromString is lenient and accepts an id with a shorter last group, so a sender that drops a
     * character would get "entry not found". The handler checks the 8-4-4-4-12 shape first (#530).
     */
    @ParameterizedTest
    @ValueSource(strings = {"7c1e5b0a-3d2f-4c6e-9a1b-0f8d2e4a6b3", "1-1-1-1-1", "7c1e5b0a-3d2f-4c6e-9a1b-0"})
    void anIdWithTheWrongLengthIsMalformedEvenIfJavaCanParseIt(String shortId) {
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event(valid().replace(ENTRY, shortId))));

        verify(domain, never()).handle(any());
    }

    // ---- the optional text ----

    @Test
    void aMessageWithoutDescriptionOrRoleStillReachesTheDomainWithNulls() throws Exception {
        String json = "{\"ledger_entry_id\":\"" + ENTRY + "\",\"expected_amount\":300.00,\"actor_id\":\"" + ACTOR
                + "\"}";

        handler.handle(event(json));

        CoinLedgerReversalRequest request = theRequest();
        assertNull(request.description());
        assertNull(request.actorRole());
    }

    @ParameterizedTest
    @ValueSource(strings = {"123", "true", "null", "[\"ADMIN\"]", "{\"role\":\"ADMIN\"}"})
    void aDescriptionOrRoleThatIsNotTextIsTreatedAsMissingNotAsMalformed(String notText) throws Exception {
        String json = "{\"ledger_entry_id\":\"" + ENTRY + "\",\"expected_amount\":300.00,\"actor_id\":\"" + ACTOR
                + "\",\"description\":" + notText + ",\"actor_role\":" + notText + "}";

        handler.handle(event(json));

        CoinLedgerReversalRequest request = theRequest();
        assertNull(request.description());
        assertNull(request.actorRole());
    }

    @Test
    void theRoleIsPassedOnExactlyAsSentSoTheDomainDecidesWhatItIs() throws Exception {
        handler.handle(event(valid().replace("\"ADMIN\"", "\"admin\"")));

        assertEquals("admin", theRequest().actorRole());
    }

    @Test
    void unknownFieldsAreIgnored() throws Exception {
        handler.handle(event(valid().replace("{", "{\"surprise\":[1,2,3],\"also\":null,")));

        verify(domain).handle(any());
    }

    // ---- a payload that is not an object ----

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "[1,2]", "\"text\"", "42", "true", "{}"})
    void aPayloadThatIsNotAnObjectWithTheMandatoryFieldsIsMalformed(String payload) throws Exception {
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event(payload)));

        verify(domain, never()).handle(any());
    }

    @Test
    void theMalformedMessageNamesTheEventAndTheFieldButNeverTheWholePayload() throws Exception {
        MalformedInboundEventException failure = assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event(valid().replace(ACTOR, "secret-looking-value"))));

        String message = String.valueOf(failure.getMessage());
        assertTrue(message.contains("evt-1"), message);
        assertTrue(message.contains("actor_id"), message);
        assertFalse(message.contains("Compra duplicada"), "the free text must not be echoed: " + message);
    }

    // ---- helpers ----

    private static String valid() {
        return "{\"ledger_entry_id\":\"" + ENTRY + "\",\"expected_amount\":300.00,"
                + "\"description\":\"Compra duplicada\",\"actor_id\":\"" + ACTOR + "\",\"actor_role\":\"ADMIN\"}";
    }

    private static InboundEvent event(String payloadJson) throws Exception {
        JsonNode payload = MAPPER.readTree(payloadJson);
        return new InboundEvent("accounting.events", "student:cohort", "evt-1", "COIN_LEDGER_REVERSAL_REQUESTED",
                "tema-12-backoffice", "2026-10-27T12:00:00Z", payload);
    }

    private CoinLedgerReversalRequest theRequest() {
        ArgumentCaptor<CoinLedgerReversalRequest> captor = ArgumentCaptor.forClass(CoinLedgerReversalRequest.class);
        verify(domain).handle(captor.capture());
        return captor.getValue();
    }
}
