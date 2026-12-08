package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Audit lines about what Motor sent in a closure. They are facts about the
 * received event that Motor can be shown: they only audit, they never change
 * how the closure is settled.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
public class ChallengeFlagAuditor {

    /** Action: a shield was listed but not spent, no life was at stake. */
    static final String SHIELD_KEPT_NO_LIFE_AT_STAKE = "SHIELD_KEPT_NO_LIFE_AT_STAKE";

    /** Action: a shield was listed but not spent, the attempt was approved. */
    static final String SHIELD_KEPT_ATTEMPT_APPROVED = "SHIELD_KEPT_ATTEMPT_APPROVED";

    /** Action: a listed pass-only item was kept on a disapproval. */
    static final String BOOST_KEPT_ATTEMPT_DISAPPROVED = "BOOST_KEPT_ATTEMPT_DISAPPROVED";

    /** Action: a flag of Motor does not match what Accounting resolved. */
    private static final String FLAG_MISMATCH = "CHALLENGE_FLAG_MISMATCH";

    /** Splits a camel case name: subtractLive gives SUBTRACT_LIVE with the suffix. */
    private static final Pattern CAMEL_BOUNDARY = Pattern.compile("([a-z])([A-Z])");

    /** The only writer of the audit log. */
    private final AuditLogger auditLogger;

    /**
     * Checks addLive against the type and the verdict.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void addLifeMismatch(ChallengeAttemptCommand command, UUID accountId) {
        boolean recovery = command.challengeType() == ChallengeType.LIVES;
        boolean approved = command.verdict() == AttemptStatus.APPROVED;
        if (recovery && approved && !command.addLife()) {
            flagMismatch(command, accountId, "ADD_LIVE_FALSE_IN_APPROVED_RECOVERY");
        } else if (recovery && !approved && command.addLife()) {
            flagMismatch(command, accountId, "ADD_LIVE_TRUE_IN_DISAPPROVED_RECOVERY");
        } else if (!recovery && command.addLife()) {
            flagMismatch(command, accountId, "ADD_LIVE_TRUE_IN_NORMAL_ATTEMPT");
        }
    }

    /**
     * Checks subtractLive in a disapproved attempt with a life hold: with a
     * shield the life is kept, without one it is lost.
     * @param command closure of the attempt
     * @param accountId account already locked
     * @param shield whether a listed item is a reserved shield of the attempt
     */
    void subtractLifeMismatchOnDisapproval(ChallengeAttemptCommand command, UUID accountId, boolean shield) {
        if (shield && command.substractLife()) {
            flagMismatch(command, accountId, "SUBTRACT_LIVE_TRUE_WITH_SHIELD");
        } else if (!shield && !command.substractLife()) {
            flagMismatch(command, accountId, "SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD");
        }
    }

