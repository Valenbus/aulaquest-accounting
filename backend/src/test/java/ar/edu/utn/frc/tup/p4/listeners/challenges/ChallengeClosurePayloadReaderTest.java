package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lector del payload de un cierre de Motor: qué campos invalida y en qué orden,
 * qué valores por defecto usa y que ante cualquier JSON solo falla por identidad.
 */
class ChallengeClosurePayloadReaderTest {

    private static final String ITEM_ID = "3fa85f64-5717-4562-b3fc-2c963f66afa6";
    private static final String OTHER_ITEM_ID = "4fa85f64-5717-4562-b3fc-2c963f66afa7";
    private static final String APPROVED = "{\"status\":\"APPROVED\"}";
    private static final String DISAPPROVE = "{\"status\":\"DISAPPROVE\"}";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    private InboundEvent event(String type, JsonNode payload) {
        return new InboundEvent("challenges.events", "k", "123e4567-e89b-12d3-a456-426614174000", type,
                "tema-03-challenges-service", "2026-10-09T10:00:00Z", payload);
    }

    private InboundEvent completed(String payloadJson) throws Exception {
        return event("CHALLENGE_COMPLETED", mapper.readTree(payloadJson));
    }

    private ChallengeClosure read(String payloadJson) throws Exception {
        return ChallengeClosurePayloadReader.readCompleted(completed(payloadJson));
    }

    /** Payload with a valid identity; a null piece is left out, the rest goes in as raw JSON. */
    private static String body(String challengeType, String result, String resources) {
        StringBuilder json = new StringBuilder("{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\"");
        if (challengeType != null) {
            json.append(",\"challenge_type\":").append(challengeType);
        }
        if (result != null) {
            json.append(",\"result\":").append(result);
        }
        if (resources != null) {
            json.append(",\"resources\":").append(resources);
        }
        return json.append('}').toString();
    }

    private ChallengeClosure normal(String result, String resources) throws Exception {
        return read(body("\"NORMAL\"", result, resources));
    }

    private ChallengeClosure approvedWithCoins(String coins) throws Exception {
        return normal(APPROVED, "{\"coins\":" + coins + "}");
    }

    private void assertInvalid(ChallengeClosure closure, String... fields) {
        assertEquals(List.of(fields), closure.invalidFields());
        assertFalse(closure.isValid());
    }

    // ---- a well formed closure ---------------------------------------------------------------

    @Test
    @DisplayName("Un cierre bien formado se lee entero")
    void aWellFormedClosureIsRead() throws Exception {
        ChallengeClosure closure = normal(DISAPPROVE, "{\"coins\":0,\"xp\":10,\"add_live\":false,\"subtract_live\":true,"
                + "\"active_item\":[\"" + ITEM_ID + "\",\"" + OTHER_ITEM_ID + "\"]}");

        assertTrue(closure.isValid());
        assertEquals(new ChallengeClosurePayloadReader.Identity("stu-1", "crs-1", "att-1"), closure.identity());
        assertEquals(ChallengeType.NORMAL, closure.challengeType());
        assertEquals(AttemptStatus.DISAPPROVE, closure.verdict());
        assertTrue(closure.subtractLive());
        assertFalse(closure.addLive());
        assertEquals(List.of(UUID.fromString(ITEM_ID), UUID.fromString(OTHER_ITEM_ID)), closure.itemIds());
        assertTrue(closure.unreadableFlags().isEmpty());
    }

    @Test
    @DisplayName("Los campos que Accounting no usa no molestan, tengan el tipo que tengan")
    void fieldsThatAccountingDoesNotUseAreIgnored() throws Exception {
        ChallengeClosure closure = read("{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\","
                + "\"challenge_id\":[1],\"challenge_version\":\"x\",\"challenge_type\":\"LLM\",\"mandatory\":{},"
                + "\"performed_by_role\":5,\"extra\":null,\"resources\":{\"coins\":10,\"xp\":\"mucho\"},"
                + "\"result\":{\"status\":\"APPROVED\",\"score\":\"alto\",\"completed_at\":false}}");

        assertTrue(closure.isValid());
        assertEquals(ChallengeType.LLM, closure.challengeType());
    }

