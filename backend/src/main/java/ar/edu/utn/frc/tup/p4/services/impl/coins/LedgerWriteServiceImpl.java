package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerPosting;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Append-only coins writer. All writes happen inside the caller transaction:
 * the repository and the outbox are written together and both are rolled back
 * when the caller transaction rolls back. Joins never open an independent commit.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
public class LedgerWriteServiceImpl implements LedgerWriteService {

    /** Routing key checked by AggregateTopicResolver; goes to accounting.events. */
    private static final String AGGREGATE_TYPE = "COINS_LEDGER";
    /** Partition key separator shaped studentId:courseCohortId. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Append-only ledger repository; enforces the writable transaction boundary. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Account identity and locking mirror of person 1. */
    private final CoinsAccountPort accountPort;
    /** Outbox mirror of person 8; written in the same transaction. */
    private final OutboxEventPort outboxPort;
    /** JSON serializer for the accounting event payload. */
    private final ObjectMapper objectMapper;
    /** Counts the purchase debits; never changes their outcome. */
    private final CoinsDebitMetrics debitMetrics;

    /**
     * Validates the draft, inserts the entry and emits its accounting event in
     * the same caller transaction. The only persistence path of the module.
     * @param draft fully specified entry to validate and persist
     * @return the persisted entry
     */
    @Override
    public CoinsLedgerEntryEntity recordEntry(LedgerEntryDraft draft) {
        requireRevisionOnAdjustment(draft);
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(draft.ledgerEntryId(), draft.accountId(),
                draft.amount(), draft.balanceAfter(), draft.movementType(), draft.sourceReferenceId(),
                draft.reversionOfId(), draft.performedByActorId(), draft.performedByActorRole(),
                draft.description(), draft.createdUser(), draft.resultRevision());
        ledgerRepository.insert(entry);
        publishEntryEvent(entry);
        return entry;
    }

