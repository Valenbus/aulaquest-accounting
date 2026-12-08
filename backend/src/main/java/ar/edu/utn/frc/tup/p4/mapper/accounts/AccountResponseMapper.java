package ar.edu.utn.frc.tup.p4.mapper.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountPublicDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Component;

/** Explicit mappings keep derived values out of persistence and restrict the returned fields. */
@Component
@NoArgsConstructor
public class AccountResponseMapper {
    /**
     * Derives available coins without hiding debt or zero balances.
     * @param values persisted state
     * @param maxLives effective PAR-12 maximum
     * @return full account response
     */
    public AccountStateResponse state(AccountValues values, int maxLives) {
        return new AccountStateResponse(values.totalBalance().subtract(values.reservedBalance()),
                values.totalBalance(), values.reservedBalance(), values.currentLives(), maxLives,
                values.reservedLives(), values.totalLivesLost(), values.active());
    }

    /**
     * Maps the fields the ranking may show of another student, without ids.
     * @param values persisted state
     * @return reduced detail of one row
     */
    public AccountPublicDetail publicDetail(AccountValues values) {
        return new AccountPublicDetail(values.totalBalance(), values.currentLives(),
                values.totalLivesLost(), values.totalLivesLost() == 0);
    }

    /**
     * Derives the ranking tie-break flag from historical losses.
     * @param values minimal ranking projection
     * @return ranking input, not a computed ranking position
     */
    public RankingAccountSummary ranking(AccountRankingValues values) {
        return new RankingAccountSummary(values.studentId(), values.totalLivesLost(), values.totalLivesLost() == 0);
    }
}
