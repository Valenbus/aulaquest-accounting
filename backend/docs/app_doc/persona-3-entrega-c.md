# Persona 3 — Entrega C: escritor del ledger de vidas e inicialización

## Alcance

La Entrega C implementa la escritura del ledger de vidas: el escritor `LivesLedgerWriteService` (asiento y evento contable en el outbox común, en la misma transacción) y la inicialización de vidas que Persona 1 invoca en el alta de cuenta (`InitialLivesPort`). No incluye listeners de Kafka, ni la compra de vidas (Entrega D), ni reversiones (Fase 2; hoy existen, ver `persona-3-entrega-f.md`).

## Archivos

| Archivo | Qué es |
|---|---|
| `services/lives/LivesLedgerWriteService.java` | Interfaz del escritor. **Es del compañero de la rama `feature/challenges-results`**: se copió byte a byte (mismo blob `86180d9`) para que las dos PR mergeen sin conflicto. No modificarla desde esta rama. |
| `services/impl/lives/LivesLedgerWriteServiceImpl.java` | Implementación del escritor, espejo de `LedgerWriteServiceImpl` de monedas. |
| `services/impl/lives/InitialLivesAdapter.java` | Implementación real de `InitialLivesPort` (Persona 1). |
| `dtos/lives/LifeLedgerEventType.java` | Mapeo de `movementType` a `eventType`. |
| `dtos/lives/LifeCreditedPayload.java` / `LifeDebitedPayload.java` | Payloads de `LIFE_CREDITED` y `LIFE_DEBITED`. |
| `exceptions/lives/LivesAlreadyInitializedException.java` | Inicialización pedida sobre una cuenta que no es nueva. |
| `entity/lives/LivesLedgerEntryEntity.java` | Se agregó la fábrica `recoveryCredit` (`quantity = +1`). |
| `test/.../lives/LivesLedgerWriteIntegrationTest.java` | 17 tests contra MySQL 8, con cuentas y outbox reales. |
| `services/lives/LivesMetrics.java` | `accounting.lives.movements`, un asiento confirmado por tipo (G12-HU83 T03). Ver "Métricas". |

## Métricas

`accounting.lives.movements` (en Prometheus, `accounting_lives_movements_total`): un counter con el tag `movement_type` (`initial_credit`, `challenge_recovery_credit`, `life_purchase_credit`, `challenge_deduct`, `life_reversal`). Suma en `recordEntry`, el único camino de escritura del ledger, así que cuenta todos los asientos de vidas sin depender de quién los pida.