    // ---- challengeType -----------------------------------------------------------------------

    @ParameterizedTest(name = "challengeType = {0}")
    @ValueSource(strings = {"\"normal\"", "\"OTHER\"", "\"\"", "5", "true", "null", "[\"NORMAL\"]", "{}"})
    @DisplayName("Un challengeType que no es exacto NORMAL, LLM o LIVES es inválido")
    void aChallengeTypeThatIsNotExactlyAKnownValueIsInvalid(String value) throws Exception {
        assertInvalid(read(body(value, APPROVED, "{\"coins\":10}")), "challenge_type");
    }

    @Test
    @DisplayName("Un challengeType ausente es inválido")
    void anAbsentChallengeTypeIsInvalid() throws Exception {
        assertInvalid(read(body(null, APPROVED, "{\"coins\":10}")), "challenge_type");
    }

    @Test
    @DisplayName("Con challengeType inválido no se sabe si hace falta resources: no se exige")
    void withAnInvalidChallengeTypeResourcesIsNotDemanded() throws Exception {
        assertInvalid(read(body("\"RARO\"", APPROVED, null)), "challenge_type");
    }

    // ---- result.status -----------------------------------------------------------------------

    @ParameterizedTest(name = "result = {0}")
    @ValueSource(strings = {"\"texto\"", "[]", "5", "null", "{}", "{\"status\":null}", "{\"status\":5}",
            "{\"status\":\"DISAPPROVED\"}", "{\"status\":\"approved\"}", "{\"status\":[\"APPROVED\"]}"})
    @DisplayName("Un result que no es objeto o un status que no es exacto APPROVED o DISAPPROVE es inválido")
    void aBadResultOrStatusIsInvalid(String result) throws Exception {
        assertInvalid(normal(result, "{\"coins\":10}"), "result.status");
    }

    @Test
    @DisplayName("Un result ausente es inválido")
    void anAbsentResultIsInvalid() throws Exception {
        assertInvalid(normal(null, "{\"coins\":10}"), "result.status");
    }

    // ---- resources ---------------------------------------------------------------------------

    @ParameterizedTest(name = "resources = {0}")
    @ValueSource(strings = {"null", "\"texto\"", "[]", "5", "true"})
    @DisplayName("En NORMAL y LLM un resources que no es objeto es inválido y no se miran sus campos")
    void resourcesThatIsNotAnObjectIsInvalid(String resources) throws Exception {
        assertInvalid(normal(APPROVED, resources), "resources");
        assertInvalid(read(body("\"LLM\"", DISAPPROVE, resources)), "resources");
    }

    @Test
    @DisplayName("En NORMAL un resources ausente es inválido")
    void anAbsentResourcesIsInvalid() throws Exception {
        assertInvalid(normal(APPROVED, null), "resources");
    }

    @ParameterizedTest(name = "LIVES {0} sin resources")
    @ValueSource(strings = {"{\"status\":\"APPROVED\"}", "{\"status\":\"DISAPPROVE\"}"})
    @DisplayName("En LIVES resources no se exige")
    void livesDoesNotNeedResources(String result) throws Exception {
        ChallengeClosure closure = read(body("\"LIVES\"", result, null));

        assertTrue(closure.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(closure.coins()));
        assertTrue(closure.itemIds().isEmpty());
    }

    @Test
    @DisplayName("En LIVES ni coins ni activeItem con basura invalidan el cierre")
    void livesIgnoresJunkInCoinsAndItems() throws Exception {
        ChallengeClosure closure = read(body("\"LIVES\"", APPROVED, "{\"coins\":\"basura\",\"active_item\":\"x\"}"));

        assertTrue(closure.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(closure.coins()));
        assertTrue(closure.itemIds().isEmpty());
    }

