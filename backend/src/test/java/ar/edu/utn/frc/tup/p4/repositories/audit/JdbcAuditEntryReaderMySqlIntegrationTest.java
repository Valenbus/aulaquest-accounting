package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailEntryView;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lo que la consulta de ADMIN lee de audit_entries, contra MySQL real: solo
 * la cuenta pedida, de la mas nueva a la mas vieja, con la ventana y el
 * paginado, y las lineas con los mismos valores que escribio AuditLogger.
 */
class JdbcAuditEntryReaderMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private final UUID account = UUID.randomUUID();
    private final UUID otherAccount = UUID.randomUUID();

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    private JdbcAuditEntryReader reader;

    @BeforeEach
    void seed() {
        reader = new JdbcAuditEntryReader(jdbc);
        // Sin transaccion, cada linea va en una propia; la fecha se fija despues para que el orden no dependa
        // del reloj.
        line(account, "COINS_REVERSAL", "2026-10-01T10:00:00");
        line(account, "LIFE_CHALLENGE_DEDUCTED", "2026-10-02T10:00:00");
        line(account, "ITEMS_QUERY", "2026-10-03T10:00:00");
        line(otherAccount, "COINS_REVERSAL", "2026-10-02T12:00:00");
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : List.of(account, otherAccount)) {
            jdbc.update("DELETE FROM audit_entries_audit WHERE account_id = ?", id.toString());
            jdbc.update("DELETE FROM audit_entries WHERE account_id = ?", id.toString());
        }
    }

    @Test
    @DisplayName("Solo las lineas de la cuenta, de la mas nueva a la mas vieja, con los valores que escribio AuditLogger")
    void readsOnlyTheAccountNewestFirst() {
        List<AuditTrailEntryView> page = reader.findAccountPage(account, null, null, 0, 20);

        assertThat(page).extracting(AuditTrailEntryView::action)
                .containsExactly("ITEMS_QUERY", "LIFE_CHALLENGE_DEDUCTED", "COINS_REVERSAL");
        assertThat(reader.countAccountEntries(account, null, null)).isEqualTo(3);
        AuditTrailEntryView newest = page.get(0);
        assertThat(newest.actorType()).isEqualTo(AuditActor.Type.USER);
        assertThat(newest.actor()).isEqualTo(ADMIN);
        assertThat(newest.actorRole()).isEqualTo("ADMIN");
        assertThat(newest.result()).isEqualTo(AuditResult.SUCCESS);
        assertThat(newest.reason()).isNull();
        // MySQL guarda el JSON normalizado y no conserva el orden de las claves.
        assertThat(newest.details()).containsOnly(
                org.assertj.core.api.Assertions.entry("courseId", "course-1"),
                org.assertj.core.api.Assertions.entry("note", null));
        assertThat(newest.createdDatetime()).isEqualTo(ZonedDateTime.parse("2026-10-03T10:00:00Z"));
    }

    @Test
    @DisplayName("from es inclusivo, to exclusivo, y el conteo usa la misma ventana")
    void appliesTheWindow() {
        ZonedDateTime from = ZonedDateTime.parse("2026-10-02T07:00:00-03:00");
        ZonedDateTime to = ZonedDateTime.parse("2026-10-03T10:00:00Z");

        assertThat(reader.findAccountPage(account, from, to, 0, 20)).extracting(AuditTrailEntryView::action)
                .containsExactly("LIFE_CHALLENGE_DEDUCTED");
        assertThat(reader.countAccountEntries(account, from, to)).isEqualTo(1);
    }

    @Test
    @DisplayName("El paginado corta por tamano y desplaza por pagina")
    void pagesThroughTheLines() {
        assertThat(reader.findAccountPage(account, null, null, 1, 2)).extracting(AuditTrailEntryView::action)
                .containsExactly("COINS_REVERSAL");
    }

    private void line(UUID accountId, String action, String createdUtc) {
        String reference = "reader-it-" + UUID.randomUUID();
        auditLogger.record(AuditEvent.of(action, AuditActor.admin(ADMIN), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(reference)
                .detail("courseId", "course-1")
                .detail("note", null)
                .build());
        jdbc.update("UPDATE audit_entries SET created_datetime = ? WHERE reference = ?",
                LocalDateTime.parse(createdUtc), reference);
    }
}
