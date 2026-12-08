package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.StaleReservationRepository;
import ar.edu.utn.frc.tup.p4.repositories.challenges.StaleReservationRepository.Candidate;
import ar.edu.utn.frc.tup.p4.services.challenges.EngineAttemptStatusClient;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationMetrics.Result;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationMetrics.RunResult;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationReleaser.Outcome;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationRule.Decision;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Frees the reservations of attempts the engine already ended. This is not a
 * TTL: age only decides when to ask; what releases is the engine's answer.
 * It lists old reservations in a short transaction, asks the engine once per
 * organization, inside its context and with no transaction open, and then
 * releases each attempt in its own one. What the engine does not answer for,
 * or an error of our own in an organization, releases nothing for that
 * organization; the other organizations go on.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.challenges.stale-reservations.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class StaleReservationReleaseJob {

    /** MDC key of the log pattern, as in TraceCorrelationFilter. */
    private static final String MDC_REQUEST_ID = "requestId";

    /** Lists candidates in a short transaction. */
    private final TransactionTemplate listing;
    /** One transaction per attempt, in READ_COMMITTED. */
    private final TransactionTemplate perAttempt;
    /** Old reservations. */
    private final StaleReservationRepository candidates;
    /** Asks the engine. */
    private final EngineAttemptStatusClient engine;
    /** Releases one attempt. */
    private final StaleReservationReleaser releaser;
    /** What the job did. */
    private final StaleReservationMetrics metrics;
    /** UTC time source. */
    private final Clock clock;
    /** Minimum age of a reservation before asking. */
    private final Duration minAge;
    /** Time after the closure before releasing. */
    private final Duration closedMargin;
    /** Most candidates per page. */
    private final int maxPerRun;
    /** Most pages per run. */
    private final int maxPages;

    /**
     * Wires the collaborators.
     * @param transactionManager platform transaction manager
     * @param staleCandidates old reservations
     * @param engineClient batch query to the engine
     * @param attemptReleaser release of one attempt
     * @param staleMetrics counters of the job
     * @param environment source of min-age, closed-margin, max-per-run and max-pages-per-run
     */
    public StaleReservationReleaseJob(PlatformTransactionManager transactionManager,
            StaleReservationRepository staleCandidates, EngineAttemptStatusClient engineClient,
            StaleReservationReleaser attemptReleaser, StaleReservationMetrics staleMetrics,
            Environment environment) {
        int candidatesPerRun = Integer.parseInt(
                environment.getProperty("app.challenges.stale-reservations.max-per-run", "500"));
        if (candidatesPerRun <= 0) {
            throw new IllegalArgumentException("app.challenges.stale-reservations.max-per-run must be positive");
        }
        int pagesPerRun = Integer.parseInt(
                environment.getProperty("app.challenges.stale-reservations.max-pages-per-run", "5"));
        if (pagesPerRun <= 0) {
            throw new IllegalArgumentException(
                    "app.challenges.stale-reservations.max-pages-per-run must be positive");
        }
        this.listing = new TransactionTemplate(transactionManager);
        this.listing.setReadOnly(true);
        this.perAttempt = new TransactionTemplate(transactionManager);
        // An attempt in its own transaction, even inside another one.
        this.perAttempt.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // The account lock is followed by reads: READ_COMMITTED sees what committed while waiting.
        this.perAttempt.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.candidates = staleCandidates;
        this.engine = engineClient;
        this.releaser = attemptReleaser;
        this.metrics = staleMetrics;
        this.clock = Clock.systemUTC();
        this.minAge = Duration.parse(
                environment.getProperty("app.challenges.stale-reservations.min-age", "PT24H"));
        this.closedMargin = Duration.parse(
                environment.getProperty("app.challenges.stale-reservations.closed-margin", "PT48H"));
        this.maxPerRun = candidatesPerRun;
        this.maxPages = pagesPerRun;
    }

    /** One run of the job; its log lines share a requestId. */
    @Scheduled(cron = "${app.challenges.stale-reservations.cron:0 0 6 * * *}", zone = "UTC")
    public void run() {
        MDC.put(MDC_REQUEST_ID, "stale-reservations-" + UUID.randomUUID());
        try {
            releaseStale();
            metrics.run(RunResult.COMPLETED);
        } catch (RuntimeException failure) {
            // Only what affects the whole run reaches here: listing the candidates.
            // JOB-01: it is ours, so it goes with its stack and its count.
            metrics.run(RunResult.FAILED);
            log.error("Stale reservation run stopped, nothing else is released", failure);
        } finally {
            MDC.remove(MDC_REQUEST_ID);
        }
    }

    // The list is the same on every run, so attempts the engine says are still open
    // would fill the window and hide the stuck ones behind them. Pages walk past them:
    // the next page skips what stays in the list (not released), up to maxPages.
    private void releaseStale() {
        Instant now = clock.instant();
        LocalDateTime cut = LocalDateTime.ofInstant(now.minus(minAge), ZoneOffset.UTC);
        Tally tally = new Tally();
        int offset = 0;
        boolean windowFull = false;
        for (int page = 0; page < maxPages; page++) {
            int from = offset;
            List<Candidate> old = listing.execute(status -> candidates.findOlderThan(cut, maxPerRun, from));
            if (old == null || old.isEmpty()) {
                break;
            }
            int releasedBefore = tally.released;
            releasePage(old, now, tally);
            windowFull = old.size() == maxPerRun;
            if (!windowFull) {
                break;
            }
            // What was released left the list; the rest of the page stays before the next one.
            offset += old.size() - (tally.released - releasedBefore);
        }
        if (windowFull) {
            log.warn("Stale reservations: {} pages of {} candidates is the limit per run; "
                    + "the rest wait for the next run", maxPages, maxPerRun);
        }
        if (tally.asked > 0 || tally.unanswered > 0 || tally.organizationsFailed > 0) {
            log.info("Stale reservations: {} asked, {} kept by the rule, {} handled, {} failed, "
                    + "{} organizations without answer, {} organizations failed", tally.asked, tally.kept,
                    tally.handled, tally.failed, tally.unanswered, tally.organizationsFailed);
        }
    }

    // One page of candidates, organization by organization.
    private void releasePage(List<Candidate> old, Instant now, Tally tally) {
        // Without an organization there is nothing to ask: set apart before grouping.
        List<Candidate> withOrganization = old.stream()
                .filter(candidate -> candidate.organizationId() != null && !candidate.organizationId().isBlank())
                .toList();
        if (withOrganization.size() < old.size() && !tally.withoutOrganizationReported) {
            tally.withoutOrganizationReported = true;
            log.error("Stale reservations: {} candidates have no organization; they are skipped",
                    old.size() - withOrganization.size());
            metrics.count(Result.ORGANIZATION_FAILED);
            tally.organizationsFailed++;
        }
        // Sorted by organization, so every run asks in the same order.
        Map<String, List<Candidate>> byOrganization = withOrganization.stream().collect(
                Collectors.groupingBy(Candidate::organizationId, TreeMap::new, Collectors.toList()));
        for (Map.Entry<String, List<Candidate>> organization : byOrganization.entrySet()) {
            // One that did not answer or failed is not asked again on a later page.
            if (tally.skipped.contains(organization.getKey())) {
                continue;
            }
            try {
                processOrganization(organization.getKey(), organization.getValue(), now, tally);
            } catch (RuntimeException failure) {
                // Our own error in one organization must not leave the next ones unreleased.
                tally.skipped.add(organization.getKey());
                metrics.count(Result.ORGANIZATION_FAILED);
                tally.organizationsFailed++;
                log.error("Stale reservations: organization {} failed; its attempts are kept for the next run",
                        organization.getKey(), failure);
            }
        }
    }

    // The whole step of one organization: ask the engine, decide and release each attempt.
    private void processOrganization(String organizationId, List<Candidate> attempts, Instant now, Tally tally) {
        Optional<Map<String, EngineAttemptStatus>> answers = ask(organizationId, attempts);
        if (answers.isEmpty()) {
            tally.skipped.add(organizationId);
            metrics.count(Result.ENGINE_UNANSWERED);
            tally.unanswered++;
            return;
        }
        tally.asked += attempts.size();
        for (Candidate candidate : attempts) {
            Decision decision = StaleReservationRule.decide(
                    answers.get().get(candidate.challengeId()), now, closedMargin);
            if (!decision.releases()) {
                metrics.count(Result.KEPT);
                tally.kept++;
            } else {
                releaseOne(candidate, decision, tally);
            }
        }
    }

    // The token is per organization, so each one is asked inside its own context.
    // No transaction is open here: the engine call can take long or fail.
    // Empty if the engine does not answer: that organization releases nothing.
    // Only a failed call to the engine counts as no answer; any other error is ours
    // and is handled per organization (see releaseStale), not as an engine outage.
    private Optional<Map<String, EngineAttemptStatus>> ask(String organizationId, List<Candidate> attempts) {
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organizationId)) {
            return Optional.of(engine.statusOf(attempts.stream().map(Candidate::challengeId).toList()));
        } catch (GatewayCallException failure) {
            log.warn("Stale reservations: the challenge engine did not answer for organization {}; its {} "
                    + "attempts are kept for the next run: {}", organizationId, attempts.size(), failure.getMessage());
            return Optional.empty();
        }
    }

    // A failure in one attempt is counted and never stops the others.
    private void releaseOne(Candidate candidate, Decision decision, Tally tally) {
        try {
            Outcome outcome = perAttempt.execute(
                    status -> releaser.release(candidate.accountId(), candidate.challengeId(), decision));
            // JOB-01: nothing left to release is not the same as not enough proof (KEPT).
            metrics.count(outcome == Outcome.RELEASED ? Result.RELEASED : Result.NOTHING_TO_RELEASE);
            tally.handled++;
            if (outcome == Outcome.RELEASED) {
                tally.released++;
            }
        } catch (RuntimeException failure) {
            metrics.count(Result.FAILED);
            tally.failed++;
            log.error("Stale reservation of attempt {} could not be released; it stays for the next run",
                    candidate.challengeId(), failure);
        }
    }

    /** Counts of one run, shared by the steps of every organization. */
    private static final class Tally {
        /** Attempts sent to the engine and answered. */
        private int asked;
        /** Attempts actually released: they leave the list of candidates. */
        private int released;
        /** The candidates without organization were already reported. */
        private boolean withoutOrganizationReported;
        /** Organizations not asked again in this run: no answer, or an error of ours. */
        private final Set<String> skipped = new HashSet<>();
        /** Attempts the rule kept. */
        private int kept;
        /** Attempts released or kept after the engine answered. */
        private int handled;
        /** Attempts whose release failed. */
        private int failed;
        /** Organizations the engine did not answer for. */
        private int unanswered;
        /** Organizations that failed with an error of our own. */
        private int organizationsFailed;
    }
}
