package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Reads ledger pages straight from the repository. Long reads (no coalesce
 * yet) leave the coalesce query for the Persona 1 contract release; this
 * service answers only the documented page contract.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.history.enabled", havingValue = "true", matchIfMissing = false)
public class LedgerQueryServiceImpl implements LedgerQueryService {

    /** Append-only ledger repository. */
    private final CoinsLedgerRepository repository;

    /**
     * {@inheritDoc}
     * <p>The page and its total in the same read-only transaction: read apart,
     * a credit between the two reads leaves the total out of step with the page.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<LedgerEntryView> getLedgerForAccount(UUID accountId, LedgerHistoryQuery query) {
        List<LedgerEntryView> rows = repository.findAccountPage(
                accountId, query.from(), query.to(), query.page(), query.size());
        long total = repository.countAccountEntries(accountId, query.from(), query.to());
        return new PageImpl<>(rows, PageRequest.of(query.page(), query.size()), total);
    }
}
