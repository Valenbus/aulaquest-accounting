package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditEntryReader;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Consulta de auditoria de una cuenta para ADMIN, con la identidad y el
 * acceso a cuentas de Persona 1, igual que el historial de vidas. Se acota
 * por studentId + courseId: resuelve la cuenta y lee solo sus lineas, sin
 * mezclar cursos. La pagina y el conteo salen de la misma transaccion de
 * solo lectura. La consulta deja su propia linea AUDIT_TRAIL_QUERY, que se
 * guarda despues del commit y aparece en la consulta siguiente.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.audit.query.enabled", havingValue = "true")
public class AuditTrailServiceImpl implements AuditTrailService {

    /** Identidad verificada armada desde los headers del Gateway (Persona 1). */
    private final AccountIdentityProvider identityProvider;
    /** Acceso a cuentas de Persona 1, solo para resolver el accountId. */
    private final AccountAccessService accountAccessService;
    /** Lecturas de audit_entries. */
    private final AuditEntryReader reader;
    /** Unico que escribe la linea de accounting.audit. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public AuditTrailPage adminTrail(String studentId, String courseCohortId, AuditTrailQuery query) {
        // SEC-03: la ruta ya exige ADMIN (legacyRoles); el servicio lo
        // vuelve a exigir: el audit trail de un alumno lo lee solo un ADMIN.
        AuthenticatedActor actor = identityProvider.currentActor();
        if (!actor.roles().contains(PlatformRoles.ADMIN)) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        String adminId = actor.subjectId();
        UUID accountId = accountAccessService.findOptionalByKey(new AccountKey(studentId, courseCohortId))
                .map(account -> account.getAccountId())
                .orElse(null);
        if (accountId == null) {
            // Un studentId mal escrito no tiene que verse como una cuenta sin lineas, como
            // en los historiales. Se audita ya: la excepcion revierte la transaccion.
            auditLogger.recordNow(trailQuery(adminId, AuditResult.REJECTED, studentId, courseCohortId, query)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw new AccountNotFoundException(studentId, courseCohortId);
        }
        AuditTrailPage page = AuditTrailPage.of(
                reader.findAccountPage(accountId, query.from(), query.to(), query.page(), query.size()),
                query, reader.countAccountEntries(accountId, query.from(), query.to()));
        // Se audita el resultado, con la pagina ya leida.
        auditLogger.record(trailQuery(adminId, AuditResult.SUCCESS, studentId, courseCohortId, query)
                .accountId(accountId)
                .build());
        return page;
    }

    private static AuditEvent.Builder trailQuery(String adminId, AuditResult result, String studentId,
                                                 String courseCohortId, AuditTrailQuery query) {
        return AuditEvent.of("AUDIT_TRAIL_QUERY", AuditActor.admin(adminId), result)
                .detail("studentId", studentId)
                .detail("courseId", courseCohortId)
                .detail("page", query.page())
                .detail("size", query.size())
                .detail("from", query.from())
                .detail("to", query.to());
    }
}
