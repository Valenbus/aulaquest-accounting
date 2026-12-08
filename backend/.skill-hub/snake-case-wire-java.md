---
slug: snake-case-wire-java
title: snake_case HTTP wire names in a Java service
description: How a Spring Boot service puts snake_case on HTTP bodies and problem+json while its code
  and non-HTTP contracts stay camelCase.
when_to_use: Use when adding or renaming HTTP DTO fields in a Java service, turning problem+json extensions
  into snake_case, or enforcing wire naming with a contract test.
stack: java
type: convention
owning_team: Identidad y Usuarios
version: 1
tags:
- api
- contracts
- dto
- jackson
- json
- naming
- problem-json
- snake-case
- spring-boot
- wire-contract
---

## Rule

HTTP request and response bodies — including the extension members of `problem+json` — travel in **snake_case** (`first_names`, `access_token`, `retry_after_seconds`). The service keeps working in **camelCase** internally: every multi-word component of an HTTP record declares its wire name explicitly with `@JsonProperty("snake_case")`.

Never a global Jackson naming strategy (`spring.jackson.property-naming-strategy`) and never `@JsonNaming`: where the Boot-managed `ObjectMapper` also serializes Kafka payloads or Redis state (users-service injects it into the event publisher and the Redis stores, and a Lua script reads `familyId` from the stored JSON), a global strategy renames those in the same deploy. Check what shares the mapper before assuming it is harmless. The explicit annotation is scoped to the field where it is written, and it keeps every wire name greppable in review.

## What stays out

Unchanged, on purpose: Kafka event payloads (`shared/events`, `shared/notifications`, `EmailType`), Redis state (`auth/store`, `RefreshData`), JWT claims and JWKS (`TokenClaims`), enum values, HTTP headers, path and query parameters. Their tests must pass without edits; if one of them fails after this migration, a contract outside the HTTP wire was touched.

## Adopt it in a service

### Step 1 — Write the guard test first and watch it fail

`SnakeCaseContractTest` scans only the packages you list, so event and Redis records are never in scope. Replace the package names and the `com.example` DTO references with the service's own HTTP DTO packages and set the `scanned` floor comfortably below the real count (0 or 1 defeats its purpose; an exact count breaks on the next DTO).

Two things this recipe assumes, and you must check before trusting it:

- **The HTTP and event types live in different packages.** If they share one (common: a `dto` package holding both), a package scan cannot separate them: scanning it demands annotations on event payloads, which this convention forbids; skipping it leaves real HTTP DTOs unguarded. List the HTTP classes explicitly, exclude the event types with `addExcludeFilter(...)`, or scan by a marker annotation on the HTTP DTOs.
- **Every body is a record.** A body can also come from a plain or Lombok class, or from an entity returned directly by a controller; the record scanner cannot see any of them. Inventory controller return types and existing serializers first, annotate them too, and use a field/getter-aware check (the record-only loop is not enough).

The scanner also sees test classes that share the package on the test classpath; keep test fixtures out of the scanned packages, or filter them.

The invariant the guard enforces: every multi-word component of an HTTP DTO record declares `@JsonProperty("snake_case")` with exactly the name this test computes. The scan loop core:

```java
for (String pkg : HTTP_DTO_PACKAGES) {
    for (BeanDefinition definition : scanner.findCandidateComponents(pkg)) {
        scanned++;
        Class<?> type = Class.forName(definition.getBeanClassName());
        for (RecordComponent component : type.getRecordComponents()) {
            String expected = toSnakeCase(component.getName());
            if (expected.equals(component.getName())) {
                continue;
            }
            JsonProperty declared = component.getAccessor().getAnnotation(JsonProperty.class);
            if (declared == null || !expected.equals(declared.value())) {
                violations.add(type.getSimpleName() + "." + component.getName()
                        + " -> expected @JsonProperty(\"" + expected + "\")");
            }
        }
    }
}

assertThat(scanned).as("scanned DTO records").isGreaterThan(20);
assertThat(violations).isEmpty();
```

The full source is in the attached file `SnakeCaseContractTest.java` — both tests plus the imports, the scanner setup and the `toSnakeCase` helper; replace its `com.example` packages with the service's HTTP DTO packages before running it.

In users-service, at the guard commit `fd4a18d`, the first run reported 58 violations across 22 records (33 records scanned), each one printed as `LoginResponse.challengeId -> expected @JsonProperty("challenge_id")`.

### Step 2 — Annotate the records, field by field

Keep every validation annotation; add the import `com.fasterxml.jackson.annotation.JsonProperty` and the annotation only on multi-word components. Single-word components (`id`, `email`, `scope`, `code`) need nothing.

