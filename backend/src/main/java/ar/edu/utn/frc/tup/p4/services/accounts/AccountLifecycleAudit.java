package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Lineas de auditoria del ciclo de vida de las cuentas. Solo se audita lo que
 * cambio una cuenta: un evento repetido o que no cambia nada no deja linea.
 * Las de una cuenta salen con record, despues del commit de su transaccion.
 * Un evento de Cursos invalido o en conflicto lanza y termina en el DLT, que
 * ya deja su propia linea (EVENT_SENT_TO_DLT).
 */
@Component
@RequiredArgsConstructor
public class AccountLifecycleAudit {

    /** Alta de una cuenta nueva por STUDENT_ENROLLED. */
    public static final String ACCOUNT_CREATED = "ACCOUNT_CREATED";

    /** Reactivacion de una cuenta dada de baja por desmatriculacion. */
    public static final String ACCOUNT_REACTIVATED = "ACCOUNT_REACTIVATED";

    /** Baja de una cuenta por STUDENT_UNENROLLED. */
    public static final String ACCOUNT_DEACTIVATED = "ACCOUNT_DEACTIVATED";

    /** Baja definitiva de una cuenta por el archivado de su cohorte. */
    public static final String ACCOUNT_ARCHIVED = "ACCOUNT_ARCHIVED";

    /** Archivado de una cohorte completa. */
    public static final String COHORT_ARCHIVED = "COHORT_ARCHIVED";

    /** Motivo de un archivado de cohorte que quedo con cuentas sin archivar. */
    public static final String ARCHIVE_INCOMPLETE = "ARCHIVE_INCOMPLETE";

    /** Unico escritor de accounting.audit. */
    private final AuditLogger auditLogger;

    /**
     * Una cuenta nueva.
     * @param account la cuenta creada
     * @param eventId el eventId del STUDENT_ENROLLED
     * @param producer el producer del evento (Cursos)
     * @param initialLives las vidas iniciales con las que nacio
     */
    public void created(StudentAccount account, String eventId, String producer, int initialLives) {
        auditLogger.record(AuditEvent.of(ACCOUNT_CREATED, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(eventId)
                .detail("enrollmentId", account.getEnrollmentId())
                .detail("initialLives", initialLives)
                .build());
    }

    /**
     * Una cuenta reactivada por una rematriculacion.
     * @param account la cuenta reactivada
     * @param eventId el eventId del STUDENT_ENROLLED
     * @param producer el producer del evento (Cursos)
     */
    public void reactivated(StudentAccount account, String eventId, String producer) {
        auditLogger.record(AuditEvent.of(ACCOUNT_REACTIVATED, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(eventId)
                .detail("enrollmentId", account.getEnrollmentId())
                .build());
    }

    /**
     * Una cuenta dada de baja por desmatriculacion.
     * @param account la cuenta desactivada
     * @param eventId el eventId del STUDENT_UNENROLLED
     * @param producer el producer del evento (Cursos)
     */
    public void deactivated(StudentAccount account, String eventId, String producer) {
        auditLogger.record(AuditEvent.of(ACCOUNT_DEACTIVATED, AuditActor.service(producer), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(eventId)
                .detail("deletionReason", AccountDeletionReason.STUDENT_UNENROLLED)
                .build());
    }

    /**
     * Una cuenta archivada con su cohorte. Lo hace un job, que no conserva el
     * producer del evento: el actor es el sistema.
     * @param account la cuenta archivada
     * @param wasActive si la cuenta estaba activa (si no, ya estaba dada de baja por desmatriculacion)
     */
    public void archived(StudentAccount account, boolean wasActive) {
        auditLogger.record(AuditEvent.of(ACCOUNT_ARCHIVED, AuditActor.system(), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(account.getKey().courseCohortId())
                .detail("deletionReason", AccountDeletionReason.COURSE_ARCHIVED)
                .detail("wasActive", wasActive)
                .build());
    }

    /**
     * Una cohorte con todas sus cuentas archivadas.
     * @param courseCohortId la cohorte
     */
    public void cohortArchived(String courseCohortId) {
        auditLogger.record(AuditEvent.of(COHORT_ARCHIVED, AuditActor.system(), AuditResult.SUCCESS)
                .reference(courseCohortId)
                .build());
    }

    /**
     * Una corrida de archivado que termino con cuentas sin archivar; se
     * reintenta despues.
     * @param courseCohortId la cohorte
     * @param failedAccountCount cantidad de cuentas que fallaron en esta corrida
     */
    public void cohortArchiveIncomplete(String courseCohortId, int failedAccountCount) {
        auditLogger.recordNow(AuditEvent.of(COHORT_ARCHIVED, AuditActor.system(), AuditResult.REJECTED)
                .reference(courseCohortId)
                .reason(ARCHIVE_INCOMPLETE)
                .detail("failedAccountCount", failedAccountCount)
                .build());
    }
}