    @Test
    @DisplayName("En LIVES un resources que no es objeto tampoco invalida el cierre")
    void livesWithResourcesThatIsNotAnObjectIsValid() throws Exception {
        assertTrue(read(body("\"LIVES\"", APPROVED, "\"texto\"")).isValid());
    }

    @Test
    @DisplayName("En LIVES un monto legible queda en el comando: la liquidación no lo acredita")
    void livesKeepsAReadableAmountForTheAudit() throws Exception {
        ChallengeClosure closure = read(body("\"LIVES\"", APPROVED, "{\"coins\":5}"));

        assertTrue(closure.isValid());
        assertEquals(0, new BigDecimal("5").compareTo(closure.coins()));
    }

    // ---- resources.coins ---------------------------------------------------------------------

    @ParameterizedTest(name = "aprobado con coins = {0}")
    @ValueSource(strings = {"\"100.50\"", "true", "{}", "[]", "[10]", "1.234", "10000000000.00",
            "-10000000000.00", "10000000000", "123456789012345678901234567890", "0.001", "1E+1000000000",
            "-1E+1000000000", "1E+11", "12345678901.5"})
    @DisplayName("En un aprobado un coins que no es número, con más de 2 decimales o fuera de rango es inválido")
    void aBadAmountInAnApprovedAttemptIsInvalid(String coins) throws Exception {
        assertInvalid(approvedWithCoins(coins), "resources.coins");
        assertInvalid(read(body("\"LLM\"", APPROVED, "{\"coins\":" + coins + "}")), "resources.coins");
    }

    @ParameterizedTest(name = "aprobado con coins = {0}")
    @ValueSource(strings = {"100", "100.5", "50.500", "50.5000000000", "9999999999.99", "-9999999999.99", "0",
            "0.00", "-5", "1E+2", "0E+1000000000", "0E-1000000000", "1.5E+3"})
    @DisplayName("En un aprobado un número con a lo sumo 2 decimales y dentro del tope es válido, incluso 0 o negativo")
    void aReadableAmountInAnApprovedAttemptIsValid(String coins) throws Exception {
        ChallengeClosure closure = approvedWithCoins(coins);

        assertTrue(closure.isValid());
        assertEquals(0, new BigDecimal(coins).compareTo(closure.coins()));
    }

    // A decimal node (an integer too long for a long also becomes one) can carry a scale at the limit of int.
    @ParameterizedTest(name = "decimal con escala extrema = {0}")
    @ValueSource(strings = {"1E+2147483647", "-1E+2147483647", "1E-2147483647", "9E+2147483647"})
    @DisplayName("Un decimal con escala en el límite de int es inválido sin desbordar ni operar con el exponente")
    void aDecimalWithAnExtremeScaleIsInvalid(String number) throws Exception {
        ObjectNode payload = (ObjectNode) mapper.readTree(body("\"NORMAL\"", APPROVED, "{}"));
        ((ObjectNode) payload.get("resources")).set("coins", DecimalNode.valueOf(new BigDecimal(number)));

        assertInvalid(ChallengeClosurePayloadReader.readCompleted(event("CHALLENGE_COMPLETED", payload)),
                "resources.coins");
    }

    @Test
    @DisplayName("El tope exacto es 9999999999.99 y un centavo más es inválido")
    void theCeilingIsExact() throws Exception {
        assertTrue(approvedWithCoins("9999999999.99").isValid());
        assertInvalid(approvedWithCoins("10000000000.00"), "resources.coins");
        assertInvalid(approvedWithCoins("10000000000.01"), "resources.coins");
    }

    @Test
    @DisplayName("En un aprobado un coins null o ausente no es inválido pero no vale cero: pasa null y lo rechaza después INVALID_COINS_AWARDED")
    void anAbsentOrNullAmountIsNullAndNotInvalid() throws Exception {
        ChallengeClosure explicit = approvedWithCoins("null");
        ChallengeClosure absent = normal(APPROVED, "{\"active_item\":[]}");

        assertTrue(explicit.isValid());
        assertTrue(absent.isValid());
        assertNull(explicit.coins());
        assertNull(absent.coins());
    }

