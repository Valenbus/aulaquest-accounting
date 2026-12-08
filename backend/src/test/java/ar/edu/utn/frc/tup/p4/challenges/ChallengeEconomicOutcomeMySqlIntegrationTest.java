package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.TimeZone;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Economic outcome of an attempt against MySQL 8: coins and items net of
 * rectifications and reversals, pending and absent cases, Courses down, no
 * transaction while Courses answers, and a read concurrent with a write.
 */
@TestPropertySource(properties = "app.challenges.rectification.enabled=true")
class ChallengeEconomicOutcomeMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    @Autowired
    private PlatformTransactionManager transactionManager;

    private static String route(Fixture account, String attempt) {
        return "/api/accounting/courses/" + account.course() + "/accounts/" + account.student()
                + "/challenges/" + attempt + "/economic-outcome";
    }

    private ResultActions read(Fixture account, String attempt) throws Exception {
        return read(account, attempt, TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private ResultActions read(Fixture account, String attempt, String organizationId) throws Exception {
        return mvc.perform(get(route(account, attempt))
                .header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-engine")
                .header("X-Organization-Id", organizationId)
                .header("X-Service-Scopes", "MS,accounting.account.read"));
    }

    @Test
    void approvedAttemptReportsItsCoinsAndTheCurrentAccount() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40.00", null));

        read(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("SETTLED"))
                .andExpect(jsonPath("$.result_revision").value(0))
                .andExpect(jsonPath("$.attempt_effect.lives.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.lives.net_life_delta").value(0))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(40.0))
                .andExpect(jsonPath("$.attempt_effect.items.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.items.entries.length()").value(0))
                .andExpect(jsonPath("$.account_now.current_lives").value(INITIAL_LIVES))
                .andExpect(jsonPath("$.account_now.max_lives").value(CohortLivesStub.DEFAULT_LIVES))
                .andExpect(jsonPath("$.account_now.observed_at").exists());
    }

    @Test
    void failedAttemptWithAShieldReportsTheSpentChargeWithTheItemCopy() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield));

        read(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.attempt_effect.lives.net_life_delta").value(0))
                .andExpect(jsonPath("$.attempt_effect.lives.life_reason").value("SHIELD_APPLIED"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(0.0))
                .andExpect(jsonPath("$.attempt_effect.items.entries.length()").value(1))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].sequence").value(1))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].item_instance_id").value(shield.toString()))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].item_effect").value(ABSORB_FAILURE))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].transition_type").value("RESOLVED"))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].charge_spent").value(true))
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].result_revision").doesNotExist())
                .andExpect(jsonPath("$.attempt_effect.items.entries[0].occurred_at").exists());
    }

    @Test
    void aDirectReversalOfTheCreditMakesTheCoinsUnknownAndNothingElseMoves() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40.00", null));
        JsonNode before = new ObjectMapper().readTree(read(account, attempt).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        UUID credit = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM coins_ledgers "
                + "WHERE account_id = ? AND source_reference_id = ? AND movement_type = 'CHALLENGE_CREDIT'",
                String.class, account.id().toString(), attempt));

        // The ADMIN channel (off by default) writes a COINS_REVERSAL and
        // leaves the outcome row alone.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                ledgerReversalSpy.reverseTransaction(credit, UUID.randomUUID(), ActorRole.ADMIN,
                        "direct reversal", null));
        JsonNode after = new ObjectMapper().readTree(read(account, attempt).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());

        assertEquals("CONFIRMED", before.get("attempt_effect").get("coins").get("status").asText());
        assertEquals("UNKNOWN", after.get("attempt_effect").get("coins").get("status").asText());
        assertTrue(after.get("attempt_effect").get("coins").get("net_amount").isNull());
        // The pair of the root did not move: the coins block says so.
        assertEquals(before.get("result_revision"), after.get("result_revision"));
        assertEquals(before.get("correlation_id"), after.get("correlation_id"));
        assertEquals(before.get("outcome_version"), after.get("outcome_version"));
        assertEquals(before.get("reversed"), after.get("reversed"));
        assertEquals(before.get("attempt_effect").get("lives"), after.get("attempt_effect").get("lives"));
        assertEquals(before.get("attempt_effect").get("items"), after.get("attempt_effect").get("items"));
    }

    @Test
    void occurredAtIsTheRealInstantWhateverTheZoneOfTheJvm() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield));
        // The column read as text is the reference: no driver and no JVM zone can touch it.
        Instant stored = Instant.parse(jdbcTemplate.queryForObject(
                "SELECT DATE_FORMAT(created_datetime, '%Y-%m-%dT%H:%i:%s.%fZ') FROM inventory_item_transitions "
                        + "WHERE account_id = ? AND challenge_id = ? AND transition_type = 'RESOLVED'",
                String.class, account.id().toString(), attempt));

        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"));
        try {
            String body = read(account, attempt).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString();
            String occurred = new ObjectMapper().readTree(body).get("attempt_effect").get("items")
                    .get("entries").get(0).get("occurred_at").asText();
            assertEquals(stored, Instant.parse(occurred), "a JVM at -03 used to shift it by 3 hours");
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    @Test
    void rectificationAndReversalAreNetWithoutCountingTwice() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, attempt, 2, "APPROVED", "40.00"));

        read(account, attempt)
                .andExpect(jsonPath("$.settlement_status").value("RECTIFIED"))
                .andExpect(jsonPath("$.result_revision").value(2))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(40.0));

        String reversalEvent = UUID.randomUUID().toString();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure), reversalEvent);

        // A reversal is no revision: result_revision stays, correlation_id changes.
        read(account, attempt)
                .andExpect(jsonPath("$.settlement_status").value("REVERSED"))
                .andExpect(jsonPath("$.reversed").value(true))
                .andExpect(jsonPath("$.result_revision").value(2))
                .andExpect(jsonPath("$.correlation_id").value(reversalEvent))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(0.0));
    }

    @Test
    void abortedAttemptHasNoEconomicEffectConfirmed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        read(account, attempt)
                .andExpect(jsonPath("$.settlement_status").value("ABORTED"))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(0.0))
                .andExpect(jsonPath("$.attempt_effect.items.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.attempt_effect.items.entries.length()").value(0));
    }

    @Test
    void attemptWithoutTraceIsNotSettledAndEveryBlockIsPending() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        read(account, UUID.randomUUID().toString())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.settlement_status").value("NOT_SETTLED"))
                .andExpect(jsonPath("$.attempt_effect.lives.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.coins.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").doesNotExist())
                .andExpect(jsonPath("$.attempt_effect.items.status").value("PENDING"))
                .andExpect(jsonPath("$.attempt_effect.items.entries").doesNotExist())
                .andExpect(jsonPath("$.account_now.current_lives").value(INITIAL_LIVES));
    }

    @Test
    void missingAccountAndAccountOfAnotherOrganizationAreNotFound() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();

        read(new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), account.course()), attempt)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
        read(account, attempt, "99999999-9999-9999-9999-999999999999")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"))
                .andExpect(jsonPath("$.account_now").doesNotExist());
    }

    @Test
    void coursesDownGivesNullMaxLivesAndKeepsTheRest() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "40.00", null));
        when(lifeParameters.forCohort(anyString())).thenThrow(new LifeParametersUnavailableException());

        read(account, attempt)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.account_now.max_lives").doesNotExist())
                .andExpect(jsonPath("$.account_now.current_lives").value(INITIAL_LIVES))
                .andExpect(jsonPath("$.attempt_effect.coins.net_amount").value(40.0));
    }

    @Test
    void coursesIsAskedWithNoTransactionOpen() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        AtomicBoolean asked = new AtomicBoolean();
        AtomicBoolean transactionOpen = new AtomicBoolean(true);
        when(lifeParameters.forCohort(anyString())).thenAnswer(invocation -> {
            asked.set(true);
            transactionOpen.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new LifeParameters(1, INITIAL_LIVES, INITIAL_LIVES);
        });

        read(account, UUID.randomUUID().toString()).andExpect(status().isOk());

        assertTrue(asked.get());
        assertFalse(transactionOpen.get());
    }

    @Test
    void aReadConcurrentWithARectificationAndAReversalNeverMixesTwoVersions() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, true).andExpect(status().isCreated());
        String closure = completed(account, attempt, "DISAPPROVE", "0", null);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, closure);

        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        List<String[]> samples = new ArrayList<>();
        ObjectMapper json = new ObjectMapper();
        Thread reader = new Thread(() -> {
            try {
                while (writing.get()) {
                    JsonNode body = json.readTree(read(account, attempt).andReturn().getResponse()
                            .getContentAsString());
                    samples.add(new String[] {body.get("settlement_status").asText(),
                            body.get("attempt_effect").get("coins").get("net_amount").asText(),
                            body.get("result_revision").asText()});
                }
            } catch (Exception | AssertionError exception) {
                failure.set(exception);
            }
        });
        reader.start();
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_RESULT_RECTIFIED", MOTOR, account,
                rectification(account, attempt, 2, "APPROVED", "40.00"));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));
        writing.set(false);
        reader.join();

        assertEquals(null, failure.get());
        assertFalse(samples.isEmpty());
        for (String[] sample : samples) {
            // Each response is one whole state: status, revision and coins match.
            switch (sample[0]) {
                case "SETTLED" -> assertTrue("0".equals(sample[2]) && new BigDecimal(sample[1])
                        .signum() == 0, "SETTLED with another state: " + String.join(",", sample));
                case "RECTIFIED" -> assertTrue("2".equals(sample[2]) && new BigDecimal(sample[1])
                        .compareTo(new BigDecimal("40")) == 0,
                        "RECTIFIED with another state: " + String.join(",", sample));
                case "REVERSED" -> assertTrue("2".equals(sample[2]) && new BigDecimal(sample[1])
                        .signum() == 0, "REVERSED with another state: " + String.join(",", sample));
                default -> throw new AssertionError("Unexpected status " + sample[0]);
            }
        }
    }
}
