package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldConfirmRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreateRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldIncreaseRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleaseRequestedPayload;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedHoldCommandException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Format validation of the hold command payloads, before any business rule.
 * orderId and holdId must be canonical UUIDs, as the coin_holds model says.
 */
public final class HoldCommandParser {

    /** Length of the external id columns (CHAR(36)). */
    private static final int MAX_EXTERNAL_ID_LENGTH = 36;
    /** Release reasons Market may send; the other two are Accounting's. */
    private static final Set<HoldReleaseReason> MARKET_RELEASE_REASONS = EnumSet.of(
            HoldReleaseReason.AUCTION_LOST, HoldReleaseReason.AUCTION_CANCELLED,
            HoldReleaseReason.AUCTION_BID_WITHDRAWN, HoldReleaseReason.PURCHASE_NOT_COMPLETED,
            HoldReleaseReason.COLLECTIVE_GOAL_NOT_REACHED, HoldReleaseReason.COLLECTIVE_CANCELLED,
            HoldReleaseReason.COLLECTIVE_LATE_CONTRIBUTION);
    /** Separator of the studentId:courseId partition key. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Reader of the raw JSON payload. */
    private final ObjectMapper mapper;

    /**
     * Creates the parser.
     * @param objectMapper reader of the raw JSON payload
     */
    public HoldCommandParser(ObjectMapper objectMapper) {
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /**
     * Turns a raw payload into a command whose format is valid.
     * @param context envelope data of the command
     * @param payload raw JSON payload
     * @return the validated command
     * @throws MalformedHoldCommandException when a field is missing or malformed
     */
    public HoldCommand parse(HoldCommandContext context, String payload) {
        return switch (context.commandType()) {
            case HOLD_CREATE_REQUESTED -> create(context, payload);
            case HOLD_INCREASE_REQUESTED -> increase(context, payload);
            case HOLD_CONFIRM_REQUESTED -> confirm(context, payload);
            case HOLD_RELEASE_REQUESTED -> release(context, payload);
            case HOLD_EXPIRY_EXTEND_REQUESTED -> throw new IllegalArgumentException(
                    "HOLD_EXPIRY_EXTEND_REQUESTED is read by parseExpiryExtension");
        };
    }

    /**
     * Turns a raw HOLD_EXPIRY_EXTEND_REQUESTED payload into a valid-format command.
     * Whether the date is in the future is a business rule: the service checks it.
     * @param context envelope data of the command
     * @param payload raw JSON payload
     * @return the validated command
     * @throws MalformedHoldCommandException when a field is missing or malformed
     */
    public HoldExpiryExtendCommand parseExpiryExtension(HoldCommandContext context, String payload) {
        HoldExpiryExtendRequestedPayload raw = read(context, payload, HoldExpiryExtendRequestedPayload.class);
        if (!Uuids.isUuid(raw.orderId())) {
            throw malformed("order_id without UUID format", HoldRejectionTarget.ofEvent(context.eventId()));
        }
        if (!isExternalId(raw.courseId())) {
            // Without a readable course the order is all that is left to key by.
            throw malformed("Missing or oversized course_id",
                    new HoldRejectionTarget(null, raw.orderId(), raw.orderId()));
        }
        HoldRejectionTarget target = HoldRejectionTarget.ofOrder(raw.courseId(), raw.orderId());
        if (raw.newExpiresAt() == null) {
            throw malformed("Missing new_expires_at", target);
        }
        try {
            return new HoldExpiryExtendCommand(raw.courseId(), raw.orderId(), Instant.parse(raw.newExpiresAt()));
        } catch (DateTimeParseException unparseable) {
            throw new MalformedHoldCommandException("new_expires_at is not an ISO-8601 instant", target,
                    unparseable);
        }
    }

    private HoldCommand create(HoldCommandContext context, String payload) {
        HoldCreateRequestedPayload raw = read(context, payload, HoldCreateRequestedPayload.class);
        boolean studentOk = isExternalId(raw.studentId()) && isExternalId(raw.courseId());
        String partitionKey = studentOk
                ? raw.studentId() + PARTITION_SEPARATOR + raw.courseId() : context.eventId();
        if (!Uuids.isUuid(raw.orderId())) {
            throw malformed("order_id without UUID format",
                    new HoldRejectionTarget(null, context.eventId(), partitionKey));
        }
        HoldRejectionTarget target = new HoldRejectionTarget(null, raw.orderId(), partitionKey);
        if (!studentOk) {
            throw malformed("Missing or oversized student_id or course_id", target);
        }
        HoldOrderType orderType = enumOf(HoldOrderType.class, raw.orderType());
        if (orderType == null) {
            throw malformed("Unknown order_type", target);
        }
        if (raw.amount() == null) {
            throw malformed("Missing amount", target);
        }
        return new HoldCommand.Create(raw.studentId(), raw.courseId(), raw.orderId(), orderType,
                raw.amount(), raw.ttlSeconds(), purchaseReference(raw, target));
    }

    // offer_id y credits_quantity son opcionales y opacos (#434): solo se rechaza lo
    // que no entraria en coin_holds, nunca se interpreta el valor. Las reglas de rango
    // viven en HoldPurchaseReference; aca solo se lee credits_quantity estricto.
    private static HoldPurchaseReference purchaseReference(HoldCreateRequestedPayload raw,
                                                           HoldRejectionTarget target) {
        Integer creditsQuantity = strictInteger(raw.creditsQuantity(), target);
        if (raw.offerId() == null && creditsQuantity == null) {
            return HoldPurchaseReference.NONE;
        }
        try {
            return new HoldPurchaseReference(raw.offerId(), creditsQuantity);
        } catch (IllegalArgumentException outOfRange) {
            throw new MalformedHoldCommandException(outOfRange.getMessage(), target, outOfRange);
        }
    }

    // Solo un literal entero que entre en un int: el mapper truncaria 1.5 a 1 y
    // convertiria "50" en 50 sin avisar, y es el dato que LLM compara.
    private static Integer strictInteger(JsonNode node, HoldRejectionTarget target) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt()) {
            throw malformed("credits_quantity must be an integer literal", target);
        }
        return node.intValue();
    }

    private HoldCommand increase(HoldCommandContext context, String payload) {
        HoldIncreaseRequestedPayload raw = read(context, payload, HoldIncreaseRequestedPayload.class);
        UUID holdId = holdIdOf(context, raw.holdId());
        if (raw.newTotalAmount() == null) {
            throw malformed("Missing new_total_amount", holdTarget(holdId));
        }
        return new HoldCommand.Increase(holdId, raw.newTotalAmount());
    }

    private HoldCommand confirm(HoldCommandContext context, String payload) {
        HoldConfirmRequestedPayload raw = read(context, payload, HoldConfirmRequestedPayload.class);
        UUID holdId = holdIdOf(context, raw.holdId());
        if (raw.settlement() == null) {
            return new HoldCommand.Confirm(holdId);
        }
        // Absent keeps the old debit; an inexact value would mislabel it.
        AuctionSettlement settlement = enumOf(AuctionSettlement.class, raw.settlement());
        if (settlement == null) {
            throw malformed("Unknown settlement: " + raw.settlement(), holdTarget(holdId));
        }
        return new HoldCommand.Confirm(holdId, settlement);
    }

    private HoldCommand release(HoldCommandContext context, String payload) {
        HoldReleaseRequestedPayload raw = read(context, payload, HoldReleaseRequestedPayload.class);
        UUID holdId = holdIdOf(context, raw.holdId());
        HoldReleaseReason reason = enumOf(HoldReleaseReason.class, raw.releaseReason());
        if (!MARKET_RELEASE_REASONS.contains(reason)) {
            // TTL_EXPIRED or ACCOUNT_DEACTIVATED from Market breaks the contract.
            throw malformed("release_reason not accepted from Market: " + raw.releaseReason(),
                    holdTarget(holdId));
        }
        return new HoldCommand.Release(holdId, reason);
    }

    private <T> T read(HoldCommandContext context, String payload, Class<T> type) {
        T raw = null;
        if (payload != null) {
            try {
                raw = mapper.readValue(payload, type);
            } catch (JsonProcessingException unreadable) {
                throw new MalformedHoldCommandException("Unreadable payload",
                        HoldRejectionTarget.ofEvent(context.eventId()), unreadable);
            }
        }
        if (raw == null) {
            throw malformed("Missing payload", HoldRejectionTarget.ofEvent(context.eventId()));
        }
        return raw;
    }

    private static UUID holdIdOf(HoldCommandContext context, String holdId) {
        if (!Uuids.isUuid(holdId)) {
            throw malformed("hold_id without UUID format", HoldRejectionTarget.ofEvent(context.eventId()));
        }
        return UUID.fromString(holdId);
    }

    private static HoldRejectionTarget holdTarget(UUID holdId) {
        return new HoldRejectionTarget(holdId.toString(), holdId.toString(), null);
    }

    private static MalformedHoldCommandException malformed(String message, HoldRejectionTarget target) {
        return new MalformedHoldCommandException(message, target, null);
    }

    private static <E extends Enum<E>> E enumOf(Class<E> type, String value) {
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(value)) {
                return constant;
            }
        }
        return null;
    }

    private static boolean isExternalId(String value) {
        return value != null && !value.isBlank() && value.length() <= MAX_EXTERNAL_ID_LENGTH;
    }
}
