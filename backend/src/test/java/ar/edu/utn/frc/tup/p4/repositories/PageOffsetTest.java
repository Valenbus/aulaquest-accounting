package ar.edu.utn.frc.tup.p4.repositories;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The first row of a page never overflows: a page past what JPA can skip is empty, not a negative
 * offset that ends in a 500.
 */
class PageOffsetTest {

    @Test
    void theOffsetIsPageTimesSize() {
        assertEquals(OptionalInt.of(0), PageOffset.of(0, 20));
        assertEquals(OptionalInt.of(60), PageOffset.of(3, 20));
    }

    @Test
    void theLastOffsetAnIntCanHoldIsKept() {
        assertEquals(OptionalInt.of(Integer.MAX_VALUE), PageOffset.of(Integer.MAX_VALUE, 1));
    }

    @Test
    void aPageThatWouldOverflowIsEmpty() {
        assertEquals(OptionalInt.empty(), PageOffset.of(Integer.MAX_VALUE, 100));
        assertEquals(OptionalInt.empty(), PageOffset.of(21_474_837, 100));
    }
}