```java
public record ClientCredentialsRequest(
        @NotBlank @JsonProperty("client_id") String clientId,
        @NotBlank @JsonProperty("client_secret") String clientSecret,
        @NotBlank @JsonProperty("grant_type") String grantType,
        @NotBlank String scope,
        String audience) {
}
```

```java
public record UserMeResponse(String id,
                             @JsonProperty("first_names") String firstNames,
                             @JsonProperty("last_names") String lastNames,
                             String legajo, String email, Role role,
                             @JsonProperty("account_status") AccountStatus accountStatus,
                             @JsonProperty("must_change_password") boolean mustChangePassword,
                             @JsonProperty("first_login") boolean firstLogin,
                             @JsonProperty("guided_tour_completed") boolean guidedTourCompleted,
                             @JsonProperty("github_username") String githubUsername,
                             @JsonProperty("avatar_ref") String avatarRef,
                             @JsonProperty("avatar_url") String avatarUrl,
                             @JsonProperty("email_verified") boolean emailVerified,
                             @JsonProperty("created_at") Instant createdAt,
                             @JsonProperty("terms_accepted_at") Instant termsAcceptedAt,
                             @JsonProperty("terms_version") String termsVersion) { }
```

Run the guard until it passes. Then pin the serialization behavior with the round-trip test included in the attachment (it fails while an annotation is missing) and move on.

### Step 3 — Rename the bodies the record guard cannot see

Three kinds of body never appear in a record-only scan: a hand-built `Map`, `ProblemDetail` extension members set by key, and any body serialized from a class rather than a record (a plain or Lombok DTO, or an entity returned directly). All stay camelCase unless renamed at the source.

`/auth/token` answers a `Map<String,Object>`; insert the snake keys and pin the exact key set in its own test, because the guard does not reach it:

```java
        return Map.of(
                "access_token", token,
                "token_type", "Bearer",
                "expires_in", jwt.serviceTtl().toSeconds());
```

```java
    @Test
    void the_token_response_uses_exactly_the_snake_case_keys() {
        var response = controller.token(new ClientCredentialsRequest(
                CLIENT_ID, CLIENT_SECRET, "client_credentials",
                "users.profile.read", "users-service"));

        assertThat(response.keySet())
                .containsExactlyInAnyOrder("access_token", "token_type", "expires_in");
    }
```