    @ParameterizedTest(name = "NORMAL aprobado con coins = {0}")
    @ValueSource(strings = {"0", "0.00", "0.0"})
    @DisplayName("En un NORMAL aprobado un coins en 0 explícito es válido y pasa cero, no null")
    void anExplicitZeroInAnApprovedNormalIsZeroNotNull(String coins) throws Exception {
        ChallengeClosure closure = approvedWithCoins(coins);

        assertTrue(closure.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(closure.coins()));
    }

    @ParameterizedTest(name = "LLM aprobado con resources = {0}")
    @ValueSource(strings = {"{}", "{\"coins\":null}"})
    @DisplayName("En un LLM aprobado un coins ausente o null es válido y pasa null: el lector no agrega resources.coins")
    void anApprovedLlmWithoutCoinsIsValidAndNull(String resources) throws Exception {
        ChallengeClosure closure = read(body("\"LLM\"", APPROVED, resources));

        assertTrue(closure.isValid());
        assertNull(closure.coins());
    }

    @ParameterizedTest(name = "LLM aprobado con resources = {0}")
    @ValueSource(strings = {"{\"coins\":0}", "{\"coins\":0.00}"})
    @DisplayName("En un LLM aprobado un coins en 0 es válido y vale cero")
    void anApprovedLlmWithZeroCoinsIsValidAndZero(String resources) throws Exception {
        ChallengeClosure closure = read(body("\"LLM\"", APPROVED, resources));

        assertTrue(closure.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(closure.coins()));
    }

    @Test
    @DisplayName("En un LLM aprobado un coins que no es número sigue siendo inválido: la forma se valida igual")
    void anApprovedLlmWithANonNumericAmountIsStillInvalid() throws Exception {
        assertInvalid(read(body("\"LLM\"", APPROVED, "{\"coins\":\"abc\"}")), "resources.coins");
    }

    @ParameterizedTest(name = "desaprobado con coins = {0}")
    @ValueSource(strings = {"\"basura\"", "true", "{}", "[]", "1.234", "10000000000.00", "1E+1000000000",
            "-1E+1000000000", "null"})
    @DisplayName("En un desaprobado coins no se valida: con basura el cierre es válido y pasa cero")
    void junkAmountInADisapprovedAttemptIsValidAndZero(String coins) throws Exception {
        ChallengeClosure closure = normal(DISAPPROVE, "{\"coins\":" + coins + "}");

        assertTrue(closure.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(closure.coins()));
    }

    @Test
    @DisplayName("En un desaprobado un monto numérico válido se pasa al comando")
    void aReadableAmountInADisapprovedAttemptIsPassedOn() throws Exception {
        ChallengeClosure closure = normal(DISAPPROVE, "{\"coins\":50}");

        assertTrue(closure.isValid());
        assertEquals(0, new BigDecimal("50").compareTo(closure.coins()));
    }

    // ---- resources.activeItem ----------------------------------------------------------------

    @ParameterizedTest(name = "activeItem = {0}")
    @ValueSource(strings = {"\"" + ITEM_ID + "\"", "{}", "5", "true", "[null]", "[5]", "[true]", "[{}]",
            "[\"item-905\"]", "[\"\"]", "[\"" + ITEM_ID + "\",null]", "[\"" + ITEM_ID + "\",\"x\"]",
            "[[\"" + ITEM_ID + "\"]]"})
    @DisplayName("Un activeItem que no es array, o con un elemento que no es texto UUID, es inválido")
    void aBadActiveItemIsInvalid(String activeItem) throws Exception {
        assertInvalid(normal(APPROVED, "{\"coins\":10,\"active_item\":" + activeItem + "}"),
                "resources.active_item");
        assertInvalid(normal(DISAPPROVE, "{\"active_item\":" + activeItem + "}"), "resources.active_item");
    }

