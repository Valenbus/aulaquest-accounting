package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Reads the payload of a closure of Motor as a tree and validates by hand
 * only what Accounting uses; everything else is ignored. It is total: any
 * JSON gives either an answer or a MalformedInboundEventException for the
 * identity, never another exception. A bad field of a CHALLENGE_COMPLETED is
 * not an exception: it goes to the list of invalid fields, so Motor can be
 * answered with INVALID_PAYLOAD. Only a broken identity has nobody to answer.
 */
// Reads every field of Motor's closures and rectifications: that is its purpose.
@SuppressWarnings("PMD.GodClass")
final class ChallengeClosurePayloadReader {

    /** Longest id accepted: the columns that hold them are CHAR(36). */
    static final int MAX_ID_LENGTH = 36;

    /** Invalid field: the type of the challenge. */
    static final String CHALLENGE_TYPE = "challenge_type";

    /** Invalid field: the verdict of the attempt. */
    static final String RESULT_STATUS = "result.status";

    /** Invalid field: the block of resources. */
    static final String RESOURCES = "resources";

    /** Flag of Motor: a life is lost. */
    static final String SUBTRACT_LIVE = "subtract_live";

    /** Flag of Motor: a life is won. */
    static final String ADD_LIVE = "add_live";

    /** Reason of the rejection: the actor is not a valid professor or administrator. */
    static final String UNAUTHORIZED_ACTOR = "UNAUTHORIZED_ACTOR";

    /** Reason of the rejection: the reason of the reversal is missing or blank. */
    static final String REASON_REQUIRED = "REASON_REQUIRED";

    /** Reason of the rejection: the reason of the reversal does not fit the ledger. */
    static final String REASON_TOO_LONG = "REASON_TOO_LONG";

    /** Reason of the rejection: a field of the closure is invalid. */
    static final String REVERSAL_DATA_MISMATCH = "REVERSAL_DATA_MISMATCH";

    /** Reason of the rejection: the reversal ran out of retries on a technical failure. */
    static final String TECHNICAL_FAILURE = "TECHNICAL_FAILURE";

    /** Longest reason of a reversal: the description column of both ledgers. */
    static final int MAX_REASON_LENGTH = 100;

    /** Name of the field with the reason of the reversal. */
    private static final String REASON = "reason";

    /** Name of the field with who asked for the reversal. */
    private static final String REQUESTED_BY = "requested_by";

    /** Name of the field with the role of who asked. */
    private static final String REQUESTED_BY_ROLE = "requested_by_role";

    /** Name of the field with the student. */
    private static final String USER_ID = "id_user";

    /** Name of the field with the course. */
    private static final String COURSE_ID = "id_course";

    /** Name of the field with the attempt. */
    private static final String ATTEMPT_ID = "id_attempt";

    /** Invalid field: the revision of the rectified result. */
    static final String RESULT_REVISION = "result_revision";

    /** Invalid field: the verdict after the rectification. */
    static final String STATUS = "status";

    /** Invalid field: the total of coins of the rectified attempt. */
    static final String TARGET_COINS = "target_coins";

    /** Name of the field of resources with the amount. */
    private static final String COINS = "coins";

    /** Name of the field of resources with the breakdown of bonuses. */
    private static final String BONUSES = "bonuses";

    /** Name of the field of resources with the items spent. */
    private static final String ACTIVE_ITEM = "active_item";

    private ChallengeClosurePayloadReader() {
    }

    /**
     * Who and which attempt a closure is about.
     * @param studentId student that owns the attempt
     * @param courseId course of the attempt
     * @param attemptId attempt of Motor
     */
    record Identity(String studentId, String courseId, String attemptId) {
    }

    /**
     * Reads the identity of any closure.
     * @param event event of Motor
     * @return the identity
     * @throws MalformedInboundEventException if an id is missing or invalid
     */
    static Identity readIdentity(InboundEvent event) {
        JsonNode payload = event.payload();
        if (payload == null || !payload.isObject()) {
            throw malformed(event, "the payload is not an object");
        }
        return new Identity(id(event, payload, USER_ID), id(event, payload, COURSE_ID),
                id(event, payload, ATTEMPT_ID));
    }

