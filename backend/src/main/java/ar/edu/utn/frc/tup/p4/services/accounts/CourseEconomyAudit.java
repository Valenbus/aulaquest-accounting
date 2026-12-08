package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Linea de auditoria de la consulta de staff a la economia de una cohorte
 * (GET .../courses/{courseId}/economy/...). Un 401 o 403 de capa 1, o un
 * parametro invalido, se resuelve antes del caso de uso y no deja linea.
 */
@Component
@RequiredArgsConstructor
public class CourseEconomyAudit {

    /** Consulta del resumen o de la serie economica de una cohorte. */
    public static final String COURSE_ECONOMY_QUERY = "COURSE_ECONOMY_QUERY";

    /** Consulta del resumen economico de la organizacion (GET .../economy/summary). */
    public static final String PLATFORM_ECONOMY_QUERY = "PLATFORM_ECONOMY_QUERY";

    /** Roles de staff, en el orden en que se informa el primero que tenga el actor. */
    private static final List<String> STAFF_ROLES = List.of(PlatformRoles.ADMIN, PlatformRoles.PROFESSOR,
            PlatformRoles.GESTOR);

    /** Unico escritor de accounting.audit. */
    private final AuditLogger auditLogger;

    /**
     * Consulta resuelta, con los agregados ya leidos.
     * @param actor quien consulto
     * @param courseCohortId la cohorte consultada
     * @param view SUMMARY o TIMELINE
     */
    public void succeeded(AuthenticatedActor actor, String courseCohortId, String view) {
        auditLogger.recordNow(event(actor, courseCohortId, view, AuditResult.SUCCESS, null));
    }

    /**
     * Consulta rechazada en la capa 2 (sin asignacion en la cohorte o Cursos no disponible).
     * @param actor quien consulto
     * @param courseCohortId la cohorte consultada
     * @param view SUMMARY o TIMELINE
     * @param reason codigo del motivo
     */
    public void rejected(AuthenticatedActor actor, String courseCohortId, String view, Object reason) {
        auditLogger.recordNow(event(actor, courseCohortId, view, AuditResult.REJECTED, reason));
    }

    /**
     * Consulta de la organizacion resuelta. Sin cohorte: suma las de su organizacion.
     * @param actor quien consulto
     */
    public void platformSucceeded(AuthenticatedActor actor) {
        auditLogger.recordNow(platformEvent(actor, AuditResult.SUCCESS, null));
    }

    /**
     * Consulta de la organizacion rechazada en la capa 2 (el actor no es ADMIN).
     * @param actor quien consulto
     * @param reason codigo del motivo
     */
    public void platformRejected(AuthenticatedActor actor, Object reason) {
        auditLogger.recordNow(platformEvent(actor, AuditResult.REJECTED, reason));
    }

    private static AuditEvent platformEvent(AuthenticatedActor actor, AuditResult result, Object reason) {
        return AuditEvent.of(PLATFORM_ECONOMY_QUERY, AuditActor.user(actor.subjectId(), staffRole(actor)), result)
                .reason(reason)
                .build();
    }

    private static AuditEvent event(AuthenticatedActor actor, String courseCohortId, String view,
                                    AuditResult result, Object reason) {
        return AuditEvent.of(COURSE_ECONOMY_QUERY, AuditActor.user(actor.subjectId(), staffRole(actor)), result)
                .reason(reason)
                .detail("courseCohortId", courseCohortId)
                .detail("view", view)
                .build();
    }

    private static String staffRole(AuthenticatedActor actor) {
        return STAFF_ROLES.stream().filter(actor.roles()::contains).findFirst().orElse(null);
    }
}
