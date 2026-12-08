package ar.edu.utn.frc.tup.p4.services.jobs;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SCALE-09: ids that fail every run do not take the whole batch of the expiration jobs. */
class FailedIdParkingTest {

    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");
    private static final int BATCH = 3;
    private static final RuntimeException BROKEN_ROW = new IllegalStateException("Expected AVAILABLE");

    private final FailedIdParking parking = new FailedIdParking(Duration.ofMinutes(15));
    private final List<UUID> due = IntStream.range(0, 6).mapToObj(i -> UUID.randomUUID()).toList();

    // The listing of the repository: the first ids in their order, up to the limit.
    private List<UUID> listing(int limit) {
        return new ArrayList<>(due.subList(0, Math.min(limit, due.size())));
    }

    private void failThreeTimes(UUID id) {
        for (int failure = 0; failure < FailedIdParking.FAILURES_TO_PARK; failure++) {
            parking.failed(id, NOW, BROKEN_ROW);
        }
    }

    @Test
    @DisplayName("Un id se aparta recien al tercer fallo seguido, y el lote siguiente llega a los demas")
    void anIdIsSetAsideOnlyAfterThreeFailures() {
        UUID first = due.get(0);

        assertEquals(FailedIdParking.Outcome.COUNTED, parking.failed(first, NOW, BROKEN_ROW));
        assertEquals(FailedIdParking.Outcome.COUNTED, parking.failed(first, NOW, BROKEN_ROW));
        assertTrue(parking.nextBatch(this::listing, BATCH, NOW).contains(first), "todavia se intenta");
        assertEquals(FailedIdParking.Outcome.PARKED, parking.failed(first, NOW, BROKEN_ROW));

        assertEquals(due.subList(1, 4), parking.nextBatch(this::listing, BATCH, NOW.plusSeconds(45)));
    }

    @Test
    @DisplayName("Revision de #544: una falla de la base no cuenta, asi un parpadeo de MySQL no aparta ids sanos")
    void aDatabaseFailureIsNotCounted() {
        UUID first = due.get(0);
        RuntimeException noConnection = new CannotCreateTransactionException("Communications link failure");
        RuntimeException lockTimeout = new CannotAcquireLockException("Lock wait timeout exceeded");

        for (int failure = 0; failure < 5; failure++) {
            assertEquals(FailedIdParking.Outcome.TRANSIENT, parking.failed(first, NOW, noConnection));
            assertEquals(FailedIdParking.Outcome.TRANSIENT, parking.failed(first, NOW,
                    new IllegalStateException("wrapped", lockTimeout)));
        }

        assertEquals(0, parking.size());
        assertTrue(parking.nextBatch(this::listing, BATCH, NOW).contains(first));
    }

    @Test
    @DisplayName("Un id que paso reinicia su cuenta de fallos")
    void aSuccessResetsTheCount() {
        UUID first = due.get(0);
        parking.failed(first, NOW, BROKEN_ROW);
        parking.failed(first, NOW, BROKEN_ROW);

        parking.succeeded(first);

        assertEquals(FailedIdParking.Outcome.COUNTED, parking.failed(first, NOW, BROKEN_ROW));
    }

    @Test
    @DisplayName("Un dato roto de la base (integridad) si cuenta: no es transitorio")
    void anIntegrityFailureCounts() {
        assertEquals(FailedIdParking.Outcome.COUNTED,
                parking.failed(due.get(0), NOW, new DataIntegrityViolationException("chk_inventory_items")));
    }

    @Test
    @DisplayName("Cumplido el plazo, un id apartado vuelve a intentarse")
    void aParkedIdIsTriedAgainAfterItsWait() {
        failThreeTimes(due.get(0));

        assertFalse(parking.nextBatch(this::listing, BATCH, NOW.plus(Duration.ofMinutes(14))).contains(due.get(0)));
        assertTrue(parking.nextBatch(this::listing, BATCH, NOW.plus(Duration.ofMinutes(15))).contains(due.get(0)));
        assertEquals(0, parking.size());
    }

    @Test
    @DisplayName("Revision de #544: con el tope lleno no se aparta y el resultado lo dice")
    void aFullParkingSaysSo() {
        for (int i = 0; i < FailedIdParking.MAX_PARKED; i++) {
            failThreeTimes(UUID.randomUUID());
        }
        UUID late = UUID.randomUUID();
        parking.failed(late, NOW, BROKEN_ROW);
        parking.failed(late, NOW, BROKEN_ROW);

        FailedIdParking.Outcome outcome = parking.failed(late, NOW, BROKEN_ROW);

        assertEquals(FailedIdParking.Outcome.FULL, outcome);
        assertEquals(FailedIdParking.MAX_PARKED, parking.size());
        assertTrue(parking.nextTry(outcome).contains("next run"), parking.nextTry(outcome));
    }
}
