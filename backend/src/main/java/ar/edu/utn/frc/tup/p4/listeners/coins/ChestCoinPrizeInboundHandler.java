package ar.edu.utn.frc.tup.p4.listeners.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrize;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService.Outcome;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService.Result;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Connects Market's CHEST_REWARD_CREDIT (market.events, #419) with {@link ChestCoinPrizeService}.
 * It is the coins prize of a chest bought in the store, not the chest minigame prize, which is
 * credited by HTTP (POST .../chest-rewards).
 *
 * <p>Malformed, straight to the DLT: a payload that is not an object, student_id, course_id or
 * order_id missing, not text, blank or longer than 36 characters, or an amount that is not a whole
 * JSON number from 1 to 999,999. A refused prize is final too: Market does not wait for an answer
 * (its DEC-034), so it goes to the DLT with its reason as the rejection code, where it can be
 * reprocessed (for example, once the student is enrolled again). Only this listener knows the
 * refusal is final: the account existed when Market's hold was confirmed, so a missing account
 * is never a race with the enrollment.</p>
 */
@Component
@ConditionalOnProperty(name = {"app.coins.chest-coin-prize.enabled", "app.coins.writer.enabled"},
        havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public class ChestCoinPrizeInboundHandler implements InboundEventHandler {

    /** Event type Market publishes; the coins entry has its own name, CHEST_COIN_PRIZE_CREDIT. */
    static final String CHEST_REWARD_CREDIT = "CHEST_REWARD_CREDIT";

    /** Identity fields of the payload. */
    private static final List<String> TEXT_FIELDS = List.of("student_id", "course_id", "order_id");

    /** Name of the amount in the payload. */
    private static final String AMOUNT_FIELD = "amount";

    /** Length of the id columns, which are CHAR(36). */
    private static final int MAX_IDENTIFIER_LENGTH = 36;

    /** Largest prize Market draws (its ChestLimits.MAX_COIN_PRIZE). */
    private static final BigDecimal MAX_AMOUNT = BigDecimal.valueOf(999_999);

    /** Idempotency, credit and audit. */
    private final ChestCoinPrizeService service;

    /** Common snake_case mapper of Kafka. */
    private final ObjectMapper mapper;

    /**
     * Wires the collaborators.
     * @param prizeService idempotency, credit and audit
     * @param objectMapper common snake_case mapper of Kafka
     */
    public ChestCoinPrizeInboundHandler(ChestCoinPrizeService prizeService, ObjectMapper objectMapper) {
        this.service = Objects.requireNonNull(prizeService, "service");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
    }

    /** {@inheritDoc} */
    @Override
    public String topic() {
        return InboundTopic.MARKET_EVENTS.topicName();
    }

    /** {@inheritDoc} */
    @Override
    public Set<String> eventTypes() {
        return Set.of(CHEST_REWARD_CREDIT);
    }

    /** {@inheritDoc} */
    @Override
    public void handle(InboundEvent event) {
        ChestCoinPrize prize = read(event);
        Result result = service.credit(event.eventId(), event.eventType(), event.producer(), prize,
                amountOf(event, prize));
        if (result.outcome() == Outcome.REJECTED) {
            throw rejected(event, prize, result.reason());
        }
    }

    private ChestCoinPrize read(InboundEvent event) {
        JsonNode payload = event.payload();
        if (payload == null || !payload.isObject()) {
            throw malformed(event, "payload is not an object", null);
        }
        for (String field : TEXT_FIELDS) {
            JsonNode value = payload.get(field);
            if (value == null || !value.isTextual() || value.asText().isBlank()
                    || value.asText().length() > MAX_IDENTIFIER_LENGTH) {
                throw malformed(event, field + " is required and has to be a text of up to "
                        + MAX_IDENTIFIER_LENGTH + " characters", null);
            }
        }
        JsonNode amount = payload.get(AMOUNT_FIELD);
        if (amount == null || !amount.isNumber()) {
            throw malformed(event, "amount is required and has to be a JSON number", null);
        }
        try {
            return mapper.treeToValue(payload, ChestCoinPrize.class);
        } catch (JsonProcessingException | IllegalArgumentException unreadable) {
            throw malformed(event, "unreadable payload", unreadable);
        }
    }

    private static BigDecimal amountOf(InboundEvent event, ChestCoinPrize prize) {
        BigDecimal amount = prize.amount();
        boolean whole = amount != null && amount.stripTrailingZeros().scale() <= 0;
        if (!whole || amount.signum() <= 0 || amount.compareTo(MAX_AMOUNT) > 0) {
            throw malformed(event, "amount has to be a whole number from 1 to " + MAX_AMOUNT, null);
        }
        return amount.setScale(0);
    }

    private static RejectedInboundEventException rejected(InboundEvent event, ChestCoinPrize prize,
                                                          ChestCoinPrizeRejectionReason reason) {
        return new RejectedInboundEventException(reason.name(), CHEST_REWARD_CREDIT + " " + event.eventId()
                + " rechazado: el premio en monedas del cofre de la orden " + prize.orderId() + " no se acredito ("
                + reason.name() + ") para el alumno " + prize.studentId() + " en la cohorte "
                + prize.courseCohortId() + ". El cofre ya se cobro. Si la cuenta vuelve a estar activa, se puede "
                + "reprocesar desde market.events.DLT; reintentar ahora no cambia el resultado.", null);
    }

    private static MalformedInboundEventException malformed(InboundEvent event, String reason, Throwable cause) {
        String message = CHEST_REWARD_CREDIT + " " + event.eventId() + ": " + reason;
        return cause == null ? new MalformedInboundEventException(message)
                : new MalformedInboundEventException(message, cause);
    }
}
