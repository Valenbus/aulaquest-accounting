package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class CoinHoldLookupImpl implements CoinHoldLookup {

    /** Its repository. */
    private final CoinHoldRepository holds;

    /** {@inheritDoc} */
    @Override
    public Optional<CoinHoldEntity> findHold(UUID holdId) {
        return holds.findById(holdId);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinHoldEntity> findHoldOfOrder(UUID accountId, String orderId) {
        return holds.findByAccountAndOrder(accountId, orderId);
    }
}
