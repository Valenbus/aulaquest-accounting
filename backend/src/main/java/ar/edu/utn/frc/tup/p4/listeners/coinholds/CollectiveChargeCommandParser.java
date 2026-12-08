package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseConfirmRequestedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedCollectiveChargeException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Reads and checks the format of a collective charge payload.
 *
 * <p>Only format: whether the holds exist, are PENDING and add up is decided
 * by {@link CollectiveChargeProcessor} with the rows at hand.</p>
 */
public final class CollectiveChargeCommandParser {

    /** Length of the id columns, which are CHAR(36). */
    private static final int MAX_EXTERNAL_ID_LENGTH = 36;

    /** Reader of the raw payload. */
    private final ObjectMapper mapper;

    /**
     * Keeps the mapper used to read the payload.
     * @param objectMapper reader of the raw JSON payload
     */
    public CollectiveChargeCommandParser(ObjectMapper objectMapper) {
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /**
     * Reads one collective charge command.
     * @param payload raw JSON payload of the envelope
     * @return the command, ready to validate against the stored holds
     * @throws MalformedCollectiveChargeException when a field is missing or malformed
     */
    public CollectiveChargeCommand parse(String payload) {
        CollectivePurchaseConfirmRequestedPayload raw = read(payload);
        String orderId = requireUuid(raw.orderId(), "order_id");
        String courseCohortId = requireExternalId(raw.courseCohortId(), "course_id");
        CollectiveSettlement settlement = CollectiveSettlement.from(raw.settlement())
                .orElseThrow(() -> malformed("settlement must be GOAL_REACHED or GOAL_FORFEITED"));
        BigDecimal total = requirePositive(raw.expectedTotalAmount());
        return new CollectiveChargeCommand(orderId, courseCohortId, requireHoldIds(raw.expectedHoldIds()),
                total, settlement);
    }

    private CollectivePurchaseConfirmRequestedPayload read(String payload) {
        try {
            return mapper.readValue(payload == null ? "" : payload,
                    CollectivePurchaseConfirmRequestedPayload.class);
        } catch (JsonProcessingException unreadable) {
            throw new MalformedCollectiveChargeException("Unreadable payload", unreadable);
        }
    }

    /**
     * Checks the listed holds: present, all UUID and without repeats.
     * @param rawIds ids as they arrived
     * @return the ids as UUID, in the order Market listed them
     */
    private static List<UUID> requireHoldIds(List<String> rawIds) {
        if (rawIds == null || rawIds.isEmpty()) {
            throw malformed("expected_hold_ids is required and cannot be empty");
        }
        Set<UUID> seen = new LinkedHashSet<>(rawIds.size());
        List<UUID> ids = new ArrayList<>(rawIds.size());
        for (String rawId : rawIds) {
            if (rawId == null || !Uuids.isUuid(rawId)) {
                throw malformed("expected_hold_ids carries a value that is not a UUID");
            }
            UUID id = UUID.fromString(rawId);
            // Compared as UUID and not as text: the same id in another capitalisation is
            // the same hold, and inside one batch it would be charged twice.
            if (!seen.add(id)) {
                throw malformed("expected_hold_ids repeats " + rawId);
            }
            ids.add(id);
        }
        return ids;
    }

    private static BigDecimal requirePositive(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw malformed("expected_total_amount is required and has to be positive");
        }
        return amount;
    }

    /**
     * Checks an id that the contract declares as a UUID, like the sibling hold parser.
     * @param value id as it arrived
     * @param field field name for the detail
     * @return the same value
     */
    private static String requireUuid(String value, String field) {
        if (!Uuids.isUuid(value)) {
            throw malformed(field + " is required and has to be a UUID");
        }
        return value;
    }

    private static String requireExternalId(String value, String field) {
        if (value == null || value.isBlank() || value.length() > MAX_EXTERNAL_ID_LENGTH) {
            throw malformed(field + " is required and cannot exceed " + MAX_EXTERNAL_ID_LENGTH + " characters");
        }
        return value;
    }

    private static MalformedCollectiveChargeException malformed(String message) {
        return new MalformedCollectiveChargeException(message, null);
    }
}