Maps built in code can also carry a per-row snapshot (users-service: `AuditQueryService` builds `Map<String,Object>` with `m.put("first_names", ...)` for the audit history). Before renaming those keys, check whether the map is persisted: a stored map keeps the old keys in old rows and readers break, while a read-time map is safe (users' snapshot is built at read time on every request). Either way, pin the exact key set with an integration test — one fixture per entity type, `containsExactlyInAnyOrder(...)` plus an explicit `doesNotContain` of the old camelCase keys (users: `AuditControllerIT`, commit `f8c8738`).

`problem+json` extension members are set where the error is built:

```java
    public static ApiException pendingAccount(AccountStatus status) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorTypes.PENDING_ACCOUNT,
                "Account pending validation", "The account is not active.")
                .with("account_status", status.name());
    }

    public static ApiException tooManyAttempts(Duration retryAfter) {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, ErrorTypes.TOO_MANY_ATTEMPTS,
                "Too many attempts", "Attempt limit exceeded. Try again later.")
                .with("retry_after_seconds", retryAfter.toSeconds());
    }
```

and `request_id` where the `ProblemDetail` is assembled:

```java
        String requestId = req.getHeader("X-Request-Id");
        if (requestId != null) {
            pd.setProperty("request_id", requestId);
        }
```

### Step 4 — Update every reader of the renamed keys

Extensions are consumed through the extras map, not through annotations. `Retry-After` is built from `retry_after_seconds`: rename the producer and miss the reader and the header disappears with a green build.

```java
        Object retry = ex.getExtras().get("retry_after_seconds");
        if (retry != null) {
            headers.add(HttpHeaders.RETRY_AFTER, String.valueOf(retry));
        }
```

Pin the reader with its own test — a 429 still carries the header:

```java
    @Test
    void a_rate_limit_error_still_sets_the_Retry_After_header() {
        var ex = ApiException.tooManyAttempts(Duration.ofSeconds(900));
        var response = new GlobalExceptionHandler().api(ex, new MockHttpServletRequest());

        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("900");
    }
```

Then `grep -rn "retryAfterSeconds\|accountStatus\|requestId" src/main` and separate wire keys from log keys before renaming anything else.

### Step 5 — Align tests, scripts and docs that read raw JSON

- Integration tests that read responses as a `Map` (`.get("challengeId")`) or send raw JSON (`{"challengeId": ...}`) must use the wire names; they fail loudly, which is the point. Do not "fix" them by relaxing to camelCase.
- Regression and curl scripts: update request bodies and the `json`/`grep` reads; verify with `bash -n` plus a grep for the old names.
- Docs and `AGENTS.md`: document the convention where consumers read it (users-service does it in SPEC §17.6, the wire-naming section, and fixes the stale access-token step).

### Step 6 — Ship both sides in one window

This project migrates big-bang: the service and its frontend merge and deploy together, and the service cuts a **MAJOR** release. A snake_case backend against an old camelCase frontend loses every renamed field. Where the field is required, bean validation answers 400 (`clientId: must not be blank`); where it is optional, the write succeeds with the field silently dropped — `UpdateUserProfileDetailsRequest.emailVisibleToCourse` returns 200 and changes nothing. Reads are silent too: `expires_in` never matches a camelCase `expiresIn`, so the value arrives `undefined`. There is no safe intermediate state. Inventory consumers first (`grep -rn "accessToken\|clientId\|firstNames" <other repos>`), notify them (Cursos, anything reading `/profile/{id}` or `/auth/token`), then flip. A consumer of a backend that still rejects unknown properties (the courses service) can keep using the raw-JSON workaround documented in `roster-professor-assignment` — it is a legacy in-slice workaround, not an option for users-service, whose bodies now travel snake_case; do not re-add `SKIP_CASE_CONVERSION` for users endpoints.

Before the flip, cross-check the wire keys each consumer SENDS against what the DTO declares — a one-time matrix, DTO key vs consumer key, for every body. Real drift: the FE sent `{ roles: [...] }` while `RoleChangeRequest` requires `role`, so the PATCH answered 400 with a misleading `role: must not be null`; had the field been optional, the value would have vanished silently.

## Pitfalls

- **`Retry-After` lookup key.** `GlobalExceptionHandler` reads the extension by name to set the header; rename both sides or the header silently disappears (Step 4).
- **Map-based responses are outside the record guard.** `/auth/token` is a `Map<String,Object>`; assert its exact keys in a test.
- **MDC/log keys are not wire keys.** `RequestLogFilter` uses the MDC key `requestId`; do not rename it to `request_id` "for consistency", and do not touch `CourseRosterClient` for the same reason.
- **Dynamic map keys.** If an error body carries field names as map keys (e.g. `errors: { field_name: ... }`), clients that case-convert recursively will camelize them too; document the expectation or keep such payloads flat. The Angular side owns that behavior (the companion entry `snake-case-wire-angular`; both entries are published together).
- **springdoc reads `@JsonProperty`.** Record schemas pick the wire names up automatically; do not double-document them. A `Map` response cannot, so update its `@ApiResponse` text by hand.
- **The Gateway still answers `accountStatus`, not `account_status`.** `AccountStateGuard` builds its 403 extras with the camelCase key while this service now builds `account_status` (`AccountStateGuard.java:110`). An Angular client that converts error bodies sees one spelling; any other consumer sees two in the same 403 family. Align the Gateway or document the asymmetry in the consumers' contract (consumer-visible follow-up, not part of this service's migration).
- **Acronyms disagree with the consumer's converter.** `toSnakeCase("userID")` is `user_id`, but the Angular `camelToSnake` inserts an underscore before every capital and produces `user_i_d`; `APIKey` becomes `apikey` here and `a_p_i_key` there (digits agree: `address2Line` is `address2_line` on both sides). Prefer a single uppercase boundary (`userId`) for new fields; if an acronym already exists, declare `@JsonProperty` with the exact name the consumers convert to, not the one this test computes.
- **Required fields 400, optional fields vanish.** Spring Boot ignores unknown JSON properties: an old camelCase body against a snake_case backend only fails bean validation on missing required fields; optional fields are silently dropped (200, no change). Never read a 200 as proof the old body still works.
- **Test fixtures and scripts** that hardcode old camelCase keys are the main source of false reds; fix the fixture, not the wire name.
- **A green build is not proof the out-of-scope contracts survived.** Check that `git diff origin/develop...HEAD -- src/main/java/**/shared/events src/main/java/**/auth/store src/main/java/**/shared/notifications src/main/java/**/auth/tokens` is empty, and run the Kafka/Redis tests untouched.

## Verify

- The guard test fails on an unannotated multi-word record component — remove one annotation and watch it fail; restore it and watch it pass.
- `./mvnw -B verify` passes (or `mvn -B verify` where the repo has no wrapper), and the Kafka and Redis tests were not edited.
- No camelCase wire names remain in HTTP bodies: grep tests, scripts and docs, and run one end-to-end curl through the gateway (`/auth/token`, a 429 with `Retry-After`, a gated 403).
- The consuming frontend flips in the same release, and every consumer was notified before the window.
