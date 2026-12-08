package ar.edu.utn.frc.tup.archfixtures.coding;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.ErrorApi;

import java.util.Map;

/** Un handler como tiene que ser: arma el error con ErrorApi.of. */
public class FixtureErrorHandler {

    public ErrorApi notFound(String path) {
        return ErrorApi.of(ApiErrorCode.RESOURCE_NOT_FOUND, "Not found", path, Map.of());
    }
}