    /**
     * Reads a CHALLENGE_COMPLETED, collecting every invalid field.
     * @param event event of Motor
     * @return the closure; check {@link ChallengeClosure#isValid()}
     * @throws MalformedInboundEventException if the identity is broken
     */
    static ChallengeClosure readCompleted(InboundEvent event) {
        Identity identity = readIdentity(event);
        JsonNode root = event.payload();
        List<String> invalid = new ArrayList<>();
        ChallengeType type = enumOf(root.get(CHALLENGE_TYPE), ChallengeType.class);
        AttemptStatus verdict = readVerdict(root.get("result"));
        if (type == null) {
            invalid.add(CHALLENGE_TYPE);
        }
        if (verdict == null) {
            invalid.add(RESULT_STATUS);
        }
        JsonNode resources = root.get(RESOURCES);
        boolean hasResources = resources != null && resources.isObject();
        boolean settles = type != null && type != ChallengeType.LIVES;
        if (settles && !hasResources) {
            invalid.add(RESOURCES);
        }
        BigDecimal coins = BigDecimal.ZERO;
        List<UUID> itemIds = List.of();
        ChallengeBonusReader.Bonuses bonuses = ChallengeBonusReader.NONE;
        if (settles && hasResources) {
            bonuses = ChallengeBonusReader.read(resources.get(BONUSES));
            coins = ChallengeCoinsReader.read(resources.get(COINS), verdict == AttemptStatus.APPROVED,
                    invalid);
            itemIds = ChallengeResourcesReader.readItems(resources.get(ACTIVE_ITEM), invalid);
        } else if (type == ChallengeType.LIVES && hasResources) {
            coins = ChallengeCoinsReader.lenient(resources.get(COINS));
        }
        List<String> unreadable = new ArrayList<>();
        boolean subtract = hasResources
                && ChallengeResourcesReader.flag(resources.get(SUBTRACT_LIVE), SUBTRACT_LIVE, unreadable);
        boolean add = hasResources
                && ChallengeResourcesReader.flag(resources.get(ADD_LIVE), ADD_LIVE, unreadable);
        return new ChallengeClosure(identity, List.copyOf(invalid), type, verdict, coins, subtract, add, itemIds,
                List.copyOf(unreadable), bonuses.coins(), bonuses.unreadable());
    }

    /**
     * Reads a CHALLENGE_RESULT_RECTIFIED: identity, revision, verdict and coins.
     * Every other field is ignored. A bad revision, verdict or total is not an
     * exception: it goes to the list of invalid fields.
     * @param event event of Motor
     * @return the rectification; check {@link ChallengeRectification#isValid()}
     * @throws MalformedInboundEventException if the identity is broken
     */
    static ChallengeRectification readRectification(InboundEvent event) {
        Identity identity = readIdentity(event);
        JsonNode root = event.payload();
        List<String> invalid = new ArrayList<>();
        Integer revision = readRevision(root.get(RESULT_REVISION));
        if (revision == null) {
            invalid.add(RESULT_REVISION);
        }
        AttemptStatus status = readStatus(root.get(STATUS));
        if (status == null) {
            invalid.add(STATUS);
        }
        JsonNode coinsNode = root.get(TARGET_COINS);
        BigDecimal coins = coinsNode == null || coinsNode.isNull() ? null : ChallengeCoinsReader.valid(coinsNode);
        // A disapproved attempt is worth nothing: any other total is a field of Motor
        // that is wrong.
        boolean impossible = status == AttemptStatus.DISAPPROVE && coins != null && coins.signum() != 0;
        boolean invalidCoins = coins == null || coins.signum() < 0 || impossible;
        if (invalidCoins) {
            invalid.add(TARGET_COINS);
        }
        return new ChallengeRectification(identity, revision, status, invalidCoins ? null : coins, invalid);
    }

