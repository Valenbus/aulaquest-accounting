package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConceptResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOrganizationPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidRequest;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinGrantEntriesRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Manual grants of the whole organization, for its ADMIN only: a PROFESSOR is assigned to cohorts,
 * and an organization list has no cohort Courses could confirm. The organization is the one of the
 * request, never a parameter.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
public class CoinGrantOrganizationServiceImpl implements CoinGrantOrganizationService {
    /** Audit action of the list of the organization. */
    static final String ENTRIES_AUDIT_ACTION = "COIN_GRANT_ENTRIES_QUERY";
    /** Audit action of a void. */
    static final String VOID_AUDIT_ACTION = "COIN_GRANT_VOIDED";

    /** Who is calling, from the identity the Gateway verified. */
    private final AccountIdentityProvider identity;
    /** Decides who may do it. */
    private final AccountAuthorizationService authorization;
    /** What is enabled. */
    private final CoinGrantProperties properties;
    /** Limit of the amount in force. */
    private final CoinGrantLimits limits;
    /** Reads the grants. */
    private final CoinGrantEntriesRepository grantEntries;
    /** Writes the line of each query. */
    private final AuditLogger auditLogger;
    /** Voids a grant in its transaction. */
    private final CoinGrantVoider voider;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true) // the page and its total read the same snapshot
    public CoinGrantEntriesPage entries(CoinGrantEntriesQuery query) {
        Objects.requireNonNull(query, "query");
        AuthenticatedActor actor = identity.currentActor();
        authorization.authorizePlatformAdmin(actor);
        String organization = OrganizationContext.require();
        long total = grantEntries.count(organization, query);
        CoinGrantEntriesPage page = new CoinGrantEntriesPage(grantEntries.findPage(organization, query), query.page(),
                query.size(), total, (int) ((total + query.size() - 1) / query.size()));
        auditLogger.record(AuditEvent.of(ENTRIES_AUDIT_ACTION,
                        AuditActor.user(actor.subjectId(), ActorRole.ADMIN.name()), AuditResult.SUCCESS)
                .detail("returned", page.content().size()).build());
        return page;
    }

    /** {@inheritDoc} */
    @Override
    public CoinGrantOrganizationPolicyResponse policy() {
        authorization.authorizePlatformAdmin(identity.currentActor());
        if (!properties.allowedRoles().contains(ActorRole.ADMIN)) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        // Only an ADMIN gets here, and an ADMIN may void.
        return new CoinGrantOrganizationPolicyResponse(properties.allowedTargets(), properties.debitEnabled(),
                limits.maxAmount(), properties.maxStudents(),
                Arrays.stream(CoinGrantConcept.values()).map(CoinGrantConceptResponse::of).toList(), true);
    }

    /** {@inheritDoc} */
    @Override
    public CoinGrantVoidOutcome voidEntry(String courseId, UUID ledgerEntryId, CoinGrantVoidRequest request) {
        Objects.requireNonNull(request, "request");
        AuthenticatedActor actor = identity.currentActor();
        // The same people who may grant in the cohort: an admin of the organization or a professor
        // assigned to it. Asks Courses before the transaction opens.
        ActorRole role = authorization.authorizeCoinGrant(actor, courseId, properties.allowedRoles());
        AuditActor admin = AuditActor.user(actor.subjectId(), role.name());
        try {
            CoinGrantVoidOutcome outcome = voider.apply(request.voidId(), courseId, ledgerEntryId, request.reason(),
                    UUID.fromString(actor.subjectId()), role);
            if (!outcome.replayed()) {
                auditLogger.recordNow(AuditEvent.of(VOID_AUDIT_ACTION, admin, AuditResult.SUCCESS)
                        .reference(request.voidId()).detail("courseId", courseId)
                        .detail("ledgerEntryId", ledgerEntryId).build());
            }
            return outcome;
        } catch (CoinGrantRejectedException rejected) {
            auditLogger.recordNow(AuditEvent.of(VOID_AUDIT_ACTION, admin, AuditResult.REJECTED)
                    .reference(request.voidId()).reason(rejected.getRejection().name())
                    .detail("courseId", courseId).detail("ledgerEntryId", ledgerEntryId).build());
            throw rejected;
        }
    }
}
