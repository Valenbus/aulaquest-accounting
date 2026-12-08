# 04 — Reserva de desafío (`POST /courses/{courseId}/challenge-reservations`)

## Alcance

Motor la llama al iniciar un intento (MS + `accounting.reservation.write`). `challengeId` = `attemptId` de Motor.
Con `life_at_stake=true`: `life_hold` `PENDING` + ítems; con `false`: solo ítems, `life_hold_id=null`.
Selección de ítems (`ChallengeItemSelector`): solo `EQUIPPED`; alcance por `content_type`
(`applicable_challenge_scope`); `is_exam=true` excluye los ítems con `usable_in_exams=false`; `item_filter`
(`items_allowed`, `allowed_effects`, `max_items`); **uno por `item_effect`** (gana `created_datetime`
más antiguo, menos `remaining_uses`, el `id` en el orden de `UUID` con signo (uno que empieza con 8 a f va antes que uno que empieza con 0 a 7)); tope cuenta efectos distintos.
Errores con forma `{reason, code, message}` (no `ErrorApi`). READ COMMITTED.

## Cobertura existente

`ChallengeReservationEndpointMySqlIntegrationTest`, `ChallengeReservationMySqlIntegrationTest`,
`ChallengeReservationConcurrencyMySqlIntegrationTest`, `ItemEffectContractMySqlIntegrationTest`
(`reservation-exam.json`, `reservation-not-exam.json`), `LifeHoldLockOrderMySqlIntegrationTest`.

## Datos base

`S1/C1` con `current_lives=2`. Ítems de `S1`: `I1` escudo (`ABSORB_FAILURE`, `ALL`, `EQUIPPED`),
`I2` multiplicador (`ALL`, `usable_in_exams=false`, `EQUIPPED`), `I3` otro escudo más nuevo `EQUIPPED`, `I4` `AVAILABLE`
(no equipado), `I5` `PRACTICAL_ONLY` `EQUIPPED`.

## Casos

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| RSV-01 | E2E-SVC | Datos base | `life_at_stake=true`, `PRACTICAL` | 201 con `life_hold_id`; `reserved_lives=1`; ítems `I1`, `I2`, `I5` → `RESERVED` con `reserved_challenge_id`; `I3` queda `EQUIPPED` (uno por efecto); `I4` intacto; transiciones `RESERVED` en `inventory_item_transitions`; respuesta sin `expires_at` | P0 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| RSV-02 | E2E-SVC | Idem | `life_at_stake=false` | Sin hold, `life_hold_id=null`, `reserved_lives=0`; ítems reservados | P0 | ✅ |
| RSV-03 | E2E-SVC | `current_lives = reserved_lives` | `life_at_stake=true` | 409 `INSUFFICIENT_LIVES`; nada reservado | P0 | ✅ |
| RSV-04 | E2E-SVC | Idem | `life_at_stake=false` | OK (no necesita vida) | P1 | ✅ `ReservationInventoryEndToEndMySqlIntegrationTest` |
| RSV-05 | E2E-SVC | — | Sin `life_at_stake` / `"true"` como texto / `null` | 400 `INVALID_REQUEST` | P1 | ✅ |
| RSV-06 | E2E-SVC | — | `is_exam` = `"true"` / `1` / `null` explícito | 400 `INVALID_REQUEST` | P1 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| RSV-07 | E2E-SVC | Datos base | `is_exam=true` | `I2` (`usable_in_exams=false`) no se reserva | P0 | ✅ `reservation-exam.json` |
| RSV-08 | E2E-SVC | Datos base | `is_exam` ausente / `false` | `I2` se reserva | P0 | ✅ |
| RSV-09 | E2E-SVC | Ítem `THEORETICAL_ONLY` | Reserva `PRACTICAL` | No se reserva | P1 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |
| RSV-10 | E2E-SVC | — | `item_filter.max_items=1` con 3 elegibles de efectos distintos | Queda 1 según el orden definido | P1 | ✅ `severalEligibleItemsAndAMaximumOfOneAlwaysKeepTheSameInstance` |
| RSV-11 | E2E-SVC | — | `item_filter.allowed_effects=[ABSORB_FAILURE]` | Solo el escudo | P1 | ✅ `allowingAbsorbFailureReservesOnlyTheShield` |
| RSV-12 | E2E-SVC | — | `item_filter.items_allowed` excluye `I1` | `I1` queda `EQUIPPED` | P1 | ✅ `itemsNotAllowedAnswersAnEmptyListAndKeepsTheLifeHold` |
| RSV-13 | E2E-SVC | — | `student_id` o `challenge_id` de 37 caracteres | 400 `INVALID_REQUEST` | P1 | ✅ |
| RSV-14 | E2E-SVC | Cuenta inexistente / inactiva | Reserva (con y sin vida, también reintento) | 404 `ACCOUNT_NOT_FOUND` / 409 `ACCOUNT_INACTIVE` | P0 | ✅ |
| RSV-15 | E2E-SVC | Reserva ya hecha (hold `PENDING`) | Reintento igual | 201 con **la reserva original** (mismos ítems, mismo `life_hold_id`), sin reservar de nuevo | P0 | ✅ `reservingTheSameAttemptTwiceReturnsTheSameHoldAndReservesOneLife` |
| RSV-16 | E2E-SVC | Hold del intento `RELEASED`/`COMMITTED` | Reintento | 409 `CHALLENGE_ALREADY_RESOLVED` | P0 | ✅ |
| RSV-17 | E2E-SVC | Intento con fila en `challenge_settlements` (liquidado o anulado), sin hold | Reserva | 409 `CHALLENGE_ALREADY_RESOLVED` (R5) | P0 | ✅ |
| RSV-18 | INT | Dos reservas del mismo intento en paralelo | Concurrencia | Solo 201, 409 (`RESERVATION_IN_PROGRESS`) o 503 (lock o pool agotado); nunca dos holds | P0 | ✅ |
| RSV-19 | INT | El alumno desequipa `I1` mientras la reserva espera el lock | Concurrencia | 201 sin `I1`: la reserva lee después del lock lo que dejó el alumno (READ COMMITTED), `I1` queda `AVAILABLE`; nunca un `RESERVED` desequipado | P0 | ✅ `ReservationUnequipRaceEndToEndMySqlIntegrationTest` |
| RSV-20 | INT | Reserva confirma mientras el PUT de equipar espera | Concurrencia | El PUT no desequipa un `RESERVED` | P0 | ✅ `InventoryEquipmentConcurrency...` |
| RSV-21 | E2E-SVC | Sin scope `accounting.reservation.write` / persona | Reserva | 403 con forma `{reason, code, message}` | P1 | ✅ `aUserWhoIsNotAServiceIsForbiddenAndNothingIsReserved` |
| RSV-22 | E2E-SVC | Ítem `REVOKED` o `CONSUMED` | Reserva | Nunca se reserva | P1 | ✅ `ReservationInventoryEndToEndMySqlIntegrationTest` |
| RSV-23 | E2E-SVC | Cuenta de otra organización con `organization_id` en query | Reserva | 404 | P0 | ✅ `OrganizationIsolationEndToEndMySqlIntegrationTest` |
| RSV-24 | INT | `challenge_type=LIVES` | Reserva | Acepta el campo; comportamiento sin ruteo por tipo (Motor no lo llama: test documental) | P2 | ✅ `ReservationAndHoldEdgesEndToEndMySqlIntegrationTest` |

## Límite conocido a documentar en un test (R5 del filtro)

Reintento sin hold sobre un primer pedido que no reservó nada aplica el filtro / `is_exam` del reintento.
