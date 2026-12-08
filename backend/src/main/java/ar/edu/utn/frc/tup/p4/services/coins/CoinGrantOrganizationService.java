package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOrganizationPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantVoidRequest;

import java.util.UUID;

/**
 * Manual grants seen from the whole organization, for its admin: no cohort is chosen yet. Every
 * grant is still of one cohort; these operations only read.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public interface CoinGrantOrganizationService {

    /**
     * Manual grants of every cohort of the organization of the caller, one row per student.
     * @param query paging, window and filters
     * @return one page, newest first
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if the caller is not ADMIN
     */
    CoinGrantEntriesPage entries(CoinGrantEntriesQuery query);

    /**
     * What the admin may do by hand in the organization.
     * @return the configuration in force
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if the caller is not
     *     ADMIN or ADMIN may not make grants
     */
    CoinGrantOrganizationPolicyResponse policy();

    /**
     * Voids one manual grant entry of a cohort with a compensating entry. ADMIN only.
     * @param courseId cohort of the grant
     * @param ledgerEntryId the grant entry
     * @param request void id and optional reason
     * @return the grant marked as voided and whether an earlier request already voided it
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException if refused
     */
    CoinGrantVoidOutcome voidEntry(String courseId, UUID ledgerEntryId, CoinGrantVoidRequest request);
}