    @Test
    @DisplayName("Un activeItem vacío, ausente o null es la lista vacía")
    void anEmptyAbsentOrNullActiveItemIsTheEmptyList() throws Exception {
        for (String resources : List.of("{\"coins\":10,\"active_item\":[]}", "{\"coins\":10}",
                "{\"coins\":10,\"active_item\":null}")) {
            ChallengeClosure closure = normal(APPROVED, resources);

            assertTrue(closure.isValid());
            assertTrue(closure.itemIds().isEmpty());
        }
    }

    // ---- several invalid fields at once ------------------------------------------------------

    @Test
    @DisplayName("Se juntan todos los inválidos y no solo el primero: coins y activeItem")
    void allTheInvalidFieldsAreCollectedCoinsAndItems() throws Exception {
        assertInvalid(normal(APPROVED, "{\"coins\":\"x\",\"active_item\":[1]}"), "resources.coins",
                "resources.active_item");
    }

    @Test
    @DisplayName("Se juntan todos los inválidos: challengeType y result.status")
    void allTheInvalidFieldsAreCollectedTypeAndStatus() throws Exception {
        assertInvalid(read(body("\"x\"", "\"y\"", "{\"coins\":\"z\"}")), "challenge_type", "result.status");
    }

    @Test
    @DisplayName("Se juntan todos los inválidos: result.status, resources")
    void allTheInvalidFieldsAreCollectedStatusAndResources() throws Exception {
        assertInvalid(normal("5", null), "result.status", "resources");
    }

    @Test
    @DisplayName("Con status inválido el monto no se valida pero los ítems sí, en el orden fijo")
    void withAnInvalidStatusTheItemsAreStillChecked() throws Exception {
        assertInvalid(normal("null", "{\"coins\":\"x\",\"active_item\":[1]}"), "result.status",
                "resources.active_item");
    }

    @Test
    @DisplayName("Los inválidos no se repiten")
    void theInvalidFieldsAreNotRepeated() throws Exception {
        ChallengeClosure closure = normal(APPROVED, "{\"coins\":[1,2],\"active_item\":[1,2,3]}");

        assertInvalid(closure, "resources.coins", "resources.active_item");
    }

    // ---- flags -------------------------------------------------------------------------------

    @Test
    @DisplayName("Las banderas ausentes o null valen false y no dejan nada para auditar")
    void absentOrNullFlagsAreFalseWithoutATrace() throws Exception {
        for (String resources : List.of("{\"coins\":10}", "{\"coins\":10,\"subtract_live\":null,\"add_live\":null}")) {
            ChallengeClosure closure = normal(APPROVED, resources);

            assertTrue(closure.isValid());
            assertFalse(closure.subtractLive());
            assertFalse(closure.addLive());
            assertTrue(closure.unreadableFlags().isEmpty());
        }
    }

    @ParameterizedTest(name = "bandera = {0}")
    @ValueSource(strings = {"\"true\"", "1", "0", "{}", "[]", "[true]", "1.5"})
    @DisplayName("Una bandera que no es booleana se lee como false, no invalida el cierre y se anota")
    void aFlagThatIsNotABooleanIsFalseAndNoted(String value) throws Exception {
        ChallengeClosure closure = normal(DISAPPROVE, "{\"subtract_live\":" + value + ",\"add_live\":" + value + "}");

        assertTrue(closure.isValid());
        assertFalse(closure.subtractLive());
        assertFalse(closure.addLive());
        assertEquals(List.of("subtract_live", "add_live"), closure.unreadableFlags());
    }

    @Test
    @DisplayName("Cada bandera mal tipada se anota por separado y la otra se lee bien")
    void eachBadFlagIsNotedOnItsOwn() throws Exception {
        ChallengeClosure closure = normal(DISAPPROVE, "{\"subtract_live\":true,\"add_live\":\"si\"}");

        assertTrue(closure.subtractLive());
        assertEquals(List.of("add_live"), closure.unreadableFlags());
    }

