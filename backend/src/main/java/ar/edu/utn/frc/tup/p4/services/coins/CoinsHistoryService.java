package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;

/**
 * History use case for one student's coins movements, scoped by cohort.
 * The {@code /me} flavor derives the student from the verified identity, never
 * from client input; the admin flavor takes an explicit student. A missing
 * account is an error, never an empty page: an empty page means the account
 * exists and has no movements in the window.
 */
public interface CoinsHistoryService {

    /**
     * Pages the movement history of the authenticated student in one cohort.
     * Without a verified identity in the request context it throws Spring
     * Security's AuthenticationCredentialsNotFoundException, answered as 401.
     * @param courseCohortId external cohort identifier
     * @param query validated paging and time window
     * @return one page of movements; without an account yet, a provisioning 404
     */
    LedgerHistoryPage currentStudentHistory(String courseCohortId, LedgerHistoryQuery query);

    /**
     * Pages the movement history of one explicit student in one cohort.
     * Confined to ADMIN role by the endpoint layer.
     * @param studentId exact external student identifier, never the caller's
     * @param courseCohortId external cohort identifier
     * @param query validated paging and time window
     * @return one page of movements; without an account, AccountNotFoundException
     */
    LedgerHistoryPage adminHistory(String studentId, String courseCohortId, LedgerHistoryQuery query);
}
