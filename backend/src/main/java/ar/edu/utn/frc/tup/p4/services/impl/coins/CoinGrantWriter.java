package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantAppliedEntry;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkipReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkippedEntry;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinGrant;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveLookup;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerPosting;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Writes one operation in one transaction: every student who receives it or nobody. Runs in READ
 * COMMITTED because it locks accounts and reads after the lock. The accounts are locked in the
 * order of their id, so two operations over the same cohort cannot deadlock each other. A
 * rejection rolls everything back, also the idempotency row, so the grant id stays free.
 */
// Every step of one transaction is its purpose; the rules are explained where they apply.
@SuppressWarnings({"PMD.CommentSize", "PMD.GodClass"})
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
public class CoinGrantWriter {

    /** Action of the audit lines of an operation. */
    static final String AUDIT_ACTION = "COINS_GRANTED";

    /** Kind of row of an operation in processed_events, which has no Kafka envelope. */
    private static final String IDEMPOTENCY_TYPE = "COIN_GRANT";
    /** Origin of that row. */
    private static final String IDEMPOTENCY_SOURCE = "accounting-coin-grant-http";
    /** Accounts read per page of a cohort. */
    private static final int COHORT_BATCH = 500;

    /** Account locking and balance update. */
    private final CoinsAccountPort accountPort;
    /** Ledger writer that records each entry and its event. */
    private final LedgerWriteService ledgerWriteService;
    /** Registers the operation and keeps its answer. */
    private final ProcessedEventRepository idempotency;
    /** Tells whether Courses archived the cohort. */
    private final CohortArchiveLookup archives;
    /** What is enabled and the limits in force. */
    private final CoinGrantProperties properties;
    /** Limit of the amount in force. */
    private final CoinGrantLimits limits;
    /** Writes the line of the operation. */
    private final AuditLogger auditLogger;
    /** Serializes the stored answer. */
    private final ObjectMapper objectMapper;

