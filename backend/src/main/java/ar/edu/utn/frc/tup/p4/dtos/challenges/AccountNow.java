package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Current state of the account, not a balance at closure.
 * @param observedAt instant of the read
 * @param currentLives current lives
 * @param reservedLives reserved lives
 * @param maxLives PAR-12 maximum, null if Courses is down
 * @param totalBalance current coins
 */
public record AccountNow(
        @JsonProperty("observed_at") Instant observedAt,
        @JsonProperty("current_lives") int currentLives,
        @JsonProperty("reserved_lives") int reservedLives,
        @JsonProperty("max_lives") Integer maxLives,
        @JsonProperty("total_balance") BigDecimal totalBalance) {

    /**
     * Copy with the maximum of lives.
     * @param maximum PAR-12 maximum, or null
     * @return the new state
     */
    public AccountNow withMaxLives(Integer maximum) {
        return new AccountNow(observedAt, currentLives, reservedLives, maximum, totalBalance);
    }
}