    @Test
    @DisplayName("Las banderas se leen también en LIVES")
    void flagsAreReadInLivesToo() throws Exception {
        ChallengeClosure closure = read(body("\"LIVES\"", APPROVED, "{\"add_live\":true,\"subtract_live\":\"no\"}"));

        assertTrue(closure.addLive());
        assertEquals(List.of("subtract_live"), closure.unreadableFlags());
    }

    // ---- identity ----------------------------------------------------------------------------

    @ParameterizedTest(name = "payload = {0}")
    @ValueSource(strings = {"null", "[]", "\"texto\"", "5", "true", "{}"})
    @DisplayName("Un payload que no es un objeto con identidad es mal formado, sea cual sea el tipo de evento")
    void aPayloadWithoutIdentityIsMalformed(String payload) throws Exception {
        JsonNode node = mapper.readTree(payload);

        assertThrows(MalformedInboundEventException.class,
                () -> ChallengeClosurePayloadReader.readCompleted(event("CHALLENGE_COMPLETED", node)));
        assertThrows(MalformedInboundEventException.class,
                () -> ChallengeClosurePayloadReader.readIdentity(event("CHALLENGE_ABORTED", node)));
    }

    @Test
    @DisplayName("Un payload null (no JSON) es mal formado y no tira otra excepción")
    void aNullPayloadIsMalformed() {
        assertThrows(MalformedInboundEventException.class,
                () -> ChallengeClosurePayloadReader.readCompleted(event("CHALLENGE_COMPLETED", null)));
    }

    @ParameterizedTest(name = "{0} = {1}")
    @CsvSource(delimiter = '|', textBlock = """
            id_user   | null
            id_user   | 5
            id_user   | ""
            id_user   | "   "
            id_user   | ["stu-1"]
            id_user   | "123456789012345678901234567890123456X"
            id_course | null
            id_course | 5
            id_course | ""
            id_course | {}
            id_course | "123456789012345678901234567890123456X"
            id_attempt | null
            id_attempt | 5
            id_attempt | ""
            id_attempt | true
            id_attempt | "123456789012345678901234567890123456X"
            """)
    @DisplayName("Un id ausente, que no es texto, vacío o de más de 36 caracteres es mal formado")
    void aBrokenIdIsMalformed(String field, String value) throws Exception {
        ObjectNode payload = (ObjectNode)
                mapper.readTree(body("\"NORMAL\"", APPROVED, "{\"coins\":10}"));
        payload.set(field, mapper.readTree(value));

        assertThrows(MalformedInboundEventException.class,
                () -> ChallengeClosurePayloadReader.readCompleted(event("CHALLENGE_COMPLETED", payload)));
        assertThrows(MalformedInboundEventException.class,
                () -> ChallengeClosurePayloadReader.readIdentity(event("CHALLENGE_ABORTED", payload)));
    }

    @Test
    @DisplayName("Un id ausente es mal formado")
    void anAbsentIdIsMalformed() throws Exception {
        for (String field : List.of("id_user", "id_course", "id_attempt")) {
            ObjectNode payload =
                    (ObjectNode) mapper.readTree(
                            body("\"NORMAL\"", APPROVED, "{\"coins\":10}"));
            payload.remove(field);

            assertThrows(MalformedInboundEventException.class,
                    () -> ChallengeClosurePayloadReader.readCompleted(event("CHALLENGE_COMPLETED", payload)));
        }
    }

    @Test
    @DisplayName("Los ids de exactamente 36 caracteres son válidos")
    void idsOfExactlyThirtySixCharactersAreValid() throws Exception {
        String id = "123456789012345678901234567890123456";
        ChallengeClosure closure = read("{\"id_user\":\"" + id + "\",\"id_course\":\"" + id + "\",\"id_attempt\":\"" + id
                + "\",\"challenge_type\":\"NORMAL\",\"resources\":{\"coins\":10},\"result\":" + APPROVED + "}");

        assertTrue(closure.isValid());
        assertEquals(id, closure.identity().attemptId());
    }

