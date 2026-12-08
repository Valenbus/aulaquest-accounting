package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationRule.Decision;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The rule that turns an answer of the engine into release or keep (D3). */
class StaleReservationRuleTest {

    private static final Instant NOW = Instant.parse("2026-10-30T12:00:00Z");
    private static final Duration MARGIN = Duration.ofHours(1);
    private static final Instant LONG_AGO = NOW.minus(Duration.ofHours(5));
    private static final Instant INSIDE_MARGIN = NOW.minus(Duration.ofMinutes(10));

    private static EngineAttemptStatus row(Boolean found, String status, Boolean closed, Instant completedAt,
                                           Boolean published) {
        return new EngineAttemptStatus("a-1", found, status, closed, null, completedAt, published);
    }

    private static Decision decide(EngineAttemptStatus row) {
        return StaleReservationRule.decide(row, NOW, MARGIN);
    }

    @Test
    @DisplayName("found=false se libera")
    void notFoundIsReleased() {
        assertEquals(Decision.RELEASE_NOT_FOUND, decide(row(false, null, null, null, null)));
    }

    @Test
    @DisplayName("closed=false no se libera")
    void openIsKept() {
        assertEquals(Decision.KEEP, decide(row(true, "STARTED", false, null, null)));
    }

    @Test
    @DisplayName("Cerrado, con el evento publicado y fuera del margen: se libera")
    void closedPublishedOutsideTheMarginIsReleased() {
        assertEquals(Decision.RELEASE_CLOSED, decide(row(true, "COMPLETED", true, LONG_AGO, true)));
    }

    @Test
    @DisplayName("Cerrado, sin registro del evento (null) y fuera del margen: se libera")
    void closedWithoutRecordOutsideTheMarginIsReleased() {
        assertEquals(Decision.RELEASE_CLOSED, decide(row(true, "FAILED", true, LONG_AGO, null)));
    }

    @Test
    @DisplayName("Cerrado con el evento todavia no publicado: no se libera")
    void closedNotYetPublishedIsKept() {
        assertEquals(Decision.KEEP, decide(row(true, "COMPLETED", true, LONG_AGO, false)));
    }

    @Test
    @DisplayName("Cerrado hace menos del margen: no se libera")
    void closedInsideTheMarginIsKept() {
        assertEquals(Decision.KEEP, decide(row(true, "COMPLETED", true, INSIDE_MARGIN, true)));
    }

    @Test
    @DisplayName("Justo en el limite del margen ya cuenta como pasado")
    void exactlyAtTheMarginIsReleased() {
        assertEquals(Decision.RELEASE_CLOSED, decide(row(true, "COMPLETED", true, NOW.minus(MARGIN), true)));
    }

    @Test
    @DisplayName("Cerrado sin completed_at: cuenta como fuera del margen (D3)")
    void closedWithoutCompletedAtIsReleased() {
        assertEquals(Decision.RELEASE_CLOSED, decide(row(true, "COMPLETED", true, null, true)));
    }

    @Test
    @DisplayName("Un status desconocido no rompe: manda closed")
    void anUnknownStatusDoesNotBreak() {
        assertEquals(Decision.KEEP, decide(row(true, "SOMETHING_NEW", false, null, null)));
        assertEquals(Decision.RELEASE_CLOSED, decide(row(true, "SOMETHING_NEW", true, LONG_AGO, true)));
    }

    @Test
    @DisplayName("Sin fila o con campos ausentes nunca se libera por error")
    void missingDataIsKept() {
        assertEquals(Decision.KEEP, decide(null));
        assertEquals(Decision.KEEP, decide(row(null, null, null, null, null)));
        assertEquals(Decision.KEEP, decide(row(true, null, null, LONG_AGO, true)));
    }
}