    /**
     * Runs the operation, or answers the first run when the grant id was already used.
     * @param command what to write
     * @return the answer and whether it comes from an earlier request
     * @throws CoinGrantRejectedException if refused; everything rolls back
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CoinGrantOutcome apply(CoinGrantCommand command) {
        String grantId = command.grantId().toString();
        if (idempotency.registerIfAbsent(grantId, IDEMPOTENCY_TYPE, IDEMPOTENCY_SOURCE) == 0) {
            return replay(command);
        }
        requireEnabled(command);
        if (archives.isArchived(command.courseId())) {
            throw new CoinGrantRejectedException(CoinGrantRejection.COHORT_ARCHIVED);
        }
        Selection selection = lockRecipients(command);
        if (selection.eligible().isEmpty()) {
            throw new CoinGrantRejectedException(CoinGrantRejection.NO_ELIGIBLE_STUDENTS);
        }
        requireNoOverflow(command, selection.eligible());
        // postAll saves every balance with one flush (#520, COIN-02) instead of one per
        // account. Each ledger entry still flushes on its own, so the locked time keeps
        // growing faster than the batch: the default max-students (200, #543) is what bounds it.
        List<LedgerPosting> postings = selection.eligible().stream()
                .map(account -> posting(command, account)).toList();
        List<CoinsLedgerEntryEntity> entries = ledgerWriteService.postAll(postings);
        List<CoinGrantAppliedEntry> applied = new ArrayList<>(postings.size());
        for (int i = 0; i < postings.size(); i++) {
            LedgerPosting posting = postings.get(i);
            applied.add(new CoinGrantAppliedEntry(posting.account().getStudentId(), entries.get(i).getId(),
                    posting.draft().balanceAfter()));
        }
        CoinGrantResponse response = response(command, applied, selection.skipped());
        idempotency.saveResultPayload(grantId, serialize(new StoredCoinGrant(command.fingerprint(), response)));
        // Counts and never the list of students: who received it is in the ledger.
        auditLogger.record(AuditEvent.of(AUDIT_ACTION,
                        AuditActor.user(command.actorId().toString(), command.actorRole().name()), AuditResult.SUCCESS)
                .reference(grantId).detail("courseId", command.courseId()).detail("operation", command.operation())
                .detail("target", command.target()).detail("appliedCount", response.appliedCount())
                .detail("skippedCount", response.skippedCount()).detail("totalAmount", response.totalAmount())
                .build());
        return new CoinGrantOutcome(response, false);
    }

    // processed_events also holds Kafka messages: an id of one of those has no stored grant, and
    // that is a reused id like any other. Nothing here reads the configuration: a retry answers
    // the first result even if the limits changed since.
    private CoinGrantOutcome replay(CoinGrantCommand command) {
        return idempotency.findResultPayload(command.grantId().toString())
                .flatMap(this::deserialize)
                .filter(grant -> command.fingerprint().equals(grant.fingerprint()))
                .map(grant -> new CoinGrantOutcome(grant.response(), true))
                .orElseThrow(() -> new CoinGrantRejectedException(CoinGrantRejection.ID_CONFLICT));
    }

    private void requireEnabled(CoinGrantCommand command) {
        if (command.operation() == CoinGrantOperation.DEBIT && !properties.debitEnabled()) {
            throw new CoinGrantRejectedException(CoinGrantRejection.DEBIT_DISABLED);
        }
        if (!properties.allowedTargets().contains(command.target())) {
            throw new CoinGrantRejectedException(CoinGrantRejection.TARGET_NOT_ALLOWED);
        }
        if (command.amount().compareTo(limits.maxAmount()) > 0) {
            throw new CoinGrantRejectedException(CoinGrantRejection.AMOUNT_LIMIT_EXCEEDED);
        }
        Integer maxStudents = properties.maxStudents();
        if (maxStudents != null && command.studentIds().size() > maxStudents) {
            throw new CoinGrantRejectedException(CoinGrantRejection.TOO_MANY_STUDENTS);
        }
    }

    // Activity and balance are read after the lock: an account may have left while this waited.
    private Selection lockRecipients(CoinGrantCommand command) {
        boolean wholeCohort = command.target() == CoinGrantTarget.ALL_ACTIVE;
        List<CoinGrantSkippedEntry> skipped = new ArrayList<>();
        List<CoinsAccountHandle> eligible = new ArrayList<>();
        for (UUID accountId : recipients(command, skipped)) {
            CoinsAccountHandle account = accountPort.lockById(accountId);
            // An inactive account is not a recipient of ALL_ACTIVE, so it is left out unreported.
            if (wholeCohort && !account.isActive()) {
                continue;
            }
            // Whoever makes the operation never receives it, credit or debit, whatever the target:
            // a professor who is also enrolled in the cohort has an account (#524).
            if (isActor(command, account)) {
                skipped.add(new CoinGrantSkippedEntry(account.getStudentId(), CoinGrantSkipReason.SELF_GRANT));
                continue;
            }
            if (!account.isActive()) {
                skipped.add(new CoinGrantSkippedEntry(account.getStudentId(), CoinGrantSkipReason.ACCOUNT_INACTIVE));
                continue;
            }
            if (hasEnough(command, account)) {
                eligible.add(account);
            } else {
                skipped.add(new CoinGrantSkippedEntry(account.getStudentId(),
                        CoinGrantSkipReason.INSUFFICIENT_AVAILABLE_BALANCE));
            }
        }
        return new Selection(eligible, skipped);
    }

    // The student id of an account is the UUID of the person, the same identity as the actor.
    private static boolean isActor(CoinGrantCommand command, CoinsAccountHandle account) {
        return command.actorId().toString().equalsIgnoreCase(account.getStudentId());
    }

    private List<UUID> recipients(CoinGrantCommand command, List<CoinGrantSkippedEntry> skipped) {
        List<UUID> ids = command.target() == CoinGrantTarget.ALL_ACTIVE
                ? wholeCohort(command.courseId()) : listed(command, skipped);
        // The order of the CHAR(36) column, not UUID.compareTo, which compares signed numbers.
        return ids.stream().sorted(Comparator.comparing(UUID::toString)).toList();
    }

    private List<UUID> listed(CoinGrantCommand command, List<CoinGrantSkippedEntry> skipped) {
        Map<String, UUID> ids = new TreeMap<>();
        for (String student : command.studentIds()) {
            Optional<UUID> account = accountPort.findAccountIdByKey(student, command.courseId());
            if (account.isPresent()) {
                ids.put(student, account.get());
            } else {
                skipped.add(new CoinGrantSkippedEntry(student, CoinGrantSkipReason.ACCOUNT_NOT_FOUND));
            }
        }
        return List.copyOf(ids.values());
    }

    private List<UUID> wholeCohort(String courseId) {
        List<UUID> ids = new ArrayList<>();
        UUID cursor = null;
        List<UUID> batch;
        do {
            batch = accountPort.findAccountIdsByCohort(courseId, cursor, COHORT_BATCH);
            ids.addAll(batch);
            cursor = batch.isEmpty() ? cursor : batch.get(batch.size() - 1);
        } while (batch.size() == COHORT_BATCH);
        requireActiveWithinLimit(ids);
        return ids;
    }

    // Before the first lock, so a refused operation never makes a whole cohort wait. These reads
    // take no lock: lockById reloads each account, and the state that counts is the locked one.
    private void requireActiveWithinLimit(List<UUID> cohort) {
        Integer maxStudents = properties.maxStudents();
        if (maxStudents != null && cohort.size() > maxStudents && cohort.stream()
                .filter(accountId -> accountPort.findById(accountId).isActive())
                .limit(maxStudents + 1L).count() > maxStudents) {
            throw new CoinGrantRejectedException(CoinGrantRejection.TOO_MANY_STUDENTS);
        }
    }

    // A debit never touches what a hold reserved and never leaves a negative balance.
    private static boolean hasEnough(CoinGrantCommand command, CoinsAccountHandle account) {
        if (command.operation() == CoinGrantOperation.CREDIT) {
            return true;
        }
        BigDecimal available = account.getTotalBalance().subtract(account.getReservedBalance());
        return available.compareTo(command.amount()) >= 0;
    }

    // Before the first entry, with every account locked: the amount is never adjusted.
    private static void requireNoOverflow(CoinGrantCommand command, List<CoinsAccountHandle> accounts) {
        if (command.operation() == CoinGrantOperation.CREDIT && accounts.stream().anyMatch(
                account -> account.getTotalBalance().add(command.amount()).compareTo(CoinBalances.MAX) > 0)) {
            throw new CoinGrantRejectedException(CoinGrantRejection.BALANCE_OVERFLOW);
        }
    }

    private static LedgerPosting posting(CoinGrantCommand command, CoinsAccountHandle account) {
        BigDecimal signedAmount = command.operation() == CoinGrantOperation.CREDIT
                ? command.amount() : command.amount().negate();
        BigDecimal resultingBalance = account.getTotalBalance().add(signedAmount);
        return new LedgerPosting(account, new LedgerEntryDraft(UUID.randomUUID(),
                account.getAccountId(), signedAmount, resultingBalance, command.operation().toMovementType(),
                command.grantId().toString(), null, command.actorId(), command.actorRole(), command.reason(),
                command.actorId().toString(), null));
    }

    private static CoinGrantResponse response(CoinGrantCommand command, List<CoinGrantAppliedEntry> applied,
                                              List<CoinGrantSkippedEntry> skipped) {
        return new CoinGrantResponse(command.grantId(), command.courseId(), command.operation(), command.amount(),
                command.target(), applied.size(), command.amount().multiply(BigDecimal.valueOf(applied.size())),
                List.copyOf(applied), skipped.size(), List.copyOf(skipped), Instant.now());
    }

    private String serialize(StoredCoinGrant stored) {
        try {
            return objectMapper.writeValueAsString(stored);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Failed to serialize a coin grant", exception);
        }
    }

    private Optional<StoredCoinGrant> deserialize(String stored) {
        try {
            return Optional.ofNullable(objectMapper.readValue(stored, StoredCoinGrant.class));
        } catch (JsonProcessingException exception) {
            return Optional.empty();
        }
    }

    /**
     * Who receives the operation.
     * @param eligible locked accounts that receive it
     * @param skipped students who stay out
     */
    private record Selection(List<CoinsAccountHandle> eligible, List<CoinGrantSkippedEntry> skipped) {
    }
}
