package ar.edu.utn.frc.tup.p4.support.schema;

import java.util.Map;

/**
 * Excepciones conocidas a las reglas de {@link SchemaConformanceTest}, relevadas sobre
 * el estado de {@code develop} al 2026-09-26 (ver
 * {@code docs/handoffs/2026-09-26-migration-harness.md}, sección 6). Cada clave sigue
 * el formato {@code R<nn>:<tabla>[.<columna u objeto>]} tal como la reporta el test.
 *
 * <p>No se agrega ninguna clave nueva sin justificarla en el PR que la suma, y una
 * clave que deja de aparecer como violación se saca de este mapa (lo hace cumplir
 * {@code SchemaConformanceTest#exceptionsAreStillNeeded}).</p>
 */
public final class SchemaExceptions {

    /** Clave de regla a motivo documentado de la excepción. */
    public static final Map<String, String> EXCEPTIONS = Map.ofEntries(
            Map.entry("R03:outbox_events",
                    "PK BIGINT AUTO_INCREMENT por orden estricto de publicación (CLAUDE.md)"),
            Map.entry("R03:processed_events",
                    "Tabla técnica de idempotencia: PK BIGINT AUTO_INCREMENT; la clave natural es "
                            + "(organization_id, event_id), con organization_id NULL-able (V20261024030100)"),
            Map.entry("R06:coin_holds.expires_at",
                    "Sufijo _at en lugar de _datetime (follow-up)"),
            Map.entry("R06:outbox_events.published_at",
                    "Ídem"),
            Map.entry("R06:processed_events.processed_at",
                    "Ídem"),
            Map.entry("R10:cohort_archive_jobs.ck_cohort_archive_fields",
                    "Prefijo ck_ en lugar de chk_cohort_archive_jobs_ (follow-up)")
    );

    private SchemaExceptions() {
    }
}
