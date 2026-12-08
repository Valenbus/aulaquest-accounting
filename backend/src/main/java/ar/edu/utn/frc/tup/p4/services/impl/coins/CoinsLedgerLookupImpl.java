package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsLedgerLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class CoinsLedgerLookupImpl implements CoinsLedgerLookup {

    /** Its repository. */
    private final CoinsLedgerRepository ledger;

    /** {@inheritDoc} */
    @Override
    public boolean hasDebit(UUID accountId, String reference, CoinDebitType debitType) {
        return ledger.findMovementTypesByReference(accountId, reference).stream()
                .anyMatch(type -> type.name().equals(debitType.name()));
    }

    /** {@inheritDoc} */
    @Override
    public Set<TransactionPhase> phasesOf(UUID accountId, String reference) {
        return ledger.findMovementTypesByReference(accountId, reference).stream()
                .map(CoinMovementType::transactionPhase)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(TransactionPhase.class)));
    }
}
