package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinGrantVoid;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveLookup;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinGrantEntriesRepository;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * Voids one manual grant entry in one transaction: a compensating COINS_REVERSAL that points at
 * it, written by {@link LedgerReversalService} (which locks the account, writes the outbox and
 * refuses a second reversal). The grant itself never changes. On top of the reversal rules, a
 * void never takes coins the student already spent or reserved, and never passes the maximum.
 * A rejection rolls everything back, also the idempotency row, so the void id stays free.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
public class CoinGrantVoider {

    /** Text of the reversal when the admin wrote none: the ledger requires one. */
    static final String DEFAULT_REASON = "Anulación de un ajuste manual";
    /** Kind of row of a void in processed_events, which has no Kafka envelope. */
    private static final String IDEMPOTENCY_TYPE = "COIN_GRANT_VOID";
    /** Origin of that row. */
    private static final String IDEMPOTENCY_SOURCE = "accounting-coin-grant-http";

    /** Reads the grant with its void state. */
    private final CoinGrantEntriesRepository entries;
    /** Reads the grant entity to find its account. */
    private final CoinsLedgerRepository ledger;
    /** Account locking. */
    private final CoinsAccountPort accountPort;
    /** Writes the compensating entry. */
    private final LedgerReversalService reversals;
    /** Registers the void and keeps its answer. */
    private final ProcessedEventRepository idempotency;
    /** Tells whether Courses archived the cohort. */
    private final CohortArchiveLookup archives;
    /** Serializes the stored answer. */
    private final ObjectMapper objectMapper;

    /**
     * Voids the grant, or answers the first run when the void id was already used.
     * @param voidId identifier of the void
     * @param courseId cohort of the grant
     * @param ledgerEntryId the grant entry
     * @param reason text of the admin, null for the default one
     * @param actorId the person voiding it
     * @param actorRole ADMIN, who voids any grant of the cohort, or PROFESSOR, only their own
     * @return the grant marked as voided and whether it comes from an earlier request
     * @throws CoinGrantRejectedException if refused; everything rolls back
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CoinGrantVoidOutcome apply(UUID voidId, String courseId, UUID ledgerEntryId, String reason,
                                      UUID actorId, ActorRole actorRole) {
        String text = reason == null || reason.isBlank() ? DEFAULT_REASON : reason.trim();
        String fingerprint = courseId + '|' + ledgerEntryId + '|' + text;
        if (idempotency.registerIfAbsent(voidId.toString(), IDEMPOTENCY_TYPE, IDEMPOTENCY_SOURCE) == 0) {
            return replay(voidId, fingerprint);
        }
        if (archives.isArchived(courseId)) {
            throw new CoinGrantRejectedException(CoinGrantRejection.COHORT_ARCHIVED);
        }
        String organization = OrganizationContext.require();
        CoinGrantEntryResponse grant = entries.findInCohort(organization, courseId, ledgerEntryId)
                .orElseThrow(() -> new CoinGrantRejectedException(CoinGrantRejection.ENTRY_NOT_FOUND));
        if (grant.voided()) {
            throw new CoinGrantRejectedException(CoinGrantRejection.ALREADY_VOIDED);
        }
        // Decision of 2026-11-07: an admin voids any grant, a professor only the ones they made.
        if (actorRole != ActorRole.ADMIN && !actorId.equals(grant.requestedBy())) {
            throw new CoinGrantRejectedException(CoinGrantRejection.VOID_NOT_AUTHOR);
        }
        CoinsLedgerEntryEntity original = ledger.findById(ledgerEntryId)
                .orElseThrow(() -> new CoinGrantRejectedException(CoinGrantRejection.ENTRY_NOT_FOUND));
        // The same lock the reversal takes next: checked and written under it.
        requireCovered(accountPort.lockById(original.getAccountId()), original.getAmount());
        CoinsLedgerEntryEntity reversal = reverse(ledgerEntryId, actorId, actorRole, text);
        CoinGrantEntryResponse voided = new CoinGrantEntryResponse(grant.ledgerEntryId(), grant.grantId(),
                grant.courseId(), grant.studentId(), grant.operation(), grant.amount(), grant.concept(),
                grant.conceptLabel(), grant.reason(), grant.requestedBy(), grant.requestedByRole(),
                grant.createdDatetime(), true, reversal.getCreatedDatetime(), actorId, reversal.getId());
        idempotency.saveResultPayload(voidId.toString(), serialize(new StoredCoinGrantVoid(fingerprint, voided)));
        return new CoinGrantVoidOutcome(voided, false);
    }

    // Voiding a credit takes the coins back: only from what is available, never from what a
    // hold keeps or what was spent. Voiding a debit gives them back, up to the maximum.
    private static void requireCovered(CoinsAccountHandle account, BigDecimal amount) {
        BigDecimal available = account.getTotalBalance().subtract(account.getReservedBalance());
        if (amount.signum() > 0 && available.compareTo(amount) < 0) {
            throw new CoinGrantRejectedException(CoinGrantRejection.VOID_INSUFFICIENT_BALANCE);
        }
        if (amount.signum() < 0 && account.getTotalBalance().subtract(amount).compareTo(CoinBalances.MAX) > 0) {
            throw new CoinGrantRejectedException(CoinGrantRejection.VOID_BALANCE_OVERFLOW);
        }
    }

    private CoinsLedgerEntryEntity reverse(UUID ledgerEntryId, UUID actorId, ActorRole actorRole, String text) {
        try {
            return reversals.reverseManualGrant(ledgerEntryId, actorId, actorRole, text);
        } catch (DuplicateReversalException alreadyReversed) {
            // Another request reversed it between the read and the lock.
            CoinGrantRejectedException voided = new CoinGrantRejectedException(CoinGrantRejection.ALREADY_VOIDED);
            voided.initCause(alreadyReversed);
            throw voided;
        }
    }

    // processed_events also holds Kafka messages and grants: an id of one of those has no stored
    // void, and that is a reused id like any other.
    private CoinGrantVoidOutcome replay(UUID voidId, String fingerprint) {
        return idempotency.findResultPayload(voidId.toString())
                .flatMap(this::deserialize)
                .filter(stored -> fingerprint.equals(stored.fingerprint()))
                .map(stored -> new CoinGrantVoidOutcome(stored.entry(), true))
                .orElseThrow(() -> new CoinGrantRejectedException(CoinGrantRejection.VOID_ID_CONFLICT));
    }

    private String serialize(StoredCoinGrantVoid stored) {
        try {
            return objectMapper.writeValueAsString(stored);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize a coin grant void", exception);
        }
    }

    private Optional<StoredCoinGrantVoid> deserialize(String stored) {
        try {
            return Optional.ofNullable(objectMapper.readValue(stored, StoredCoinGrantVoid.class));
        } catch (JsonProcessingException exception) {
            return Optional.empty();
        }
    }
}
