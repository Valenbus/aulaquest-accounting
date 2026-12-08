package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeCoinsQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Reads the coins of an attempt from the ledger. Always loaded: the economic
 * outcome is a read and must not depend on the flag of the coin writers.
 */
@Service
@RequiredArgsConstructor
public class ChallengeCoinsQueryServiceImpl implements ChallengeCoinsQueryService {

    /** Append-only ledger repository. */
    private final CoinsLedgerRepository repository;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public BigDecimal sumNetAmount(UUID accountId, String challengeId) {
        return repository.sumChallengeNetAmount(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public boolean hasReversal(UUID accountId, String challengeId) {
        return repository.existsChallengeReversal(accountId, challengeId);
    }
}