    @Test
    @DisplayName("Con la identidad rota y campos inválidos gana la identidad: no hay a quién responder")
    void aBrokenIdentityWinsOverInvalidFields() throws Exception {
        assertThrows(MalformedInboundEventException.class,
                () -> read("{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"challenge_type\":\"x\"}"));
    }

    @Test
    @DisplayName("Una anulación solo necesita la identidad: nada más la hace fallar")
    void anAbortOnlyNeedsTheIdentity() throws Exception {
        InboundEvent aborted = event("CHALLENGE_ABORTED", mapper.readTree("{\"id_user\":\"stu-1\","
                + "\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\",\"challenge_type\":5,\"resources\":\"x\","
                + "\"result\":[1]}"));

        assertEquals(new ChallengeClosurePayloadReader.Identity("stu-1", "crs-1", "att-1"),
                ChallengeClosurePayloadReader.readIdentity(aborted));
    }
    private ChallengeRectification rectified(String fields) throws Exception {
        String json = "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\""
                + (fields.isEmpty() ? "" : "," + fields) + "}";
        return ChallengeClosurePayloadReader.readRectification(
                event("CHALLENGE_RESULT_RECTIFIED", mapper.readTree(json)));
    }

    @Test
    @DisplayName("Una rectificación válida lee la revisión, el veredicto y el total; el resto se ignora")
    void aValidRectificationReadsTheRevisionTheVerdictAndTheTotal() throws Exception {
        ChallengeRectification rectification = rectified("\"result_revision\":3,\"status\":\"APPROVED\","
                + "\"target_coins\":30.5,\"target_experience\":50,\"experience_delta\":10,"
                + "\"previous_status\":\"DISAPPROVE\",\"reason\":\"free text\",\"audit_id\":7,\"unknown\":{}");

        assertTrue(rectification.isValid());
        assertEquals(3, rectification.resultRevision());
        assertEquals(AttemptStatus.APPROVED, rectification.status());
        assertEquals(0, new BigDecimal("30.50").compareTo(rectification.targetCoins()));
        assertEquals(new ChallengeClosurePayloadReader.Identity("stu-1", "crs-1", "att-1"),
                rectification.identity());
    }

    @Test
    @DisplayName("Un aprobado acepta un total de 0 monedas (un NORMAL aprobado con 0 existe)")
    void anApprovedAttemptAcceptsZeroCoins() throws Exception {
        ChallengeRectification rectification = rectified(
                "\"result_revision\":1,\"status\":\"APPROVED\",\"target_coins\":0");

        assertTrue(rectification.isValid());
        assertEquals(0, BigDecimal.ZERO.compareTo(rectification.targetCoins()));
    }

    @Test
    @DisplayName("Un desaprobado con 0 monedas es válido")
    void aDisapprovedAttemptWithZeroCoinsIsValid() throws Exception {
        ChallengeRectification rectification = rectified(
                "\"result_revision\":1,\"status\":\"DISAPPROVE\",\"target_coins\":0");

        assertTrue(rectification.isValid());
        assertEquals(AttemptStatus.DISAPPROVE, rectification.status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"10", "0.5", "100.00"})
    @DisplayName("Un desaprobado con un total distinto de 0 es un target_coins inválido")
    void aDisapprovedAttemptWithCoinsIsInvalid(String coins) throws Exception {
        ChallengeRectification rectification = rectified(
                "\"result_revision\":2,\"status\":\"DISAPPROVE\",\"target_coins\":" + coins);

        assertEquals(List.of("target_coins"), rectification.invalidFields());
        assertNull(rectification.targetCoins());
        assertEquals(AttemptStatus.DISAPPROVE, rectification.status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"approved\"", "\"PENDING\"", "\"\"", "1", "null", "true", "[]"})
    @DisplayName("Un status que no es exactamente APPROVED o DISAPPROVE es un campo inválido")
    void anInvalidStatusIsAnInvalidField(String status) throws Exception {
        ChallengeRectification rectification = rectified(
                "\"result_revision\":2,\"status\":" + status + ",\"target_coins\":10");

        assertEquals(List.of("status"), rectification.invalidFields());
        assertNull(rectification.status());
    }

