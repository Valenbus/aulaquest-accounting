package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesHistoryQuery;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.lives.LivesHistoryService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Historial de vidas, con la identidad y el acceso a cuentas de Persona 1. Se
 * carga solo con app.lives.history.enabled y app.accounts.queries-enabled.
 * La pagina y el conteo se leen en la misma transaccion de solo lectura, asi
 * que salen de la misma foto. Cada consulta administrativa deja una linea de
 * auditoria con AuditLogger (quien y con que resultado); la del propio alumno no.
 * En /me, el motivo de un LIFE_REVERSAL sale en null (B9); la ruta ADMIN lo trae.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = {"app.lives.history.enabled", "app.accounts.queries-enabled"}, havingValue = "true",
        matchIfMissing = false)
public class LivesHistoryServiceImpl implements LivesHistoryService {

    /** Rol de plataforma que lee el historial de otro alumno. */
    private static final String ADMIN = PlatformRoles.ADMIN;

    /** Identidad verificada armada desde los headers del Gateway (Persona 1). */
    private final AccountIdentityProvider identityProvider;
    /** Acceso a cuentas de Persona 1, solo para resolver el accountId. */
    private final AccountAccessService accountAccessService;
    /** Lecturas del ledger de vidas. */
    private final LivesLedgerRepository ledgerRepository;
    /** Unico que escribe la linea de accounting.audit. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public LivesHistoryPage currentStudentHistory(String courseCohortId, LivesHistoryQuery query) {
        // Como GET /me: la matricula puede no haber creado la cuenta todavia.
        UUID accountId = accountIdOf(identityProvider.currentActor().subjectId(), courseCohortId)
                .orElseThrow(AccountNotYetProvisionedException::new);
        LivesHistoryPage page = page(accountId, query);
        return new LivesHistoryPage(page.content().stream().map(LivesHistoryServiceImpl::forStudent).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }

    /**
     * El motivo de una reversion es texto libre del profesor o del ADMIN y puede
     * traer datos personales: el alumno ve la fila sin el (B9, igual que monedas).
     * @param entry una fila de la pagina
     * @return la fila, sin la descripcion cuando es una reversion
     */
    private static LivesLedgerEntryView forStudent(LivesLedgerEntryView entry) {
        if (entry.movementType() != LifeMovementType.LIFE_REVERSAL || entry.description() == null) {
            return entry;
        }
        return new LivesLedgerEntryView(entry.id(), entry.quantity(), entry.livesAfter(), entry.movementType(),
                entry.sourceReferenceId(), null, entry.createdDatetime(), entry.reversionOfId(),
                entry.reversedByEntryId());
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public LivesHistoryPage adminHistory(String studentId, String courseCohortId, LivesHistoryQuery query) {
        AuthenticatedActor actor = identityProvider.currentActor();
        // P1 of docs/identity-adoption-plan.md: one permission covers the own and another
        // student's history, so the role still tells them apart until Identity answers.
        if (!actor.roles().contains(ADMIN)) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        String adminId = actor.subjectId();
        UUID accountId = accountIdOf(studentId, courseCohortId).orElse(null);
        if (accountId == null) {
            // Un studentId mal escrito no tiene que verse como un alumno sin movimientos.
            // Se audita ya: la excepcion revierte la transaccion.
            auditLogger.recordNow(historyQuery(adminId, AuditResult.REJECTED, studentId, courseCohortId, query)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw new AccountNotFoundException(studentId, courseCohortId);
        }
        LivesHistoryPage page = page(accountId, query);
        // Se audita el resultado, con la pagina ya leida (despues del commit).
        auditLogger.record(historyQuery(adminId, AuditResult.SUCCESS, studentId, courseCohortId, query)
                .accountId(accountId)
                .build());
        return page;
    }

    private static AuditEvent.Builder historyQuery(String adminId, AuditResult result, String studentId,
                                                   String courseCohortId, LivesHistoryQuery query) {
        return AuditEvent.of("LIVES_HISTORY_QUERY", AuditActor.admin(adminId), result)
                .detail("studentId", studentId)
                .detail("courseId", courseCohortId)
                .detail("page", query.page())
                .detail("size", query.size())
                .detail("from", query.from())
                .detail("to", query.to());
    }

    private Optional<UUID> accountIdOf(String studentId, String courseCohortId) {
        return accountAccessService.findOptionalByKey(new AccountKey(studentId, courseCohortId))
                .map(account -> account.getAccountId());
    }

    private LivesHistoryPage page(UUID accountId, LivesHistoryQuery query) {
        return LivesHistoryPage.of(
                ledgerRepository.findAccountPage(accountId, query.from(), query.to(), query.page(), query.size()),
                query,
                ledgerRepository.countAccountEntries(accountId, query.from(), query.to()));
    }
}