    /**
     * Audits the flags that came with a type that is not boolean: they were
     * read as false and the settlement goes on. One line per flag.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void unreadableFlags(ChallengeAttemptCommand command, UUID accountId) {
        for (String flag : command.unreadableFlags()) {
            flagMismatch(command, accountId,
                    CAMEL_BOUNDARY.matcher(flag).replaceAll("$1_$2").toUpperCase(Locale.ROOT) + "_NOT_BOOLEAN");
        }
    }

    /**
     * Audits an amount of coins that a disapproved attempt carried: it never
     * credits coins, so the amount is ignored.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void coinsIgnoredInDisapproval(ChallengeAttemptCommand command, UUID accountId) {
        coinsIgnored(command, accountId, "COINS_IGNORED_IN_DISAPPROVE");
    }

    /**
     * Audits an amount of coins that a recovery (LIVES) carried: a recovery
     * only gives a life, so the amount is ignored.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void coinsIgnoredInRecovery(ChallengeAttemptCommand command, UUID accountId) {
        coinsIgnored(command, accountId, "COINS_IGNORED_IN_LIVES");
    }

    /**
     * Audits a subtractLive that came true in an approved attempt.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void subtractLifeInApproved(ChallengeAttemptCommand command, UUID accountId) {
        flagMismatch(command, accountId, "SUBTRACT_LIVE_TRUE_IN_APPROVED");
    }

    /**
     * Audits an LLM that arrived with a life hold: Motor never reserves a
     * life for an LLM.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void llmWithLifeAtStake(ChallengeAttemptCommand command, UUID accountId) {
        flagMismatch(command, accountId, "LLM_WITH_LIFE_AT_STAKE");
    }

    /**
     * Audits a recovery (LIVES) that arrived with a life hold or reserved
     * items: Motor never reserves for a recovery.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void livesWithLifeAtStake(ChallengeAttemptCommand command, UUID accountId) {
        flagMismatch(command, accountId, "LIVES_WITH_LIFE_AT_STAKE");
    }

    /**
     * Audits shields that Motor listed and Accounting did not spend.
     * @param command closure of the attempt
     * @param accountId account already locked
     * @param action why they were not spent, one of the SHIELD_KEPT actions
     * @param shields how many shields were kept
     */
    void shieldKept(ChallengeAttemptCommand command, UUID accountId, String action, int shields) {
        auditLogger.record(AuditEvent.of(action, AuditActor.service(command.producer()), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail("eventId", command.eventId())
                .detail("verdict", command.verdict())
                .detail("shields", shields)
                .build());
    }

    /**
     * Audits items that Motor listed and Accounting did not spend because their
     * consumption rule is CONSUME_ON_PASS_ONLY and the attempt was disapproved
     * (tpi-accounting#148). The line goes out with the commit of the attempt.
     * @param command closure of the attempt
     * @param accountId account already locked
     * @param items how many items were kept
     */
    void passOnlyItemsKept(ChallengeAttemptCommand command, UUID accountId, int items) {
        auditLogger.record(AuditEvent.of(BOOST_KEPT_ATTEMPT_DISAPPROVED, AuditActor.service(command.producer()),
                        AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail("eventId", command.eventId())
                .detail("verdict", command.verdict())
                .detail("items", items)
                .build());
    }

    /**
     * Audits an amount of coins that an approved LLM carried: an LLM only
     * gives XP, so the amount is ignored, positive or negative. Zero or
     * absent is the normal value and leaves no line.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void coinsIgnoredInLlm(ChallengeAttemptCommand command, UUID accountId) {
        BigDecimal coins = command.coinsAwarded();
        if (coins != null && coins.signum() != 0) {
            auditLogger.record(mismatch(command, accountId, "COINS_IGNORED_IN_LLM")
                    .detail("coins", coins.toPlainString())
                    .build());
        }
    }

    /**
     * Audits bonuses that add up to more than the coins of the attempt (#585): they
     * are a part of the total, so Motor is wrong. The attempt is credited as one
     * entry for the whole amount, as before.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void bonusesExceedCoins(ChallengeAttemptCommand command, UUID accountId) {
        auditLogger.record(mismatch(command, accountId, "BONUSES_EXCEED_COINS")
                .detail("coins", command.coinsAwarded().toPlainString())
                .detail("bonuses", command.bonusCoins().toPlainString())
                .build());
    }

    /**
     * Audits a resources.bonuses that came but could not be read (#585). It is read
     * as no bonuses: the attempt is credited as one entry for the whole amount.
     * @param command closure of the attempt
     * @param accountId account already locked
     */
    void bonusesUnreadable(ChallengeAttemptCommand command, UUID accountId) {
        flagMismatch(command, accountId, "BONUSES_NOT_READABLE");
    }

    // Only a positive amount is a fact worth showing to Motor.
    private void coinsIgnored(ChallengeAttemptCommand command, UUID accountId, String reasonCode) {
        BigDecimal coins = command.coinsAwarded();
        if (coins != null && coins.signum() > 0) {
            auditLogger.record(mismatch(command, accountId, reasonCode)
                    .detail("coins", coins.toPlainString())
                    .build());
        }
    }

    private void flagMismatch(ChallengeAttemptCommand command, UUID accountId, String reasonCode) {
        auditLogger.record(mismatch(command, accountId, reasonCode).build());
    }

    // The result is SUCCESS because the settlement goes on; the reason says why.
    private AuditEvent.Builder mismatch(ChallengeAttemptCommand command, UUID accountId, String reasonCode) {
        return AuditEvent.of(FLAG_MISMATCH, AuditActor.service(command.producer()), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .reason(reasonCode)
                .detail("eventId", command.eventId())
                .detail("verdict", command.verdict())
                .detail("challengeType", command.challengeType())
                .detail("subtractLive", command.substractLife())
                .detail("addLive", command.addLife());
    }
}