    // A new adjustment always names its rectification (#456). The database
    // cannot ask for it: the adjustments older than the column have none.
    private static void requireRevisionOnAdjustment(LedgerEntryDraft draft) {
        boolean adjustment = draft.movementType() != null
                && draft.movementType().transactionPhase() == TransactionPhase.FIX;
        if (adjustment && draft.resultRevision() == null) {
            throw new IllegalArgumentException("An adjustment requires the revision of its rectification");
        }
    }

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity post(CoinsAccountHandle account, LedgerEntryDraft draft) {
        requireMatchingBalance(account, draft);
        CoinsLedgerEntryEntity entry = recordEntry(draft);
        account.moveBalance(draft.amount());
        accountPort.saveLocked(account);
        return entry;
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> postAll(List<LedgerPosting> postings) {
        Objects.requireNonNull(postings, "postings");
        // Each draft is checked against the balance as it is now, so a second
        // movement of the same account would pass with a stale balance.
        long accounts = postings.stream().map(posting -> posting.account().getAccountId()).distinct().count();
        if (accounts != postings.size()) {
            throw new IllegalArgumentException("A batch posts each account once");
        }
        postings.forEach(posting -> requireMatchingBalance(posting.account(), posting.draft()));
        List<CoinsLedgerEntryEntity> entries = new ArrayList<>(postings.size());
        for (LedgerPosting posting : postings) {
            entries.add(recordEntry(posting.draft()));
            posting.account().moveBalance(posting.draft().amount());
        }
        accountPort.saveAllLocked(postings.stream().map(LedgerPosting::account).toList());
        return entries;
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> postReversal(CoinsAccountHandle account, List<LedgerEntryDraft> drafts) {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(drafts, "drafts");
        if (drafts.isEmpty()) {
            throw new IllegalArgumentException("A reversal posts at least one entry");
        }
        // Only a reversal skips the check of each step: any other movement
        // goes through post, so this never opens a way around the reservations.
        BigDecimal running = account.getTotalBalance();
        for (LedgerEntryDraft draft : drafts) {
            if (draft == null || draft.movementType() != CoinMovementType.COINS_REVERSAL) {
                throw new IllegalArgumentException("postReversal only posts COINS_REVERSAL entries");
            }
            running = requireBalanceAfter(account, running, draft);
        }
        BigDecimal net = running.subtract(account.getTotalBalance());
        if (net.signum() < 0 && account.wouldUncoverReservedBalance(running)) {
            // A backstop, like in post: LedgerReversalServiceImpl rejects it
            // first with REVERSAL_BLOCKED_BY_PENDING_HOLDS.
            log.error("CRITICAL: reversal would leave totalBalance {} of account {} below its reservedBalance {}",
                    running, account.getAccountId(), account.getReservedBalance());
            throw new IllegalStateException("The reversal would uncover the reserved balance");
        }
        List<CoinsLedgerEntryEntity> entries = new ArrayList<>(drafts.size());
        drafts.forEach(draft -> entries.add(recordEntry(draft)));
        account.moveBalance(net);
        accountPort.saveLocked(account);
        return entries;
    }

    private static void requireMatchingBalance(CoinsAccountHandle account, LedgerEntryDraft draft) {
        Objects.requireNonNull(account, "account");
        BigDecimal expected = requireBalanceAfter(account, account.getTotalBalance(), draft);
        // Checked before the entry, so a debit that uncovers what holds reserved
        // never leaves an entry without its balance, even if a caller catches it.
        // This is a backstop, not the business answer: each writer rejects that
        // debit first (CoinGrantWriter.hasEnough, ChallengeAdjustmentServiceImpl
        // with wouldUncoverReservedBalance). StudentAccountEntity.moveBalance
        // keeps the last check, for any other path that moves the balance.
        if (draft.amount().signum() < 0 && account.wouldUncoverReservedBalance(expected)) {
            log.error("CRITICAL: entry {} would leave totalBalance {} of account {} below its reservedBalance {}",
                    draft.ledgerEntryId(), expected, account.getAccountId(), account.getReservedBalance());
            throw new IllegalStateException("The debit would uncover the reserved balance");
        }
    }

    // Checks that the draft is of the account and that its balanceAfter is the
    // balance before it plus its amount; returns that balance.
    private static BigDecimal requireBalanceAfter(CoinsAccountHandle account, BigDecimal before,
                                                  LedgerEntryDraft draft) {
        Objects.requireNonNull(draft, "draft");
        if (!account.getAccountId().equals(draft.accountId())) {
            throw new IllegalArgumentException("The entry belongs to another account");
        }
        BigDecimal expected = before.add(draft.amount());
        if (draft.balanceAfter() == null || expected.compareTo(draft.balanceAfter()) != 0) {
            log.error("CRITICAL: entry {} of account {} records balanceAfter {}, but the movement leaves {}",
                    draft.ledgerEntryId(), account.getAccountId(), draft.balanceAfter(), expected);
            throw new IllegalStateException("balanceAfter does not match the account balance");
        }
        return expected;
    }

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity appendDebitEntry(UUID accountId, BigDecimal amountMagnitude, CoinDebitType type,
                                                   String orderId, String description) {
        if (type == null) {
            throw new IllegalArgumentException("A debit type is required");
        }
        requirePositive(amountMagnitude, "Debit magnitude must be positive");
        CoinsAccountHandle account = accountPort.lockById(accountId);
        BigDecimal resultingBalance = account.getTotalBalance();
        if (resultingBalance.compareTo(BigDecimal.ZERO) < 0) {
            debitMetrics.rejected(type);
            throw new NegativeBalanceDebitException("The confirmed debit left the balance negative: "
                    + resultingBalance);
        }
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), accountId, amountMagnitude.negate(),
                resultingBalance, type.toMovementType(), orderId, null, null, null, description,
                SystemActor.SYSTEM_USER_ID, null);
        CoinsLedgerEntryEntity entry = recordEntry(draft);
        debitMetrics.debited(type);
        return entry;
    }

    private void publishEntryEvent(CoinsLedgerEntryEntity entry) {
        CoinLedgerEventType eventType = CoinLedgerEventType.resolveFrom(entry.getMovementType());
        CoinsAccountHandle account = accountPort.findById(entry.getAccountId());
        // The reason of a reversal is free text and may carry personal data:
        // it stays in the entry (audit trail) but is not published.
        String publishedDescription = entry.getMovementType() == CoinMovementType.COINS_REVERSAL
                ? null : entry.getDescription();
        CoinLedgerEventPayload payload = new CoinLedgerEventPayload(entry.getAccountId(), account.getStudentId(),
                account.getCourseCohortId(), entry.getId(), entry.getAmount(), entry.getBalanceAfter(),
                entry.getMovementType(), entry.getSourceReferenceId(), publishedDescription,
                entry.getCreatedDatetime());
        String json = serialize(payload);
        String partitionKey = account.getStudentId() + PARTITION_SEPARATOR + account.getCourseCohortId();
        outboxPort.append(new OutboxMessage(UUID.randomUUID().toString(), AGGREGATE_TYPE,
                entry.getAccountId().toString(), partitionKey, eventType.name(), json));
    }

    private String serialize(CoinLedgerEventPayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize coins accounting event", e);
        }
    }

    private void requirePositive(BigDecimal value, String message) {
        if (value == null || value.compareTo(BigDecimal.ZERO) <= 0) {
            throw new InvalidLedgerAmountException(message);
        }
    }
}
