package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationRequest;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ContentType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The regular expressions of {@link ChallengeReservationRequest} are text
 * (an annotation needs a constant), so they can drift from the enums. These
 * tests fail if someone adds an enum value and forgets the expression.
 */
class ChallengeReservationRequestTypesTest {

    @Test
    @DisplayName("content_type: la expresión lista exactamente los valores de ContentType")
    void contentTypeRegexpListsExactlyTheEnum() {
        assertEquals(names(ContentType.values()), alternatives(ChallengeReservationRequest.CONTENT_TYPE_REGEXP));
        for (ContentType value : ContentType.values()) {
            assertTrue(value.name().matches(ChallengeReservationRequest.CONTENT_TYPE_REGEXP), value.name());
        }
    }

    @Test
    @DisplayName("challenge_type: la expresión lista exactamente los valores de ChallengeType")
    void challengeTypeRegexpListsExactlyTheEnum() {
        assertEquals(names(ChallengeType.values()), alternatives(ChallengeReservationRequest.CHALLENGE_TYPE_REGEXP));
        for (ChallengeType value : ChallengeType.values()) {
            assertTrue(value.name().matches(ChallengeReservationRequest.CHALLENGE_TYPE_REGEXP), value.name());
        }
    }

    private static Set<String> names(Enum<?>[] values) {
        return Arrays.stream(values).map(Enum::name).collect(Collectors.toSet());
    }

    private static Set<String> alternatives(String regexp) {
        return Set.of(regexp.split("\\|"));
    }
}
