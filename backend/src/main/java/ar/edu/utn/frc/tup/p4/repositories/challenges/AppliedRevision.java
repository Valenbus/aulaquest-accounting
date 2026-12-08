package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import java.math.BigDecimal;

/**
 * Last revision of the result that was applied to an attempt.
 * @param resultRevision revision number, as Motor numbers it
 * @param verdict verdict applied after it
 * @param targetCoins coins the attempt was worth after it
 * @param state life and shield state the attempt was left in
 */
public record AppliedRevision(int resultRevision, AttemptStatus verdict, BigDecimal targetCoins,
                              AttemptState state) {
}
