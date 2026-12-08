package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Linea de auditoria de la consulta de staff a la cuenta de un alumno
 * (GET .../accounts/{studentId}). La consulta del propio alumno (/me) no deja
 * linea. Un 401 o 403 de capa 1 se resuelve antes del caso de uso y tampoco.
 */
@Component
@RequiredArgsConstructor
public class AccountQueryAudit {

    /** Consulta de la cuenta de un alumno por ADMIN, PROFESSOR o GESTOR. */
    public static final String ACCOUNT_QUERY = "ACCOUNT_QUERY";

    /** Motivo de una consulta sobre una cuenta que no existe. */
    public static final String ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";

    /** Roles de staff, en el orden en que se informa el primero que tenga el actor. */
    private static final List<String> STAFF_ROLES = List.of(PlatformRoles.ADMIN, PlatformRoles.PROFESSOR,
            PlatformRoles.GESTOR);

    /** Unico escritor de accounting.audit. */
    private final AuditLogger auditLogger;

    /**
     * Consulta resuelta: sale con el estado ya leido, despues del commit.
     * @param actor quien consulto
     * @param key la cuenta consultada
     */
    public void succeeded(AuthenticatedActor actor, AccountKey key) {
        auditLogger.record(event(actor, key, AuditResult.SUCCESS, null));
    }

    /**
     * Consulta rechazada (sin permiso, Cursos o PAR-12 no disponibles o cuenta
     * inexistente): se escribe en el momento, porque la transaccion se revierte.
     * @param actor quien consulto
     * @param key la cuenta consultada
     * @param reason codigo del motivo
     */
    public void rejected(AuthenticatedActor actor, AccountKey key, Object reason) {
        auditLogger.recordNow(event(actor, key, AuditResult.REJECTED, reason));
    }

    private static AuditEvent event(AuthenticatedActor actor, AccountKey key, AuditResult result, Object reason) {
        return AuditEvent.of(ACCOUNT_QUERY, AuditActor.user(actor.subjectId(), staffRole(actor)), result)
                .reason(reason)
                .detail("studentId", key.studentId())
                .detail("courseCohortId", key.courseCohortId())
                .build();
    }

    private static String staffRole(AuthenticatedActor actor) {
        return STAFF_ROLES.stream().filter(actor.roles()::contains).findFirst().orElse(null);
    }
}
