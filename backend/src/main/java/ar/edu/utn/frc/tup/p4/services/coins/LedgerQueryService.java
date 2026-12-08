package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import org.springframework.data.domain.Page;

import java.util.UUID;

/**
 * Read boundary over the immutable coins ledgers for a single account.
 * Rows come newest first, and reversal relationships point to their source
 * entry even when the source falls outside the requested time window.
 */
public interface LedgerQueryService {

    /**
     * Pages the ledger of one account.
     * @param accountId internal account identifier
     * @param query validated paging and time window
     * @return rows (possibly empty) plus the total matching the window
     */
    Page<LedgerEntryView> getLedgerForAccount(UUID accountId, LedgerHistoryQuery query);
}
