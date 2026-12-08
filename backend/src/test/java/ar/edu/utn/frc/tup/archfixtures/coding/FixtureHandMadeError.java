package ar.edu.utn.frc.tup.archfixtures.coding;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Un handler que arma el ErrorApi con new y pierde el request_id. */
public class FixtureHandMadeError {

    public ErrorApi notFound(String path) {
        return new ErrorApi(ErrorApi.PROBLEM_TYPE, "Not Found", 404, "Not found", path,
                ApiErrorCode.RESOURCE_NOT_FOUND.code(), Map.of(), List.of(), Instant.now(), "RESOURCE_NOT_FOUND",
                "Not found", path, null, Map.of());
    }
}
