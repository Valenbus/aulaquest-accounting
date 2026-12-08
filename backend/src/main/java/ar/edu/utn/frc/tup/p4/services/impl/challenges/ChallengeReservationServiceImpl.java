package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

/**
 * Orquesta la reserva de vida + ítems antes de un intento. Abre la transacción
 * que {@link LifeHoldTransactionService#createLifeHold} exige (esa
 * implementación se declara {@code Propagation.MANDATORY}).
 * <p>Lo primero es el lock pesimista de la cuenta, y la transacción corre en
 * READ COMMITTED: así cada lectura posterior al lock ve lo que otro pedido de
 * la misma cuenta acaba de confirmar. En REPEATABLE READ no alcanzaría con
 * bloquear primero, porque {@code lockByKey} hace una lectura común antes del
 * {@code FOR UPDATE} y esa lectura ya fija la foto de la transacción. Con los
 * dos, un pedido simultáneo para el mismo {@code challengeId} ve el hold del
 * otro y recibe la misma respuesta, y uno para otro desafío ya no ve como
 * {@code EQUIPPED} un ítem que el otro reservó (revisión de Bruno, PR #55).
 * <p>Apenas bloqueada, se exige la cuenta activa: una inactiva se rechaza con
 * o sin vida en juego y también en un reintento.
 * <p>Con la cuenta bloqueada y antes de mirar el hold se consulta el registro
 * de cierres ({@code challenge_settlements}): un intento que ya tiene un
 * cierre, de liquidación o de anulación, se rechaza con o sin hold y no se
 * reserva nada. Solo lo lee, nunca lo escribe. Límite conocido: los intentos
 * cerrados antes de que existiera la tabla no tienen fila (sin backfill); con
 * hold los rechaza igual el estado del hold, sin hold se vuelven a aceptar.
 * <p>Un solo lock de cuenta por transacción: el hold se crea con la variante
 * de {@code createLifeHold} que recibe la cuenta ya bloqueada.
 * <p>Lo registra {@code ChallengeReservationsConfiguration} solo con
 * {@code app.challenges.reservations.enabled=true}.
 */
@RequiredArgsConstructor
@SuppressWarnings("PMD.CommentSize")
public class ChallengeReservationServiceImpl implements ChallengeReservationService {

    /** Cuenta del alumno; se bloquea antes de cualquier lectura de holds o ítems. */
    private final AccountAccessService accountAccessService;

    /** Registro de cierres; se lee con la cuenta bloqueada, antes de mirar el hold. */
    private final ChallengeSettlementService settlementService;

    /** Lee el hold existente (sin lock, para no disparar la excepción de duplicado) y lo crea si no hay. */
    private final LifeHoldTransactionService lifeHoldTransactionService;

    /** Reserva los ítems equipados que aplican al desafío y lee los ya reservados en un reintento. */
    private final InventoryItemService inventoryItemService;

    /** Cuenta cada reserva creada o reintentada, despues del commit. */
    private final ChallengeReservationMetrics metrics;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ChallengeReservationResponse createChallengeReservation(String studentId, String courseId,
            String challengeId, String contentType, boolean lifeAtStake, ItemSelectionFilter itemFilter,
            boolean isExam) {
        StudentAccount account = accountAccessService.lockByKey(new AccountKey(studentId, courseId));
        // The lookup ran in the caller's organization (a service must send it,
        // OrganizationContextInterceptor); the reservation runs in the account's.
        try (OrganizationContext.Scope ignored = OrganizationContext.open(account.getOrganizationId())) {
            account.requireActive();
            settlementService.requireNotClosed(account.getAccountId(), challengeId);
            Optional<LifeHoldEntity> existing = lifeHoldTransactionService.findLifeHold(account.getAccountId(),
                    challengeId);
            if (existing.isPresent()) {
                ChallengeReservationResponse retry = retryResponse(existing.get());
                metrics.retried();
                return retry;
            }
            Optional<LifeHoldEntity> hold = createHoldIfLifeAtStake(account, challengeId, lifeAtStake);
            // Sin hold, solo los ítems ya reservados distinguen un reintento.
            boolean retry = !lifeAtStake && !inventoryItemService.findReservedItemsForChallenge(
                    account.getAccountId(), challengeId).isEmpty();
            List<ReservedItem> reservedItems = inventoryItemService.reserveApplicableItemsForChallenge(
                    account.getAccountId(), challengeId, contentType, itemFilter, isExam);
            // Un intento ya cerrado se rechazó arriba.
            if (retry) {
                metrics.retried();
            } else {
                metrics.created();
            }
            return toResponse(studentId, courseId, challengeId, hold.map(h -> h.getId().toString()).orElse(null),
                    reservedItems);
        }
    }

    /**
     * Crea el hold de vida solo cuando el intento pone una vida en juego. Sin
     * vida en juego no hay hold: el desafío igual reserva sus ítems.
     * @param account cuenta ya bloqueada
     * @param challengeId desafío para el que se reserva
     * @param lifeAtStake si el intento arriesga una vida
     * @return el hold creado, o vacío si no hay vida en juego
     */
    private Optional<LifeHoldEntity> createHoldIfLifeAtStake(StudentAccount account, String challengeId,
            boolean lifeAtStake) {
        if (!lifeAtStake) {
            return Optional.empty();
        }
        return Optional.of(lifeHoldTransactionService.createLifeHold(account, challengeId));
    }

    /**
     * Reconstruye la respuesta de un reintento sobre un hold ya existente. Solo
     * es válido si sigue {@code PENDING}: un hold ya resuelto significa que ese
     * {@code challengeId} está muerto (decisión de equipo 2026-09-22), no algo
     * para reintentar. El hold no vence por tiempo: solo lo cierra un evento de
     * Motor.
     * @param hold hold ya existente para esa cuenta y challenge
     * @return la misma respuesta que hubiera dado la creación original
     * @throws LifeHoldInvalidStateException si el hold ya no está PENDING
     */
    private ChallengeReservationResponse retryResponse(LifeHoldEntity hold) {
        if (!hold.isPending()) {
            throw new LifeHoldInvalidStateException(hold.getId(), hold.getStatus());
        }
        List<ReservedItem> reservedItems = inventoryItemService.findReservedItemsForChallenge(hold.getAccountId(),
                hold.getChallengeId());
        return toResponse(hold.getStudentId(), hold.getCourseId(), hold.getChallengeId(), hold.getId().toString(),
                reservedItems);
    }

    private static ChallengeReservationResponse toResponse(String studentId, String courseId, String challengeId,
            String lifeHoldId, List<ReservedItem> reservedItems) {
        return new ChallengeReservationResponse(lifeHoldId, studentId, courseId, challengeId, reservedItems);
    }
}
