package ar.edu.utn.frc.tup.p4.exceptions.accounts;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;

import java.util.List;

/** Invalid pagination input for the ranking summary. */
public final class InvalidRankingPageQueryException extends BusinessException {
    private static final long serialVersionUID = 1L;

    public InvalidRankingPageQueryException(String message, List<FieldErrorDetail> invalidFields) {
        super(ApiErrorCode.INVALID_QUERY, message, invalidFields);
    }
}