    // The exact APPROVED or DISAPPROVE, or null.
    private static AttemptStatus readStatus(JsonNode node) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        return switch (node.asText()) {
            case "APPROVED" -> AttemptStatus.APPROVED;
            case "DISAPPROVE" -> AttemptStatus.DISAPPROVE;
            default -> null;
        };
    }

    /**
     * Reads only the revision of a rectification, to answer a technical failure.
     * @param event event of Motor
     * @return the revision, or null if it is missing or invalid
     */
    static Integer readRevision(InboundEvent event) {
        JsonNode root = event.payload();
        return root == null ? null : readRevision(root.get(RESULT_REVISION));
    }

    // An integer of at least 1, or null.
    private static Integer readRevision(JsonNode node) {
        boolean valid = node != null && node.isIntegralNumber() && node.canConvertToInt() && node.intValue() >= 1;
        return valid ? node.intValue() : null;
    }

    /**
     * Reads a CHALLENGE_REVERSED: the original closure, the reason and who
     * asked. The first failure (actor, reason, closure field) is the rejection.
     * @param event event of Motor
     * @return the reversal; check {@link ChallengeReversal#rejection()}
     * @throws MalformedInboundEventException if the identity is broken
     */
    static ChallengeReversal readReversal(InboundEvent event) {
        ChallengeClosure closure = readCompleted(event);
        JsonNode root = event.payload();
        UUID requestedBy = readUuid(root.get(REQUESTED_BY));
        ActorRole role = readActorRole(root.get(REQUESTED_BY_ROLE));
        JsonNode reasonNode = root.get(REASON);
        String reason = reasonNode != null && reasonNode.isTextual() ? reasonNode.asText() : null;
        return new ChallengeReversal(closure, reason, requestedBy, role,
                rejectionOf(requestedBy, role, reason, closure));
    }

    private static String rejectionOf(UUID requestedBy, ActorRole role, String reason, ChallengeClosure closure) {
        if (requestedBy == null || role == null) {
            return UNAUTHORIZED_ACTOR;
        }
        if (reason == null || reason.isBlank()) {
            return REASON_REQUIRED;
        }
        if (reason.length() > MAX_REASON_LENGTH) {
            return REASON_TOO_LONG;
        }
        return closure.isValid() ? null : REVERSAL_DATA_MISMATCH;
    }

    private static UUID readUuid(JsonNode node) {
        if (node == null || !node.isTextual() || node.asText().length() > MAX_ID_LENGTH) {
            return null;
        }
        try {
            return UUID.fromString(node.asText());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    // Only a professor or an administrator may ask, whatever Motor sends.
    // SERVICE is Market's purchase refund (#435), never Motor's: even
    // lives_ledgers rejects it.
    private static ActorRole readActorRole(JsonNode node) {
        ActorRole role = enumOf(node, ActorRole.class);
        return role == ActorRole.ADMIN || role == ActorRole.PROFESSOR ? role : null;
    }

    private static AttemptStatus readVerdict(JsonNode result) {
        return result != null && result.isObject() ? enumOf(result.get("status"), AttemptStatus.class) : null;
    }

    private static <E extends Enum<E>> E enumOf(JsonNode node, Class<E> type) {
        if (node == null || !node.isTextual()) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equals(node.asText())) {
                return constant;
            }
        }
        return null;
    }

    private static String id(InboundEvent event, JsonNode payload, String name) {
        JsonNode node = payload.get(name);
        if (node == null || !node.isTextual() || node.asText().isBlank()
                || node.asText().length() > MAX_ID_LENGTH) {
            throw malformed(event, name + " must be a text of 1 to " + MAX_ID_LENGTH + " characters");
        }
        return node.asText();
    }

    private static MalformedInboundEventException malformed(InboundEvent event, String reason) {
        return new MalformedInboundEventException(event.eventType() + " " + event.eventId() + ": " + reason,
                null);
    }
}
