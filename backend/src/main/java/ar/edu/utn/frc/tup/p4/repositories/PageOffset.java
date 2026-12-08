package ar.edu.utn.frc.tup.p4.repositories;

import java.util.OptionalInt;

/**
 * The first row of a page without int overflow: page times size in a
 * long, empty past what JPA can skip, a page no cohort can fill.
 */
public final class PageOffset {

    private PageOffset() {
    }

    /**
     * Returns the first row of the page for {@code setFirstResult}.
     * @param page zero-based page number
     * @param size rows per page
     * @return the offset, or empty when the page is past any possible row
     */
    public static OptionalInt of(int page, int size) {
        long offset = (long) page * size;
        return offset > Integer.MAX_VALUE ? OptionalInt.empty() : OptionalInt.of((int) offset);
    }
}
