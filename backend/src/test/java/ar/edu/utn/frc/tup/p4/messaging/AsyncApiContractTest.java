package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogDeclaredPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAppliedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAdjustedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAdjustmentRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationReversalRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationReversedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseConfirmRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseConfirmedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldConfirmRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldConfirmedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreateRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreatedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiredPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldIncreaseRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldIncreasedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleaseRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldsExpiryExtendedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrize;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalCompletedNotice;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectedNotice;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundedPayload;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipResultPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeFailedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeFailureReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeDebitedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeMovementReversedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseRejected;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The AsyncAPI is the contract other teams read (Market, Motor, Notifications), and CLAUDE.md asks
 * that every new eventType or payload change reach it in the same PR. Nothing checked it: a field
 * or an enum value added in Java and forgotten in the YAML only showed up when another team read it.
 *
 * <p>This test reads docs/contracts/accounting-service.asyncapi.yaml and compares every payload
 * schema with the Java record that writes or reads it, through the same ObjectMapper Kafka uses
 * (MappersConfig): the names it sees are the wire names, with snake_case and @JsonProperty.</p>
 *
 * <ul>
 *   <li>The fields match both ways: what the YAML documents exists in the record, and what the
 *   record writes or reads is documented.</li>
 *   <li>Every required field exists in the record.</li>
 *   <li>A field whose Java type is an enum documents exactly the values of that enum, and every
 *   enum schema matches its Java enum. Values never published ({@link #UNPUBLISHED_VALUES}) are left
 *   out of both; a field fixed with const, or narrowed on purpose ({@link #NARROWED_ENUM_FIELDS}),
 *   may document fewer values, all of them in the enum.</li>
 *   <li>Nothing is left out: every *Payload schema is in {@link #PAYLOADS} or in
 *   {@link #NOT_A_RECORD} with its reason, and every *Payload record of the code has its schema.</li>
 * </ul>
 *
 * <p>Only the top level of each payload is compared: nested objects (an item of a list, the
 * resources of a challenge closure) are not.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents what the contract test controls and what it does not
class AsyncApiContractTest {

    private static final Path ASYNCAPI = Path.of("docs/contracts/accounting-service.asyncapi.yaml");
    private static final Path MAIN_SOURCES = Path.of("src/main/java");
    private static final String SCHEMA_REF = "#/components/schemas/";

    /** Payload schema of the AsyncAPI and the record that writes it (OUT) or reads it (IN). */
    private static final Map<String, Mapping> PAYLOADS = mappings(
            // Published by Accounting.
            out("CoinLedgerEventPayload", CoinLedgerEventPayload.class),
            out("LifeCreditedPayload", LifeCreditedPayload.class),
            out("LifeDebitedPayload", LifeDebitedPayload.class),
            out("LifeMovementReversedPayload", LifeMovementReversedPayload.class),
            out("HoldCreatedPayload", HoldCreatedPayload.class),
            out("HoldIncreasedPayload", HoldIncreasedPayload.class),
            out("HoldConfirmedPayload", HoldConfirmedPayload.class),
            out("HoldReleasedPayload", HoldReleasedPayload.class),
            out("HoldsExpiryExtendedPayload", HoldsExpiryExtendedPayload.class),
            out("HoldExpiredPayload", HoldExpiredPayload.class),
            out("HoldRejectedPayload", HoldRejectedPayload.class),
            out("LifeHoldReleasedPayload", LifeHoldReleasedPayload.class),
            out("ItemCreditedPayload", ItemCreditedPayload.class),
            out("ItemConsumedPayload", ItemConsumedPayload.class),
            out("ItemEquipResultPayload", ItemEquipResultPayload.class),
            out("ItemCreditFailedPayload", ItemCreditFailedPayload.class),
            out("ItemRevokedPayload", ItemRevokedPayload.class),
            out("ItemRevokeFailedPayload", ItemRevokeFailedPayload.class),
            out("CoinLedgerReversalCompletedPayload", CoinLedgerReversalCompletedNotice.class),
            out("CoinLedgerReversalRejectedPayload", CoinLedgerReversalRejectedNotice.class),
            out("CollectivePurchaseConfirmedPayload", CollectivePurchaseConfirmedPayload.class),
            out("CollectivePurchaseRejectedPayload", CollectivePurchaseRejectedPayload.class),
            out("PurchaseRefundedPayload", PurchaseRefundedPayload.class),
            out("PurchaseRefundRejectedPayload", PurchaseRefundRejectedPayload.class),
            out("LiquidationAppliedPayload", LiquidationAppliedPayload.class),
            out("LiquidationRejectedPayload", LiquidationRejectedPayload.class),
            out("LiquidationReversedPayload", LiquidationReversedPayload.class),
            out("LiquidationReversalRejectedPayload", LiquidationReversalRejectedPayload.class),
            out("LiquidationAdjustedPayload", LiquidationAdjustedPayload.class),
            out("LiquidationAdjustmentRejectedPayload", LiquidationAdjustmentRejectedPayload.class),
            out("LifePurchaseRejectedPayload", LifePurchaseRejected.class),
            out("ParameterCatalogDeclaredPayload", ParameterCatalogDeclaredPayload.class),
            // Read by Accounting.
            in("HoldCreateRequestedPayload", HoldCreateRequestedPayload.class),
            in("HoldIncreaseRequestedPayload", HoldIncreaseRequestedPayload.class),
            in("HoldConfirmRequestedPayload", HoldConfirmRequestedPayload.class),
            in("HoldReleaseRequestedPayload", HoldReleaseRequestedPayload.class),
            in("HoldExpiryExtendRequestedPayload", HoldExpiryExtendRequestedPayload.class),
            in("CollectivePurchaseConfirmRequestedPayload", CollectivePurchaseConfirmRequestedPayload.class),
            in("PurchaseRefundRequestedPayload", PurchaseRefundRequestedPayload.class),
            in("ItemEquipRequestedPayload", ItemEquipRequested.class),
            in("ItemRevokeRequestedPayload", ItemRevokeRequested.class),
            in("ItemConfirmedPayload", ItemConfirmed.class),
            in("LifePurchaseConfirmedPayload", LifePurchaseConfirmed.class),
            in("ChestRewardCreditPayload", ChestCoinPrize.class));

    /** Payload schemas without a record to compare, and why. */
    private static final Map<String, String> NOT_A_RECORD = Map.of(
            "CoinLedgerReversalRequestedPayload",
            "read field by field from the JSON tree (CoinReversalInboundHandler) into CoinLedgerReversalRequest, "
                    + "which also carries event_id and producer from the envelope",
            "StudentEnrolledPayload",
            "read field by field from the JSON tree (CoursesEventsListener) into StudentEnrolledEvent, which also "
                    + "carries the envelope",
            "StudentUnenrolledPayload",
            "read field by field from the JSON tree (CoursesEventsListener) into StudentUnenrolledEvent, which "
                    + "also carries the envelope");

    /** Enum schemas of the AsyncAPI and the Java enum they document. */
    private static final Map<String, Class<? extends Enum<?>>> ENUMS = Map.ofEntries(
            Map.entry("CoinMovementType", CoinMovementType.class),
            Map.entry("LifeMovementType", LifeMovementType.class),
            Map.entry("HoldOrderType", HoldOrderType.class),
            Map.entry("HoldStatus", HoldStatus.class),
            Map.entry("HoldReleaseReason", HoldReleaseReason.class),
            Map.entry("HoldRejectionReason", HoldRejectionReason.class),
            Map.entry("CollectiveSettlement", CollectiveSettlement.class),
            Map.entry("ItemCreditFailureReason", ItemCreditFailureReason.class),
            Map.entry("ItemConsumedReason", ItemConsumedReason.class),
            Map.entry("ItemRejectionReason", ItemRejectionReason.class),
            Map.entry("ItemRevokeFailureReason", ItemRevokeFailureReason.class),
            Map.entry("CoinLedgerReversalRejectionReason", CoinLedgerReversalRejectionReason.class),
            Map.entry("PurchaseRefundRejectionReason", PurchaseRefundRejectionReason.class));

    /**
     * Known differences between a record and its schema, each with its reason. A difference is
     * added here only when the code and the published contract disagree on purpose or the fix
     * belongs to another team: an AsyncAPI that is simply out of date is fixed in the YAML.
     * Key: schema name and wire field.
     */
    private static final Map<String, String> KNOWN_DIFFERENCES = Map.of();

    /**
     * Values of a Java enum that are never published, with the reason: the AsyncAPI leaves them out
     * on purpose, so every check of that enum expects the rest.
     */
    private static final Map<Class<? extends Enum<?>>, Set<String>> UNPUBLISHED_VALUES = Map.of(
            // The shared LifeMovementType schema leaves LIFE_REVERSAL out: it only goes out in
            // LIFE_MOVEMENT_REVERSED, as the const of its payload (a const is checked against every value).
            LifeMovementType.class, Set.of("LIFE_REVERSAL"));

    /**
     * Enum fields whose event goes out with only some values of their Java enum, with the reason.
     * The documented values must still exist in the enum. Key: schema name and wire field.
     */
    private static final Map<String, String> NARROWED_ENUM_FIELDS = Map.of(
            "LifeHoldReleasedPayload.release_reason",
            "LIFE_HOLD_RELEASED is published only by an aborted attempt, a stale reservation and an account "
                    + "deactivation; "
                    + "CHALLENGE_APPROVED and SHIELD_APPLIED release the hold without an event",
            "LiquidationAppliedPayload.settlement_status",
            "LIQUIDATION_APPLIED only publishes initial closures (SETTLED or ABORTED)",
            "LiquidationAppliedPayload.life_reason",
            "LIQUIDATION_APPLIED only publishes initial closure reasons, never REVERSED* reasons",
            "LiquidationAdjustedPayload.settlement_status",
            "An adjustment reports RECTIFIED or UNKNOWN for an ambiguous historical baseline",
            "LiquidationReversedPayload.settlement_status",
            "A reversal reports REVERSED or UNKNOWN for an ambiguous historical baseline",
            "LiquidationAdjustedPayload.life_reason",
            "LIQUIDATION_ADJUSTED only publishes rectified completion reasons, never CHALLENGE_ABORTED or REVERSED*",
            "LiquidationReversedPayload.life_reason",
            "LIQUIDATION_REVERSED only publishes reversal reasons (REVERSED, REVERSED_AT_MAXIMUM, REVERSED_AT_FLOOR, "
                    + "REVERSED_NO_LIFE_CHANGE)");

    private static ObjectMapper mapper;
    private static Map<String, Object> schemas;

    @BeforeAll
    static void readContract() throws IOException {
        mapper = new MappersConfig().objectMapper();
        try (InputStream in = Files.newInputStream(ASYNCAPI)) {
            Map<String, Object> root = new Yaml().load(in);
            schemas = map(map(root.get("components")).get("schemas"));
        }
    }

    @TestFactory
    Stream<DynamicTest> everyPayloadMatchesItsRecord() {
        return PAYLOADS.values().stream().map(mapping -> DynamicTest.dynamicTest(
                mapping.schema() + " <-> " + mapping.type().getSimpleName(), () -> assertMatches(mapping)));
    }

    @TestFactory
    Stream<DynamicTest> everyEnumSchemaMatchesItsJavaEnum() {
        return ENUMS.entrySet().stream().map(entry -> DynamicTest.dynamicTest(entry.getKey(), () ->
                assertEquals(publishedConstantsOf(entry.getValue()), documentedValues(schema(entry.getKey())),
                        entry.getKey() + ": the values of the enum schema differ from " + entry.getValue().getName())));
    }

    @Test
    void everyPayloadSchemaIsCompared() {
        Set<String> payloadSchemas = schemas.keySet().stream()
                .filter(name -> name.endsWith("Payload"))
                .collect(Collectors.toCollection(TreeSet::new));
        Set<String> covered = new TreeSet<>(PAYLOADS.keySet());
        covered.addAll(NOT_A_RECORD.keySet());

        Set<String> missing = new TreeSet<>(payloadSchemas);
        missing.removeAll(covered);
        assertTrue(missing.isEmpty(), "payload schemas without a record in PAYLOADS (or a reason in "
                + "NOT_A_RECORD): " + missing);
        Set<String> stale = new TreeSet<>(covered);
        stale.removeAll(payloadSchemas);
        assertTrue(stale.isEmpty(), "PAYLOADS names schemas the AsyncAPI no longer has: " + stale);
    }

    @Test
    void everyPayloadRecordHasItsSchema() throws IOException {
        Set<String> mapped = PAYLOADS.values().stream().map(mapping -> mapping.type().getSimpleName())
                .collect(Collectors.toSet());
        Set<String> undocumented = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(MAIN_SOURCES)) {
            for (Path source : sources.filter(path -> path.getFileName().toString().endsWith("Payload.java")).toList()) {
                String name = source.getFileName().toString().replace(".java", "");
                if (!mapped.contains(name) && declaresRecordOrClass(source, name)) {
                    undocumented.add(name);
                }
            }
        }
        assertTrue(undocumented.isEmpty(), "payload records without a schema in the AsyncAPI: " + undocumented
                + ". Document the schema and add the record to PAYLOADS in the same PR.");
    }

    // ---------- comparison ----------

    private static void assertMatches(Mapping mapping) {
        Map<String, Object> schema = schema(mapping.schema());
        Map<String, Object> documented = map(schema.getOrDefault("properties", Map.of()));
        Map<String, BeanPropertyDefinition> wire = wireProperties(mapping);
        List<String> problems = new ArrayList<>();

        for (String field : documented.keySet()) {
            if (!wire.containsKey(field) && !known(mapping, field)) {
                problems.add("documented but not in the record: " + field);
            }
        }
        for (String field : wire.keySet()) {
            if (!documented.containsKey(field) && !known(mapping, field)) {
                problems.add("in the record but not documented: " + field);
            }
        }
        for (Object required : list(schema.getOrDefault("required", List.of()))) {
            String field = String.valueOf(required);
            if (!wire.containsKey(field) && !known(mapping, field)) {
                problems.add("required but not in the record: " + field);
            }
        }
        for (Map.Entry<String, BeanPropertyDefinition> property : wire.entrySet()) {
            Class<?> type = property.getValue().getRawPrimaryType();
            Object documentedType = documented.get(property.getKey());
            if (type.isEnum() && documentedType != null && !known(mapping, property.getKey())) {
                checkEnumField(mapping, property.getKey(), resolve(map(documentedType)), type, problems);
            }
        }
        if (!problems.isEmpty()) {
            fail(mapping.schema() + " <-> " + mapping.type().getName() + ":\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * A field fixed with const (the event only goes out with that value) or narrowed on purpose may
     * document fewer values, all of them in the enum. Any other enum field documents exactly the
     * published values of its enum.
     */
    private static void checkEnumField(Mapping mapping, String field, Map<String, Object> documented,
                                       Class<?> type, List<String> problems) {
        Set<String> published = documented.containsKey("const") ? constantsOf(type) : publishedConstantsOf(type);
        Set<String> values = documentedValues(documented);
        boolean subsetAllowed = documented.containsKey("const")
                || NARROWED_ENUM_FIELDS.containsKey(mapping.schema() + "." + field);
        if (values.isEmpty()) {
            problems.add("enum " + field + " documents no values (no enum nor const) but "
                    + type.getSimpleName() + " has " + published);
        } else if (subsetAllowed && !published.containsAll(values)) {
            problems.add("enum " + field + " documents " + values + ", not all of them in "
                    + type.getSimpleName() + " " + published);
        } else if (!subsetAllowed && !values.equals(published)) {
            problems.add("enum " + field + " documents " + values + " but "
                    + type.getSimpleName() + " has " + published);
        }
    }

    /** Wire names the Kafka mapper writes (OUT) or reads (IN) for the record, with their definition. */
    private static Map<String, BeanPropertyDefinition> wireProperties(Mapping mapping) {
        JavaType type = mapper.constructType(mapping.type());
        BeanDescription description = mapping.outbound()
                ? mapper.getSerializationConfig().introspect(type)
                : mapper.getDeserializationConfig().introspect(type);
        Map<String, BeanPropertyDefinition> properties = new LinkedHashMap<>();
        for (BeanPropertyDefinition property : description.findProperties()) {
            boolean used = mapping.outbound() ? property.couldSerialize() : property.couldDeserialize();
            if (used) {
                properties.put(property.getName(), property);
            }
        }
        return properties;
    }

    private static boolean known(Mapping mapping, String field) {
        return KNOWN_DIFFERENCES.containsKey(mapping.schema() + "." + field);
    }

    // ---------- YAML ----------

    private static Map<String, Object> schema(String name) {
        Object schema = schemas.get(name);
        assertNotNull(schema, "the AsyncAPI has no schema " + name);
        return map(schema);
    }

    /** Follows a $ref to its schema; an inline schema is returned as it is. */
    private static Map<String, Object> resolve(Map<String, Object> property) {
        Object ref = property.get("$ref");
        if (ref instanceof String text && text.startsWith(SCHEMA_REF)) {
            return schema(text.substring(SCHEMA_REF.length()));
        }
        return property;
    }

    /** The values an enum schema documents (its enum, or its const); empty when it documents neither. */
    private static Set<String> documentedValues(Map<String, Object> schema) {
        if (schema.containsKey("const")) {
            return new TreeSet<>(Set.of(String.valueOf(schema.get("const"))));
        }
        return list(schema.getOrDefault("enum", List.of())).stream().filter(java.util.Objects::nonNull)
                .map(String::valueOf)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** The constants of the enum that can be published: all of them but {@link #UNPUBLISHED_VALUES}. */
    private static Set<String> publishedConstantsOf(Class<?> enumType) {
        Set<String> constants = constantsOf(enumType);
        constants.removeAll(UNPUBLISHED_VALUES.getOrDefault(enumType, Set.of()));
        return constants;
    }

    /** Every constant of the enum. */
    private static Set<String> constantsOf(Class<?> enumType) {
        return Arrays.stream(enumType.getEnumConstants())
                .map(constant -> ((Enum<?>) constant).name())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        assertTrue(value instanceof Map, "expected a YAML object but was " + value);
        return (Map<String, Object>) value;
    }

    private static List<?> list(Object value) {
        assertTrue(value instanceof List, "expected a YAML list but was " + value);
        return (List<?>) value;
    }

    private static boolean declaresRecordOrClass(Path source, String name) throws IOException {
        String code = Files.readString(source);
        return code.contains("record " + name + "(") || code.contains("class " + name + " ")
                || code.contains("class " + name + "{");
    }

    // ---------- table ----------

    private static Mapping out(String schema, Class<?> type) {
        return new Mapping(schema, type, true);
    }

    private static Mapping in(String schema, Class<?> type) {
        return new Mapping(schema, type, false);
    }

    private static Map<String, Mapping> mappings(Mapping... mappings) {
        Map<String, Mapping> bySchema = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (Mapping mapping : mappings) {
            assertTrue(seen.add(mapping.schema()), "schema listed twice: " + mapping.schema());
            bySchema.put(mapping.schema(), mapping);
        }
        return bySchema;
    }

    /** One payload schema and the record of the code that writes it or reads it. */
    private record Mapping(String schema, Class<?> type, boolean outbound) {
    }
}
