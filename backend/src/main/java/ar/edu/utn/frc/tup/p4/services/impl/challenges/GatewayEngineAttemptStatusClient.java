package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatusRequest;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatusResponse;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.challenges.EngineAttemptStatusClient;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Batch query of attempt status over the Gateway, as a service. The route and
 * the JSON names are those of tpi-engine-challenge#433 (merged 2026-10-30).
 */
@Slf4j
@Component
public class GatewayEngineAttemptStatusClient implements EngineAttemptStatusClient {

    /** Route of the query, relative to the Gateway. */
    static final String PATH = "/api/engine-challenge/attempts/status";

    /** Most ids the engine accepts in one call. */
    static final int MAX_BATCH = 100;

    /** Shape of an attempt id the engine accepts (case-insensitive). */
    private static final Pattern UUID_FORMAT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", Pattern.CASE_INSENSITIVE);

    /** Calls other services as Accounting. */
    private final GatewayClient gateway;

    /** Ids per call. */
    private final int batchSize;

    /**
     * Wires the collaborators.
     * @param gatewayClient Gateway client
     * @param idsPerCall ids per call, from 1 to 100
     */
    public GatewayEngineAttemptStatusClient(GatewayClient gatewayClient,
            @Value("${app.challenges.stale-reservations.batch-size:100}") int idsPerCall) {
        if (idsPerCall < 1 || idsPerCall > MAX_BATCH) {
            throw new IllegalArgumentException(
                    "app.challenges.stale-reservations.batch-size must be between 1 and " + MAX_BATCH);
        }
        this.gateway = gatewayClient;
        this.batchSize = idsPerCall;
    }

    /** {@inheritDoc} */
    @Override
    public Map<String, EngineAttemptStatus> statusOf(Collection<String> attemptIds) {
        List<String> ids = askableIds(attemptIds);
        Map<String, EngineAttemptStatus> result = new HashMap<>();
        for (int from = 0; from < ids.size(); from += batchSize) {
            List<String> batch = ids.subList(from, Math.min(from + batchSize, ids.size()));
            Optional<Map<String, EngineAttemptStatus>> rows = answerOf(batch);
            if (rows.isEmpty()) {
                log.warn("Challenge engine answered an invalid batch of {} attempts: none is released",
                        batch.size());
            } else {
                result.putAll(rows.get());
            }
        }
        return result;
    }

    // The engine rejects the whole call for an id that is not a UUID (400),
    // so such an id would also take down the other ids of its batch on every
    // run: it is never asked.
    private static List<String> askableIds(Collection<String> attemptIds) {
        List<String> ids = new ArrayList<>();
        for (String id : new LinkedHashSet<>(attemptIds)) {
            if (id != null && UUID_FORMAT.matcher(id).matches()) {
                ids.add(id);
            } else {
                log.warn("Challenge engine query skips an attempt id that is not a UUID: {}", id);
            }
        }
        return ids;
    }

    // A batch the engine rejects or answers with something unreadable
    // (BAD_RESPONSE) only loses that batch. The other reasons (auth, outage)
    // would fail every batch, so they still stop the whole query.
    private Optional<Map<String, EngineAttemptStatus>> answerOf(List<String> batch) {
        try {
            return validRows(batch, ask(batch));
        } catch (GatewayCallException failure) {
            if (failure.getReason() != GatewayCallException.Reason.BAD_RESPONSE) {
                throw failure;
            }
            log.warn("Challenge engine rejected a batch of {} attempts: {}", batch.size(), failure.getMessage());
            return Optional.empty();
        }
    }

    private EngineAttemptStatusResponse ask(List<String> batch) {
        return gateway.post(ServiceTarget.ENGINE_ATTEMPT_STATUS, PATH,
                new EngineAttemptStatusRequest(List.copyOf(batch)), EngineAttemptStatusResponse.class);
    }

    // Empty if the answer does not match: another id, a missing id or a repeated row.
    private static Optional<Map<String, EngineAttemptStatus>> validRows(List<String> asked,
                                                              EngineAttemptStatusResponse response) {
        if (response.attempts() == null || response.attempts().size() != asked.size()) {
            return Optional.empty();
        }
        Map<String, String> askedByKey = new HashMap<>();
        asked.forEach(id -> askedByKey.put(key(id), id));
        Map<String, EngineAttemptStatus> rows = new HashMap<>();
        for (EngineAttemptStatus row : response.attempts()) {
            String original = row == null || row.attemptId() == null ? null : askedByKey.get(key(row.attemptId()));
            if (original == null || rows.put(original, row) != null) {
                return Optional.empty();
            }
        }
        return Optional.of(rows);
    }

    private static String key(String id) {
        return id.toLowerCase(Locale.ROOT);
    }
}