    @Test
    @DisplayName("Un status ausente es un campo inválido")
    void anAbsentStatusIsAnInvalidField() throws Exception {
        assertEquals(List.of("status"), rectified("\"result_revision\":2,\"target_coins\":10").invalidFields());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.5", "\"2\"", "null", "true", "3000000000"})
    @DisplayName("Una revisión que no es un entero de 1 o más es un campo inválido")
    void anInvalidRevisionIsAnInvalidField(String revision) throws Exception {
        ChallengeRectification rectification = rectified("\"result_revision\":" + revision
                + ",\"status\":\"APPROVED\",\"target_coins\":10");

        assertEquals(List.of("result_revision"), rectification.invalidFields());
        assertNull(rectification.resultRevision());
    }

    @Test
    @DisplayName("Una revisión ausente es un campo inválido")
    void anAbsentRevisionIsAnInvalidField() throws Exception {
        assertEquals(List.of("result_revision"),
                rectified("\"status\":\"APPROVED\",\"target_coins\":10").invalidFields());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "-0.5", "10.001", "10000000000", "\"10\"", "null", "true", "[]"})
    @DisplayName("Un total negativo, con más de 2 decimales, fuera de rango o que no es un número es inválido")
    void anInvalidTargetIsAnInvalidField(String coins) throws Exception {
        ChallengeRectification rectification = rectified(
                "\"result_revision\":2,\"status\":\"APPROVED\",\"target_coins\":" + coins);

        assertEquals(List.of("target_coins"), rectification.invalidFields());
        assertNull(rectification.targetCoins());
        assertEquals(2, rectification.resultRevision());
    }

    @Test
    @DisplayName("Un total ausente es un campo inválido")
    void anAbsentTargetIsAnInvalidField() throws Exception {
        assertEquals(List.of("target_coins"),
                rectified("\"result_revision\":2,\"status\":\"APPROVED\"").invalidFields());
    }

    @Test
    @DisplayName("Con los tres campos inválidos salen juntos, en este orden: result_revision, status, target_coins")
    void allInvalidFieldsComeTogetherInOrder() throws Exception {
        assertEquals(List.of("result_revision", "status", "target_coins"), rectified("").invalidFields());
    }

    @Test
    @DisplayName("Con la identidad rota la rectificación es un mensaje mal formado, aunque lo demás esté bien")
    void aBrokenIdentityOfARectificationIsMalformed() throws Exception {
        InboundEvent broken = event("CHALLENGE_RESULT_RECTIFIED", mapper.readTree(
                "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"result_revision\":1,"
                        + "\"status\":\"APPROVED\",\"target_coins\":1}"));

        assertThrows(MalformedInboundEventException.class, () -> ChallengeClosurePayloadReader.readRectification(broken));
    }

    @Test
    @DisplayName("La identidad en camelCase no se lee: la rectificación es un mensaje mal formado")
    void aCamelCaseRectificationIsMalformed() throws Exception {
        InboundEvent camel = event("CHALLENGE_RESULT_RECTIFIED", mapper.readTree(
                "{\"userId\":\"stu-1\",\"courseId\":\"crs-1\",\"attemptId\":\"att-1\","
                        + "\"resultRevision\":1,\"status\":\"APPROVED\",\"targetCoins\":1}"));

        assertThrows(MalformedInboundEventException.class, () -> ChallengeClosurePayloadReader.readRectification(camel));
    }

    @Test
    @DisplayName("Un payload que no es un objeto es un mensaje mal formado")
    void aPayloadThatIsNotAnObjectIsMalformed() throws Exception {
        InboundEvent array = event("CHALLENGE_RESULT_RECTIFIED", mapper.readTree("[1]"));

        assertThrows(MalformedInboundEventException.class, () -> ChallengeClosurePayloadReader.readRectification(array));
    }
}
