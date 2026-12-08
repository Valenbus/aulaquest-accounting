package ar.edu.utn.frc.tup.p4.dtos.accounts;

import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidRankingPageQueryException;

import java.util.ArrayList;
import java.util.List;

/** Requested zero-based page of ranking input. */
public record RankingPageQuery(int page, int size) {
    /** Default size as an annotation-compatible constant. */
    public static final String DEFAULT_SIZE = "500";
    public static final int MAX_SIZE = 1000;

    /** Validates bounds before the repository calculates an offset. */
    public RankingPageQuery {
        List<FieldErrorDetail> invalidFields = new ArrayList<>();
        if (page < 0) {
            invalidFields.add(FieldErrorDetail.outOfRange("page", 0, null));
        }
        if (size < 1 || size > MAX_SIZE) {
            invalidFields.add(FieldErrorDetail.outOfRange("size", 1, MAX_SIZE));
        }
        if (!invalidFields.isEmpty()) {
            throw new InvalidRankingPageQueryException("Invalid ranking page or size", invalidFields);
        }
    }
}
