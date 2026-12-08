package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.controllers.challenges.ChallengeReservationRejectionCause;
import ar.edu.utn.frc.tup.p4.dtos.AccountingErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The catalog for the front (docs/api_doc/error-catalog.md) and the three
 * enums list the same codes: every code with its HTTP status, every field
 * code, and the code of every cause the front reads today in error. A code
 * added to an enum without its row, or a row left behind, fails the build:
 * the catalog cannot fall out of date.
 */
class ErrorCodeCatalogTest {

    private static final Path CATALOG = Path.of("docs/api_doc/error-catalog.md");

    /** First backtick-quoted cell of a table row, and the cell after it. */
    private static final Pattern ROW = Pattern.compile("^\\| `([A-Z_]+)` \\| ([^|]*)\\|");

    private static Map<String, List<String[]>> sections;

    @BeforeAll
    static void readCatalog() throws IOException {
        sections = new LinkedHashMap<>();
        List<String[]> current = null;
        for (String line : Files.readAllLines(CATALOG)) {
            if (line.startsWith("## ")) {
                current = new ArrayList<>();
                sections.put(line.substring(3).strip(), current);
                continue;
            }
            Matcher row = ROW.matcher(line);
            if (current != null && row.find()) {
                current.add(new String[] {row.group(1), row.group(2).replace("`", "").strip()});
            }
        }
    }

    @Test
    @DisplayName("Cada code de AccountingErrorCode tiene su fila en el catálogo, con el mismo HTTP")
    void everyCodeHasItsRowWithItsStatus() {
        Map<String, String> enumCodes = Arrays.stream(AccountingErrorCode.values())
                .collect(Collectors.toMap(Enum::name, code -> String.valueOf(code.status().value())));

        assertThat(rows("Códigos (`code`)")).isEqualTo(enumCodes);
    }

    @Test
    @DisplayName("Cada código de campo de FieldErrorCode tiene su fila en el catálogo")
    void everyFieldCodeHasItsRow() {
        Set<String> enumCodes = Arrays.stream(FieldErrorCode.values()).map(Enum::name).collect(Collectors.toSet());

        assertThat(rows("Códigos por campo (`errors[].code`)").keySet()).isEqualTo(enumCodes);
    }

    @Test
    @DisplayName("Cada causa de hoy (error) figura con el code que la acompaña")
    void everyCauseHasItsCode() {
        Map<String, String> enumCauses = Arrays.stream(ApiErrorCode.values())
                .collect(Collectors.toMap(Enum::name, cause -> cause.code().name()));

        assertThat(rows("Equivalencia con `error` (lo que el front lee hoy)")).isEqualTo(enumCauses);
    }

    @Test
    @DisplayName("Ningún code queda sin una causa que lo emita: el contrato no admite códigos que no salen")
    void everyCodeIsEmittedBySomeCause() {
        Set<String> emitted = Arrays.stream(ApiErrorCode.values())
                .map(cause -> cause.code().name()).collect(Collectors.toSet());
        Arrays.stream(ChallengeReservationRejectionCause.values())
                .map(ChallengeReservationRejectionCause::code).forEach(emitted::add);

        assertThat(emitted).containsAll(Arrays.stream(AccountingErrorCode.values()).map(Enum::name).toList());
    }

    @Test
    @DisplayName("Cada reason de challenge-reservations figura con el code que la acompaña")
    void everyReservationReasonHasItsCode() {
        Map<String, String> enumReasons = Arrays.stream(ChallengeReservationRejectionCause.values())
                .collect(Collectors.groupingBy(cause -> cause.reason().name(), LinkedHashMap::new,
                        Collectors.mapping(ChallengeReservationRejectionCause::code, Collectors.joining(" o "))));

        assertThat(rows("Equivalencia con `reason` de `challenge-reservations`")).isEqualTo(enumReasons);
    }

    @Test
    @DisplayName("Un rechazo de challenge-reservations solo usa codes que existen, con el HTTP del code")
    void reservationCodesExistWithTheirStatus() {
        Set<String> resultCodes = Arrays.stream(AccountingResultCode.values()).map(Enum::name)
                .collect(Collectors.toSet());
        for (ChallengeReservationRejectionCause cause : ChallengeReservationRejectionCause.values()) {
            if (resultCodes.contains(cause.code())) {
                continue;
            }
            assertThat(cause.status()).as(cause.name())
                    .isEqualTo(AccountingErrorCode.valueOf(cause.code()).status());
        }
    }

    @Test
    @DisplayName("Cada código de resultado de AccountingResultCode tiene su fila en el catálogo")
    void everyResultCodeHasItsRow() {
        Set<String> enumCodes = Arrays.stream(AccountingResultCode.values()).map(Enum::name)
                .collect(Collectors.toSet());

        assertThat(rows("Códigos de resultado (respuestas exitosas)").keySet()).isEqualTo(enumCodes);
    }

    @Test
    @DisplayName("Cada reason de rejected[] figura con el code que la acompaña")
    void everyRejectionReasonHasItsCode() {
        Map<String, String> enumReasons = Arrays.stream(ItemRejectionReason.values())
                .collect(Collectors.toMap(Enum::name, reason -> reason.code().name()));

        assertThat(rows("Equivalencia con `reason` de `rejected[]` (equipar)")).isEqualTo(enumReasons);
    }

    @Test
    @DisplayName("Un código de resultado nunca repite el nombre de un code de error: el front los busca en la misma tabla")
    void resultCodesNeverRepeatAnErrorCode() {
        Set<String> errorCodes = Arrays.stream(AccountingErrorCode.values()).map(Enum::name)
                .collect(Collectors.toSet());

        assertThat(Arrays.stream(AccountingResultCode.values()).map(Enum::name)).doesNotContainAnyElementsOf(errorCodes);
    }

    private static Map<String, String> rows(String section) {
        List<String[]> rows = sections.get(section);
        assertThat(rows).as("section '%s' of %s", section, CATALOG).isNotNull();
        Map<String, String> byCode = new LinkedHashMap<>();
        for (String[] row : rows) {
            assertThat(byCode.put(row[0], row[1])).as("%s repeated in '%s'", row[0], section).isNull();
        }
        return byCode;
    }
}