- **Se cuenta después del commit:** un asiento que se revierte (un alta o una liquidación que fallan después) no suma. Lo prueba `LivesLedgerWriteIntegrationTest.committedEntriesAreCountedByMovementType` contra MySQL.
- **Las cinco series existen en 0 desde el arranque,** para que `increase()` vea el primer asiento de cada pod. `life_reversal` suma con cada reversión de un intento ya liquidado (PR #356), también cuando el asiento vale 0.
- **Tags de baja cardinalidad:** solo el tipo, nunca la cuenta ni el alumno.

Panel "Movimientos de vidas", en la fila **Vidas** del dashboard "Accounting" (`docs/observability/grafana/accounting-dashboard.json`, G12-HU83 T04): `sum by (movement_type) (increase(accounting_lives_movements_total[1h]))`. Las métricas de la compra están en la Entrega D, y las de la conciliación en la Entrega F.

## Flag

Todo va detrás de `app.lives.writer.enabled` (el mismo flag que usa `LifeCreditServiceImpl` del compañero). Sin el flag no se crean ni el escritor ni `InitialLivesAdapter`. **Para prender el alta de Persona 1 (`app.accounts.lifecycle-enabled=true`) hay que prender también `app.lives.writer.enabled=true`**, porque `AccountLifecycleServiceImpl` necesita un `InitialLivesPort`. Desde la PR #36 los dos flags están prendidos en `application.properties`: el alta real desde `STUDENT_ENROLLED` ya inicializa las vidas.

## Contrato del escritor

Las dos operaciones exigen una transacción abierta por quien llama (`Propagation.MANDATORY`). Sin ella lanzan `IllegalTransactionStateException` sin escribir nada. Ninguna modifica contadores ni toma locks: registran lo que quien llama ya aplicó sobre la cuenta bloqueada.

| Operación | Tipos | Validación | Quién la usa |
|---|---|---|---|
| `recordCreditEntry(accountId, appliedDelta, livesAfter, movementType, sourceReferenceId, createdUser)` | `INITIAL_CREDIT`, `CHALLENGE_RECOVERY_CREDIT`, `LIFE_PURCHASE_CREDIT` | Por la fábrica de cada tipo: el inicial exige `delta = livesAfter`, la recuperación exige `delta = 1`, la compra admite `delta ≥ 0`. Débitos y `LIFE_REVERSAL` se rechazan. | `InitialLivesAdapter`, `LifeCreditServiceImpl` (recuperación) y, más adelante, la compra |
| `recordChallengeDeduct(accountId, livesAfter, challengeId, createdUser)` | `CHALLENGE_DEDUCT` (`-1`) | Fábrica `challengeDeduct` | `LifeHoldTransactionServiceImpl` (Persona 6), después de ajustar `currentLives`, `reservedLives` y `totalLivesLost` |

No valida ni trunca el delta contra el máximo de PAR-12: eso le toca a quien llama, igual que en monedas. Si una fábrica o la base rechazan el asiento, la excepción se propaga y la transacción de quien llama queda marcada para rollback, así que no queda ni el contador ni el hold ni el evento.

**Diferencia de nombres con el modelo.** `accounting-modelo.md` §2.b.b nombra `appendCreditEntry(accountId, quantity, movementType, sourceReferenceId, description)` y `appendDebitEntry(accountId, quantity, sourceReferenceId, description)`. La interfaz acordada con el compañero usa `recordCreditEntry` / `recordChallengeDeduct`, recibe `livesAfter` y `createdUser` y no tiene `description` (queda `NULL`, que el modelo permite). La semántica es la misma. El javadoc de la interfaz nombra solo dos créditos; la implementación acepta también `INITIAL_CREDIT`, como pide el modelo («vidas tiene tres créditos distintos»).

## Evento contable

`recordEntry` (privado) es el único camino de escritura: inserta en `lives_ledgers` y escribe una fila en `outbox_events` mediante `OutboxEventPort.append`. El relay de Persona 8 la publica después.

| Campo de outbox | Valor |
|---|---|
| `aggregate_type` | `LIVES_LEDGER` → `accounting.events` (ruta de Persona 8; era `accounting.ledger.events` hasta la PR #35) |
| `aggregate_id` | `accountId`, el mismo criterio que usa monedas |
| `partition_key` | `studentId:courseCohortId` |
| `event_id` | UUID nuevo por asiento; no se reutiliza el `eventId` de entrada ni el `sourceReferenceId` |

| `movementType` | `eventType` |
|---|---|
| `INITIAL_CREDIT`, `CHALLENGE_RECOVERY_CREDIT`, `LIFE_PURCHASE_CREDIT` | `LIFE_CREDITED` |
| `CHALLENGE_DEDUCT` | `LIFE_DEBITED` |
| `LIFE_REVERSAL` | `LIFE_MOVEMENT_REVERSED` (lo escribe `recordReversal`, PR #344; lo dispara `CHALLENGE_REVERSED`, PR #356) |

Payload de `LIFE_CREDITED`, con los nombres exactos del modelo (§4.a.b.a y §4.a.b.b):

```json
{ "studentId": "...", "courseId": "...", "livesAwarded": 0, "currentLives": 3,
  "movementType": "LIFE_PURCHASE_CREDIT", "sourceReferenceId": "ord-1" }
```

`livesAwarded` es el delta aplicado: una compra con la cuenta al máximo publica `0`, nunca la cantidad pedida. `courseId` es el `courseCohortId` de la cuenta.

**Propuesta, no contrato vigente:** el modelo no define el payload de `LIFE_DEBITED`. Se usa la misma forma con `quantity` (con signo, `-1`) en lugar de `livesAwarded`. Hay que confirmarlo con los consumidores (Notificaciones, Roadmap).

**No implementados:** `LIVES_EXHAUSTED` y `LIVES_AVAILABLE` (modelo §3, 2026-09-25). El propio modelo aclara que todavía falta definir qué método dispara cada uno.

## Inicialización (`InitialLivesAdapter`)

Persona 1 la llama dentro de la transacción del alta, en este orden: `create` → `initialize` → `saveLocked`.

1. Rechaza con `LivesAlreadyInitializedException` una cuenta que no es nueva: con `currentLives`, `reservedLives` o `totalLivesLost` distintos de cero, o que ya tiene `INITIAL_CREDIT`. La garantía real contra un doble inicial es el índice único de la base (Entrega B).
2. Fija `currentLives = initialLives` de la instantánea de PAR-12 que recibe (nunca `maxLives` ni un valor por defecto).
3. Registra `INITIAL_CREDIT` con `quantity = livesAfter = initialLives`, `sourceReferenceId = enrollmentId` y `created_user = SystemActor.systemUserId()`. Con `initialLives = 0` el asiento se registra igual, con cero.
4. No llama a `saveLocked`: eso le toca a Persona 1. Si algo falla, se revierte toda el alta.

Para el actor de sistema se usa `SystemActor` (Persona 8) y no `LivesAuditConstants` del compañero: tienen el mismo valor y así esta PR no necesita traer otro archivo de su rama.

## Pruebas

`LivesLedgerWriteIntegrationTest` (MySQL 8 con Testcontainers, cuentas y outbox reales):

| Caso del plan | Test |
|---|---|
| B.11–B.14: un inicial, un evento, `initialLives` y no `maxLives`, sin doble acreditación | `enrollmentInitializesLivesOnce` |
| B.15: `initialLives = 0` | `zeroInitialLivesIsStillRecorded` |
| B.16: rematriculación o cuenta vieja en cero | `rejectsSecondInitialization`, `rejectsInitializationOfAccountWithLives` |
| B.17 / I.84: un fallo posterior del alta revierte cuenta, asiento y evento | `enrollmentFailureRollsBackEverything` |
| B.18: dos altas concurrentes de la misma cuenta dejan una sola cuenta, un `INITIAL_CREDIT` y un evento (agregado en la Entrega G) | `concurrentEnrollmentsInitializeOnce` |
| D.31–D.33: compra al máximo registra y publica cero, con `orderId` | `purchaseAtMaximumRecordsZero` |
| C: recuperación `+1` con `challengeId`, y ningún otro delta | `recoveryCreditRecordsOneLife`, `recoveryCreditRejectsOtherDeltas` |
| E.41–E.46: el débito no vuelve a tocar contadores; `-1` y `challengeId` | `challengeDeductOnlyRecords` |
| E.48 / I.85: un fallo de la liquidación revierte asiento y evento | `settlementFailureRollsBackTheDeduct` |
| I.81–I.82: el eventType de cada tipo y un solo evento por asiento | `resolvesEventTypePerMovement` y los conteos de outbox |
| Transacción requerida | `writerRequiresCallerTransaction` |
| Tipos que no son crédito | `creditWriterRejectsNonCredits` |

Además hay 2 tests nuevos de la fábrica `recoveryCredit` en `LivesLedgerEntryEntityTest`.

**B.18 (agregado en la Entrega G, 2026-10-02):** `concurrentEnrollmentsInitializeOnce` lanza dos altas de la misma cuenta a la vez. `create` inserta enseguida (`insertAndLock`), así que la segunda choca con la unicidad `(student_id, course_cohort_id)` y falla con `DataIntegrityViolationException`, sin dejar asiento ni evento. El test no fuerza el orden: si las dos se solapan, la segunda espera el lock y falla al confirmar la primera, y si no se solapan falla igual por la clave duplicada. Las dos variantes prueban la misma garantía. El índice único de `INITIAL_CREDIT` sigue cubriendo la segunda inicialización de una cuenta que ya existe (B.16).

## Avisos para el compañero de `feature/challenges-results` (no se tocan sus archivos)

1. **`LifeCreditServiceImpl`, recorte a cero en silencio.** `appliedDelta = Math.min(1, Math.max(0, maxLives - currentLives))` da `0` si `maxLives = 0`. El escritor, la fábrica y el `CHECK` de la base exigen `+1` para la recuperación, así que ese caso termina en `InvalidLivesLedgerEntryException`. El modelo (§4.a.b.a) pide validar que `currentLives + 1` no supere el máximo y fallar explícitamente, no acreditar cero. **Resuelto en la PR #30:** ahora exige `currentLives = 0` y falla explícitamente si `maxLives < 1`.
2. **`LifeHoldTransactionServiceImpl.resolveLifeHold`, orden de locks.** Toma el lock del `life_hold` sin bloquear antes la cuenta. En el flujo real no hay problema: `ChallengeResolutionServiceImpl` ya bloqueó la cuenta (`lockByKey`) antes de llamarlo, así que se respeta la cuenta primero. Solo importa si alguien lo invoca fuera del orquestador.
3. **`LifeReversalService` sin implementación.** `ChallengeResolutionServiceImpl` lo inyecta y la reversión de vidas es Fase 2 (`CLAUDE.md`). Si prenden sus flags, el contexto no arranca si ese bean es obligatorio. **Resuelto en la PR #30 (2026-09-28):** la preparación de Fase 2 se sacó y `ChallengeResolutionServiceImpl` ya no inyecta `LifeReversalService`, así que no hay bean obligatorio que falte.
4. **La interfaz `LivesLedgerWriteService` está en las dos PR.** Si la cambian, hay que actualizar esta copia antes de mergear. **Resuelto:** la interfaz entró a `develop` con esta entrega, y la copia de la PR #30 es idéntica.
