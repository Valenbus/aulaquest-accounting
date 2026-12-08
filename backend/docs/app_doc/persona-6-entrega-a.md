# Persona 6 - Entrega A: contratos de reservas de vidas (`life_holds`)

## Propósito y alcance

Este documento publica los contratos de la Entrega A de Persona 6. Nació como contrato para que las Personas 1, 3, 5, 7 y 8 integraran sus flujos con las reservas de vidas antes de que el módulo existiera; hoy describe el módulo implementado y su estado de integración.

Persona 6 es dueña de:

- El modelo y la persistencia de `life_holds`. La tabla nace en `V6__create_life_holds.sql`; `V20261007115809__life_holds_without_expiration.sql` le sacó el vencimiento (#97).
- `LifeHoldTransactionService`: `createLifeHold`, `resolveLifeHold`, `releaseForChallengeCancellation` y `findLifeHold`; y `LifeHoldDeactivationAdapter` para la baja de cuenta.
- `LifeHoldQueryService`: consulta de un hold por id.
- `ChallengeReservationService` y su endpoint `POST ${app.api.private-path}/courses/{courseId}/challenge-reservations`: la reserva conjunta de vida e ítems al iniciar un desafío.
- El endpoint de salvaguarda `GET ${app.api.private-path}/life-holds/{lifeHoldId}`.
- Las excepciones propias: `InsufficientLivesException`, `LifeHoldNotFoundException`, `LifeHoldInvalidStateException` y `LifeHoldAlreadyExistsException`.

Persona 6 **no** es dueña de:

| Tema | Dueño |
|---|---|
| `student_accounts`, alta, baja, archivado, bloqueo de la cuenta y excepciones de cuenta | Persona 1 |
| `lives_ledgers` y el asiento `CHALLENGE_DEDUCT`. Persona 6 solo lo pide | Persona 3 |
| `coin_holds`. No hay dependencia entre los dos tipos de hold | Persona 4 |
| `inventory_items`, la reserva y liberación de ítems, `ReservedItem` | Persona 5 |
| `ChallengeResolutionService`: decidir cuándo se liquida un desafío y coordinar monedas, vidas e ítems. Persona 6 le expone `resolveLifeHold` | Persona 7 |
| `processed_events`, `outbox_events`, el relay, Kafka, los reintentos y el DLT | Persona 8 |
| Decidir si un intento se aprueba, se desaprueba o lo protege un escudo | Motor de Desafíos |

La Entrega A fue solo documentación. Las entregas siguientes (B a F) ya están en `develop`; ver "Estado de las entregas" al final.

## Estado de la integración

**Persona 6 está integrada con los colaboradores reales.** No quedan puertos propios ni dobles en `src/main`: los dobles solo existen en `src/test`. `app.lifeholds.enabled=true` está prendido en `application.properties`.

| Colaborador | Clase real que usa Persona 6 | Para qué |
|---|---|---|
| Persona 1 | `AccountAccessService` (`lockByKey`, `lockById`, `saveLocked`), `StudentAccount`, `AccountNotFoundException`, `AccountInactiveException` | Bloquear y actualizar la cuenta |
| Persona 1 | `AccountLifeReservationsPort`, implementado por `LifeHoldDeactivationAdapter` | Baja de cuenta y archivado (`AccountDeactivationResourcesImpl`) |
| Persona 3 | `LivesLedgerWriteService.recordChallengeDeduct` | Asiento `CHALLENGE_DEDUCT` en `resolveLifeHold` con `CHALLENGE_FAILED` |
| Persona 5 | `InventoryItemService.reserveItemsForChallenge`, `releaseReservedItemsForChallenge`, `ReservedItem`, `ItemNotAvailableException` | Reservar ítems al iniciar y devolverlos cuando Motor anula el intento |
| Persona 7 | `ChallengeResolutionServiceImpl` llama a `resolveLifeHold` (`CHALLENGE_COMPLETED`) y a `releaseForChallengeCancellation` (`CHALLENGE_ABORTED`) | Liquidación y anulación de intentos. Depende de `accounting.messaging.consumers-enabled`: apagado por defecto en el repo, prendido en la plataforma (`.tpi/platform/docker-compose.yml`) |
| Persona 8 | Outbox (`LifeHoldEventWriter`), `SystemActor` | `LIFE_HOLD_RELEASED` |

**La baja real llega a `LifeHoldDeactivationAdapter`.** `AccountDeactivationResourcesImpl` libera primero los holds de monedas (`CoinHoldDeactivationAdapter`, PR #89), después los de vidas y después el inventario, y por cada hold `PENDING` se escribe `LIFE_HOLD_RELEASED` con `ACCOUNT_DEACTIVATED`. El escenario 41 de `ChallengeSettlementAtomicityMySqlIntegrationTest` (baja y liquidación en paralelo) sigue deshabilitado: le falta `app.accounts.lifecycle-enabled=true` en esa clase.

La reserva al iniciar un desafío no llega por Kafka: es el endpoint síncrono `POST ${app.api.private-path}/courses/{courseId}/challenge-reservations` (acuerdo con Motor del 2026-09-26, PR #55). Por eso no hay comando, ni `registerIfAbsent`, ni respuesta en outbox para la reserva: Motor recibe la respuesta en el mismo pedido HTTP.

## Modelo `life_holds`

La tabla ya está creada en `src/main/resources/db/migration/V6__create_life_holds.sql`, con auditoría en `life_holds_audit` (V9) y triggers en V10. Persona 6 la mapea tal cual está. No agrega columnas ni migraciones.

| Columna | Tipo | Regla |
|---|---|---|
| `id` | `CHAR(36)` | PK (UUID). No se reutiliza. |
| `account_id` | `CHAR(36)` | FK a `student_accounts(id)`, `ON UPDATE RESTRICT ON DELETE RESTRICT`. |
| `student_id`, `course_id` | `CHAR(36)` | Se guardan porque hacen falta en los eventos de salida y para armar `partition_key` (`studentId:courseId`). |
| `challenge_id` | `CHAR(36)` | Desafío para el que se reserva la vida. |
| `quantity` | `INT` | Siempre 1 (`CHECK quantity = 1`). No existe `increaseHold` para vidas. |
| `status` | `ENUM` | `PENDING`, `COMMITTED` o `RELEASED`. Default `PENDING`. |
| `release_reason` | `ENUM` nullable | Se completa solo cuando `status = RELEASED` (`CHECK chk_life_holds_release_reason`). |
| `created_datetime`, `created_user`, `last_updated_datetime`, `last_updated_user`, `is_active` | Auditoría | `is_active` no se usa para ocultar holds resueltos. |

Invariantes:

1. **Decisión histórica del 2026-09-22:** un único hold por `(account_id, challenge_id)` para siempre (`UNIQUE uq_life_holds_account_challenge`). La PR #437 propone reemplazarla por un hold terminal por generación y uno `PENDING` como máximo por cuenta e intento; el índice anterior deja de existir. El cambio está pendiente de revisión de equipo y coordinación con Motor y consumidores; ver `CLAUDE.md` y `docs/accounting-modelo.md` para el diseño de la PR.
2. Solo se sale de `PENDING`. `COMMITTED` y `RELEASED` son terminales.
3. `reservedLives` de la cuenta es igual a la cantidad de holds `PENDING` de esa cuenta. Se actualiza en la misma transacción que el cambio de `status`.
4. Solo `CHALLENGE_FAILED` escribe en `lives_ledgers` (a través de Persona 3). Crear, liberar, aplicar escudo, aprobar y dar de baja nunca escriben en el ledger.
5. Nunca hay `DELETE`, ni físico ni lógico. El hold queda en su estado terminal.
6. No hay FK hacia tablas de Motor, Mercado ni inventario. El vínculo con esos dominios es solo por `challenge_id`.

### Estados

| Estado | Significado | Terminal |
|---|---|---|
| `PENDING` | La vida está reservada mientras el alumno hace el desafío. | No |
| `COMMITTED` | La vida se pierde de verdad: se descuenta de `currentLives` y se asienta `CHALLENGE_DEDUCT`. | Sí |
| `RELEASED` | La reserva se libera sin costo. | Sí |

### Motivos de liberación (`release_reason`)

| Valor | Cuándo | Quién lo decide |
|---|---|---|
| `CHALLENGE_APPROVED` | Aprobó sin necesitar protección. | Motor, vía `lifeResolution` |
| `SHIELD_APPLIED` | Aprobó y un escudo absorbió una falla. | Motor, vía `lifeResolution` |
| `ACCOUNT_DEACTIVATED` | Baja de la cuenta: desmatriculación o archivado. | Accounting, a partir de la baja de Persona 1 |
| `CHALLENGE_ABORTED` | Motor cerró el intento sin liquidarlo, con cualquier `closure_reason`. Antes se llamaba `CHALLENGE_CANCELLED`. | Motor, con `CHALLENGE_ABORTED` en `challenges.events` (Persona 7) |

`CHALLENGE_FAILED` no es un motivo de liberación: el hold pasa a `COMMITTED` y `release_reason` queda en `NULL`.

## Contratos provistos por Persona 6

Firmas implementadas en `develop`. Salvo la reserva (endpoint HTTP de Motor) y la consulta, son llamadas internas de Accounting. Ninguna abre una transacción propia, salvo donde se indica.

| Operación | Firma | Quién la invoca | Transacción |
|---|---|---|---|
| Reserva conjunta | `ChallengeReservationResponse createChallengeReservation(String studentId, String courseId, String challengeId, String contentType, boolean lifeAtStake)` | `ChallengeReservationController` (`POST .../challenge-reservations`, Motor) | Abre la suya, en `READ COMMITTED` |
| Crear hold | `LifeHoldEntity createLifeHold(StudentAccount lockedAccount, String challengeId)` (cuenta ya bloqueada por quien llama, PR #55) | Solo `ChallengeReservationService` | `MANDATORY` |
| Resolver hold | `LifeHoldEntity resolveLifeHold(String eventId, UUID accountId, String challengeId, LifeResolution lifeResolution)` | Persona 7 (`ChallengeResolutionService`, `CHALLENGE_COMPLETED`) | `MANDATORY`, la de liquidación de Persona 7 |
| Liberar por baja | `void releaseForDeactivation(StudentAccount lockedAccount, AccountDeactivationContext context)` (`LifeHoldDeactivationAdapter`, puerto `AccountLifeReservationsPort` de Persona 1) | Persona 1 (baja y archivado) | `MANDATORY`, la de baja de Persona 1 |
| Liberar por cancelación | `LifeHoldEntity releaseForChallengeCancellation(UUID accountId, String challengeId)` | Persona 7 (`resolveAbortedAttempt`, `CHALLENGE_ABORTED`) | `MANDATORY` |
| Buscar hold | `Optional<LifeHoldEntity> findLifeHold(UUID accountId, String challengeId)`, sin lock | La reserva y la liquidación/anulación | `MANDATORY`, después del lock de la cuenta |
| Consultar hold | `LifeHoldStatusResponse getLifeHold(UUID lifeHoldId)` | Endpoint propio (Motor) | Solo lectura, sin lock |

`LifeResolution` = `CHALLENGE_APPROVED | SHIELD_APPLIED | CHALLENGE_FAILED`. Llega ya decidido por Motor: Persona 6 no calcula ni el escudo ni la aprobación.

### `resolveLifeHold`: firma y comportamiento

La firma sigue al modelo actualizado del PR #13: `(eventId, accountId, challengeId, lifeResolution)`. No recibe `lifeHoldId`, porque el evento `CHALLENGE_COMPLETED` de Motor no lo trae. Buscar por `(accountId, challengeId)` es válido gracias a la invariante del hold único. `eventId` se usa solo en logs y trazas: la idempotencia de la liquidación es de Persona 7.

1. Bloquea la cuenta `accountId` a través de Persona 1 y exige que esté activa. Si Persona 7 ya la bloqueó en la misma transacción, se reutiliza ese lock.
2. Bloquea el hold `(accountId, challengeId)` con `FOR UPDATE`.
3. Si no existe, lanza `LifeHoldNotFoundException`. Si existe pero no está `PENDING`, lanza `LifeHoldInvalidStateException`.
4. Según `lifeResolution`:
   - `CHALLENGE_APPROVED` o `SHIELD_APPLIED`: `reservedLives -= 1` y `RELEASED` con esa razón. No toca `currentLives` ni el ledger.
   - `CHALLENGE_FAILED`: `reservedLives -= 1`, `currentLives -= 1`, `totalLivesLost += 1` y `COMMITTED`. Recién después llama a `LivesLedgerWriteService.recordChallengeDeduct` de Persona 3 (`CHALLENGE_DEDUCT`, `sourceReferenceId = challengeId`).
5. Guarda el hold y la cuenta. Cualquier excepción se propaga para que Persona 7 revierta su liquidación entera.

Implementado (Entrega D) en `LifeHoldTransactionServiceImpl`, con `LifeResolution` en `services/lifeholds`. Si `reservedLives` o `currentLives` no cubren el hold, se loguea como error crítico y se corta, sin ajustar el valor. Con el módulo prendido hace falta también `app.lives.writer.enabled=true`. Pruebas: `LifeHoldResolutionTest` (unitarias) y `LifeHoldServicesMySqlIntegrationTest` (MySQL real: el asiento, el hold y los contadores se confirman o se revierten juntos).

### Mapeo de excepciones para `LIQUIDATION_REJECTED` (Persona 7)

| Excepción que ve Persona 7 | `reason` de `LIQUIDATION_REJECTED` | Cuándo |
|---|---|---|
| `LifeHoldNotFoundException` (Persona 6) | `LIFE_HOLD_NOT_FOUND` | No existe **ningún** hold para `(accountId, challengeId)` |
| `LifeHoldInvalidStateException` (Persona 6) | `LIFE_HOLD_INVALID_STATE` | El hold existe pero ya es `COMMITTED` o `RELEASED`, por ejemplo porque Motor anuló el intento antes de que llegara la liquidación |
| `AccountNotFoundException` (Persona 1) | `ACCOUNT_NOT_FOUND` | La cuenta no existe. La lanza el contrato real de Persona 1 al bloquear |
| `AccountInactiveException` (Persona 1) | `ACCOUNT_INACTIVE` | La cuenta está inactiva |

Aclaraciones:

- El PR #13 se contradice: L1382 dice que la búsqueda no filtra por estado, y L1438 define `LIFE_HOLD_NOT_FOUND` como "no hay ningún hold PENDING". Persona 6 toma la primera lectura. "No existe" y "ya resuelto" son casos distintos, y el segundo es la ventana de liquidación tardía, que tiene que distinguirse.
- La excepción de estado se llama **`LifeHoldInvalidStateException`**. Persona 6 no define ni importa `InvalidHoldStateException`, que es de Persona 4. Si se confunden, un rechazo de negocio se trataría como fallo técnico y terminaría en el DLT. Persona 7 tiene que traducir por tipo.
- Una liquidación tardía, cuando el hold ya se liberó (anulación o baja de cuenta), se rechaza con `LifeHoldInvalidStateException`. Persona 6 no reabre el hold.

### Liberación por baja (contrato con Persona 1)

Persona 1 definió el puerto `AccountLifeReservationsPort.releaseForDeactivation(StudentAccount lockedAccount, AccountDeactivationContext context)` y lo llama desde `AccountDeactivationResourcesImpl`. El contexto (motivo, `eventId` y `producer` de la baja) lo agregó la #155 para la línea de auditoría `LIFE_HOLDS_RELEASED_BY_DEACTIVATION`, que el adaptador escribe con `AuditLogger` (ver `persona-3-entrega-g.md`). Persona 6 lo implementa en `LifeHoldDeactivationAdapter` (es lo que el plan llamaba `releaseAllPendingLifeHolds`):

1. Usa la transacción y el lock de cuenta de Persona 1. No vuelve a bloquear la cuenta.
2. Bloquea los holds `PENDING` de la cuenta (`FOR UPDATE`).
3. Por cada uno: `RELEASED` con `ACCOUNT_DEACTIVATED`, `reservedLives -= 1` y una fila de outbox `LIFE_HOLD_RELEASED`.
4. Al terminar, `reservedLives` tiene que valer 0 (`CLAUDE.md`: al desactivar, `reservedLives` pasa a 0). Si no vale 0, se loguea como error crítico y se lanza la excepción. No se fuerza el valor a 0 en silencio.
5. No toca `currentLives`, `totalLivesLost`, el ledger ni los ítems. Los ítems los desactiva Persona 1 directamente con Persona 5.

### Endpoint de salvaguarda

`GET ${app.api.private-path}/life-holds/{lifeHoldId}`, con `@PreAuthorize("hasRole('MS')")`. Lo usa solo Motor, con identidad de servicio. No es para alumnos ni profesores.

```json
{ "lifeHoldId": "uuid", "challengeId": "uuid", "status": "RELEASED", "releaseReason": "CHALLENGE_ABORTED" }
```

- Si el id no existe, devuelve 404 con el formato de error del proyecto y `error = LIFE_HOLD_NOT_FOUND`. Un id que no es UUID devuelve 400 `INVALID_PARAMETER`.
- Implementado (HU16b): `LifeHoldQueryController` y `LifeHoldQueryService`, con respuesta `LifeHoldStatusResponse`. Lee el hold por PK sin lock y está detrás de `app.lifeholds.enabled`. No devuelve `accountId` ni `studentId`: Motor ya sabe de quién es el intento.
- No hay `POST /life-holds`, ni resolución o liberación por HTTP, ni listado de holds del alumno.

## Contratos requeridos

La Entrega A proponía puertos propios (`LifeAccountPort`, `LivesLedgerDebitPort`, `ChallengeItemsPort`, `LifeHoldIdempotencyPort`, `LifeHoldOutboxPort`, `LifeHoldActorProvider`) con dobles, para no esperar a los demás. **Nunca llegaron a crearse:** cuando Persona 6 empezó a programar, los contratos de Personas 1, 3, 5 y 8 ya estaban en `develop`, así que el código usa directamente las clases reales de la tabla de "Estado de la integración". Tampoco se crearon `ReservationResult`, `RejectionReason` ni `ReservationRejectionWriter`: con la reserva por HTTP, el rechazo es la respuesta del endpoint (`ChallengeReservationExceptionHandler`).

Lo que Persona 6 le pidió a Persona 5 quedó expuesto en `InventoryItemService` con `accountId` como primer parámetro:

- `reserveItemsForChallenge(UUID accountId, String challengeId, List<UUID> itemInstanceIds)`: todos o ninguno. Si un ítem no está disponible lanza `ItemNotAvailableException` y no reserva nada. Devuelve `List<ReservedItem>`.
- `releaseReservedItemsForChallenge(UUID accountId, String challengeId)`: `RESERVED` a `AVAILABLE`, sin consumo. Si no hay ninguno, no hace nada.

Las dos se unen a la transacción del llamador y bloquean los ítems después de que Persona 6 ya bloqueó la cuenta y el hold.

## Eventos

### Entrada: `CHALLENGE_ATTEMPT_RESERVATION_REQUESTED` (comando de Motor)

> **Reemplazado (2026-09-26, acuerdo con Motor; implementado en la PR #55):** la reserva al iniciar un desafío ya no llega por `CHALLENGE_ATTEMPT_RESERVATION_REQUESTED` en `challenges.reservations`. Es el endpoint síncrono `POST ${app.api.private-path}/courses/{courseId}/challenge-reservations` (ver `docs/accounting-modelo.md`, 4.b.b.b). Lo que sigue queda como historia de la propuesta por Kafka.


- Tópico: `challenges.reservations` (contrato de Motor). Producer: `tema-05-motor`.
- Payload histórico, tomado del modelo de ese momento. Ya no aplica: no hay comando por Kafka y `ttlSeconds` desapareció (#101 y #97).

```json
{
  "eventId": "uuid",
  "eventType": "CHALLENGE_ATTEMPT_RESERVATION_REQUESTED",
  "producer": "tema-05-motor",
  "payload": {
    "studentId": "uuid",
    "courseId": "uuid",
    "challengeId": "uuid",
    "equippedItemIds": ["uuid"],
    "ttlSeconds": 5400
  }
}
```

Es un **comando**, así que la respuesta se guarda (`resultPayload`) y se reenvía si el comando llega de nuevo. Si el `eventType` es desconocido, el mensaje va al DLT (Persona 8).

### Salida: respuestas de la reserva

Con la reserva por HTTP no hay eventos de respuesta: `CHALLENGE_ATTEMPT_RESERVATION_CREATED` y `CHALLENGE_ATTEMPT_RESERVATION_REJECTED` no se publican. El éxito es la respuesta `201` del endpoint (`ChallengeReservationResponse`) y el rechazo es `{reason, code, message}` (`ChallengeReservationRejection`; `code` desde el contrato común de errores, #247), armado por `ChallengeReservationExceptionHandler`:

| Excepción | HTTP | `reason` |
|---|---|---|
| `AccountNotFoundException` (Persona 1) | 404 | `ACCOUNT_NOT_FOUND` |
| `AccountInactiveException` (Persona 1) | 409 | `ACCOUNT_INACTIVE` |
| `InsufficientLivesException` | 409 | `INSUFFICIENT_LIVES` |
| `ItemNotAvailableException` (Persona 5) | 409 | `ITEM_NOT_AVAILABLE` |
| `LifeHoldInvalidStateException` | 409 | `CHALLENGE_ALREADY_RESOLVED` (propuesto, sin confirmar con Motor) |
| `LifeHoldAlreadyExistsException` | 409 | `RESERVATION_IN_PROGRESS` |

### Salida: liberación (propuesta, a confirmar con Motor)

Tópico: `accounting.events` (contratos-kafka v3 en adelante), aggregate `LIFE_HOLD`, `partition_key` `studentId:courseId`. Está en `docs/contracts/accounting-service.asyncapi.yaml`. Persona 6 propone el mismo formato que `HOLD_RELEASED` de monedas, con aggregate `LIFE_HOLD` y **sin `correlationId`**, porque nadie los pidió:

| `eventType` | Lo emite | Payload |
|---|---|---|
| `LIFE_HOLD_RELEASED` | `LifeHoldDeactivationAdapter` (`ACCOUNT_DEACTIVATED`) y `releaseForChallengeCancellation` (`CHALLENGE_ABORTED`) | `lifeHoldId`, `studentId`, `courseId`, `challengeId`, `status = RELEASED`, `releaseReason`, `releasedAt` |

Sin este evento, Motor no se entera de que un intento en curso se quedó sin vida reservada. `LIFE_HOLD_EXPIRED` ya no existe (#97). `resolveLifeHold` **no** emite evento propio: el resultado de la liquidación lo publica Persona 7, y el asiento de pérdida lo publica Persona 3 (`LIFE_DEBITED`).

Todo evento se escribe en `outbox_events` dentro de la misma transacción que el cambio del hold. Persona 6 nunca publica directo al broker.

## Orden de bloqueo y transacciones

**Regla única en todo el módulo: cuenta, después `life_hold`, después ítems.** Es el mismo orden que usan Personas 1, 3, 4 y 7. Reemplaza los órdenes del PDF de referencia, que en la reserva bloquea los ítems antes que la cuenta y en la resolución bloquea el hold antes que la cuenta. Con esos órdenes, una baja de cuenta de Persona 1 (cuenta y después holds) que corre al mismo tiempo que una liquidación de Persona 7 (hold y después cuenta) se puede trabar en un deadlock. El modelo ya sigue este orden en la reserva (`accounting-modelo.md` 4.b.b.b, `createChallengeReservation`, paso 1). El orden se sostiene por revisión del código: el test contra MySQL real (ver "Qué se verificó", abajo) prueba la espera y la revalidación, no el orden ni la ausencia de deadlock.

| Operación | Quién abre la transacción | Secuencia de locks |
|---|---|---|
| `createChallengeReservation` | Persona 6 (`READ COMMITTED`, una por pedido HTTP) | cuenta (`lockByKey`), luego se inserta el hold, luego ítems (Persona 5) |
| `createLifeHold` | El llamador (`MANDATORY`) | cuenta |
| `resolveLifeHold` | Persona 7 (`MANDATORY`) | cuenta (se reutiliza el lock de P7), luego hold `(accountId, challengeId)` |
| `releaseForDeactivation` (`LifeHoldDeactivationAdapter`) | Persona 1 (`MANDATORY`), que ya bloqueó la cuenta | holds `PENDING` de la cuenta |
| `releaseForChallengeCancellation` | El llamador (`MANDATORY`) | cuenta, luego hold (se revalida `PENDING`), luego ítems |

Reglas:

- Nunca se bloquea un `life_hold` antes que su cuenta.
- Ningún método de Persona 6 que corre dentro de la transacción de otro hace commit propio.
- Si falla un colaborador (Persona 1, 3 o 5), se revierten también los cambios de Persona 6.
- Los reintentos repiten la unidad de trabajo entera, protegida por la idempotencia. No se reintenta un paso suelto.
- Un choque de unicidad en la base no se atrapa para seguir usando una transacción que ya quedó marcada para rollback.

**Qué se verificó.** `LifeHoldLockOrderMySqlIntegrationTest`, contra MySQL 8 real (Testcontainers), fuerza el cruce en lugar de esperar que ocurra por azar: la primera transacción termina su trabajo y queda abierta con sus locks, la segunda arranca y el test espera a ver su conexión en `LOCK WAIT` en `information_schema.INNODB_TRX` (no mira sobre qué fila espera), y recién ahí confirma la primera. Cubre cuatro cruces sobre la misma cuenta:

| Primera (gana el lock) | Segunda (espera) | Resultado de la segunda |
|---|---|---|
| Liquidación `CHALLENGE_FAILED` | Baja de cuenta | Termina bien y no encuentra holds `PENDING`: sin `LIFE_HOLD_RELEASED` |
| Baja de cuenta | Liquidación | `AccountInactiveException` (`ACCOUNT_INACTIVE`), sin asiento |
| Anulación (`CHALLENGE_ABORTED`) | Liquidación | `LifeHoldInvalidStateException`, sin asiento |
| Liquidación `CHALLENGE_APPROVED` | Anulación (`CHALLENGE_ABORTED`) | `LifeHoldInvalidStateException`, sin `LIFE_HOLD_RELEASED` |

En los cuatro, la segunda espera, vuelve a leer después del lock y ve el resultado de la primera: sacando la revalidación del hold en `resolveLifeHold` o en `releaseForChallengeCancellation`, el test falla. Lo que **no** prueba es el orden de bloqueo ni la ausencia de deadlock: la primera nunca espera, así que no se puede formar un ciclo con ningún orden (invertir el orden de bloqueo no hace fallar ningún cruce). Probarlo exige que las dos transacciones tomen su primer lock antes de que la otra avance. Los cruces corren con el aislamiento por defecto (REPEATABLE READ): no cierran el pendiente de `CLAUDE.md` sobre "bloquear y después leer" en la liquidación y la anulación de `ChallengeResolutionServiceImpl`, que no fijan aislamiento. Los ítems tampoco se ejercitan: `InventoryItemService` es un mock.

La baja del test hace lo que `AccountLifecycleServiceImpl.unenroll` hace con las vidas: bloquea la cuenta (`lockById` en el test, `lockByKey` en `unenroll`), libera los holds por el puerto de Persona 1 (`releaseForDeactivation`), marca la cuenta inactiva y la guarda. No libera holds de monedas ni inventario, que en la baja real son parte de `AccountDeactivationResourcesImpl`. Por eso la liquidación que espera a una baja se rechaza con `ACCOUNT_INACTIVE`: valida la cuenta antes que el hold, igual que en `ChallengeSettlementRejectionsMySqlIntegrationTest`. Las dos reservas simultáneas están cubiertas aparte en `ChallengeReservationMySqlIntegrationTest`.

### `createLifeHold`

1. Recibe la cuenta ya bloqueada por quien llama (PR #55: un solo lock de cuenta por transacción). Si la cuenta no existe, lo rechaza quien la bloquea, con `ACCOUNT_NOT_FOUND`.
2. Si la cuenta está inactiva, se rechaza con `ACCOUNT_INACTIVE`.
3. Si ya existe un hold para `(accountId, challengeId)` en cualquier estado, lanza `LifeHoldAlreadyExistsException` (ver Pendientes). El chequeo es seguro porque la cuenta está bloqueada, y la `UNIQUE` de la base queda como defensa final.
4. Si `currentLives - reservedLives < 1`, lanza `InsufficientLivesException`.
5. Inserta el hold `PENDING` con `quantity = 1`. No tiene vencimiento (#97).
6. `reservedLives += 1`. No toca `currentLives` ni el ledger.

No registra idempotencia: la reserva por HTTP es idempotente por `(accountId, challengeId)` (ver abajo).

### Reserva conjunta y rechazos

`ChallengeReservationServiceImpl.createChallengeReservation` corre en una sola transacción `READ COMMITTED` (PR #55; en `REPEATABLE READ` lo leído después del lock podía no ver lo confirmado mientras se esperaba):

1. Bloquea la cuenta con `lockByKey(studentId, courseId)`. Si no existe, `AccountNotFoundException`.
2. Si ya existe un hold para `(accountId, challengeId)` (`findLifeHold`), es un reintento: si sigue `PENDING` devuelve la misma reserva sin volver a reservar ítems; si ya se resolvió, `LifeHoldInvalidStateException` y `CHALLENGE_ALREADY_RESOLVED`.
3. Con `lifeAtStake = true`, `createLifeHold` con la cuenta ya bloqueada. Con `false` no hay hold y `lifeHoldId` viaja `null` (#101).
4. `reserveApplicableItemsForChallenge(accountId, challengeId, contentType)` de Persona 5 reserva los ítems `EQUIPPED` que aplican al `contentType` (los de scope `NO_EXAMS` nunca aplican todavía). Sin hold, un reintento se reconoce por los ítems ya `RESERVED` para ese `challengeId`. Si uno no está disponible, `ItemNotAvailableException` revierte todo, también el hold.
6. Commit y respuesta `201`.

Cualquier rechazo revierte la transacción entera: no queda hold ni ítems reservados. No hay outbox ni `registerIfAbsent` para la reserva, porque Motor recibe el resultado en la respuesta HTTP.

**Consecuencia a tener en cuenta:** como la cuenta se valida antes que los ítems, si la cuenta está inactiva o sin vidas **y además** hay ítems inválidos, el motivo informado es el de la cuenta, no `ITEM_NOT_AVAILABLE`.

### Sin vencimiento por tiempo

Desde la [#97](https://github.com/2026-P4-BE/tpi-accounting/issues/97) un life hold no vence: Motor quitó el TTL del inicio de desafío porque la corrección puede tardar desde un segundo hasta varias horas. Un hold `PENDING` solo sale de ese estado por:

- `CHALLENGE_COMPLETED` de Motor: `resolveLifeHold` lo resuelve (`CHALLENGE_APPROVED`, `SHIELD_APPLIED` o, con `CHALLENGE_FAILED`, `COMMITTED`).
- `CHALLENGE_ABORTED` de Motor, con cualquier `closure_reason` (`CANCELLED`, `EXPIRED`, `ABANDONED`): `releaseForChallengeCancellation` lo libera con `CHALLENGE_ABORTED`.
- La baja de la cuenta: `LifeHoldDeactivationAdapter` lo libera con `ACCOUNT_DEACTIVATED`.

No hay TTL propio de Accounting como red de seguridad (`CLAUDE.md`). Se eliminaron `LifeHoldExpirationScheduler`, `LifeHoldExpirationRun`, `expireLifeHold`, `findExpiredPendingIds` y `findAccountIdById`, el evento `LIFE_HOLD_EXPIRED` con su payload, `LifeHoldExpiredException`, el motivo `TTL_EXPIRED` y las propiedades `app.lifeholds.expiration-delay` y `app.lifeholds.expiration-batch-size`.

La migración `V20261007115809__life_holds_without_expiration.sql` sacó `expires_at` y el índice `idx_life_holds_status_expires` de `life_holds` (y la columna de `life_holds_audit`), recreó los triggers de auditoría sin esa columna y dejó `release_reason` con `CHALLENGE_APPROVED`, `SHIELD_APPLIED`, `ACCOUNT_DEACTIVATED` y `CHALLENGE_ABORTED`. Las filas que tenían `TTL_EXPIRED` o `CHALLENGE_CANCELLED` pasaron a `CHALLENGE_ABORTED`, con el usuario de sistema como `last_updated_user`: primero se amplía el ENUM, después se actualizan las filas (el trigger viejo deja ese cambio en la auditoría), después las filas viejas de `life_holds_audit`, y recién al final se achica el ENUM.

**Riesgo asumido:** si Motor nunca cierra un intento, la vida y los ítems quedan reservados. El diseño depende de que Motor publique siempre `CHALLENGE_COMPLETED` o `CHALLENGE_ABORTED`.

## Decisiones locales tomadas

La tabla registra las decisiones de aquella entrega. La propuesta de la PR #437 modifica la unicidad y el reintento por generaciones, como se indica al comienzo de este documento.

| Tema | Decisión | Motivo |
|---|---|---|
| Unicidad de `life_holds` | `UNIQUE(account_id, challenge_id)` plano, ya en V6 | Decisión de equipo del 2026-09-22 (`CLAUDE.md`). Gana sobre el índice parcial del plan original |
| Firma de `resolveLifeHold` | `(eventId, accountId, challengeId, lifeResolution)` | Modelo del PR #13, hoy en `develop` (`accounting-modelo.md` 4.a.b.a y 4.b.b.c): Motor unificó todo en `CHALLENGE_COMPLETED`, incluida la recuperación de vida (`challenge_type = LIVES`), y no trae `lifeHoldId`. `persona-3-entrega-a.md` todavía menciona `RECOVERY_CHALLENGE_APPROVED` (ver Pendientes, punto 12) |
| `LIFE_HOLD_NOT_FOUND` contra `LIFE_HOLD_INVALID_STATE` | No existe ningún hold: NotFound. Existe pero es terminal: InvalidState | Hace falta distinguir la liquidación tardía |
| Tópico de los eventos de `life_holds` | `accounting.events` | Único tópico propio desde contratos-kafka v3 (`AggregateTopicResolver`) |
| Integración con P1, P3, P5 y P8 | Clases reales, sin puertos propios ni adaptadores | Sus contratos ya estaban en `develop` cuando se programó |
| Reserva al iniciar el desafío | Endpoint HTTP síncrono, sin comando ni respuestas por outbox | Acuerdo con Motor del 2026-09-26 (PR #55): Motor necesita la respuesta para arrancar el intento |
| Segundo pedido de reserva para el mismo `(cuenta, desafío)` | Si el hold sigue `PENDING`, misma respuesta `201`; si ya se resolvió, `CHALLENGE_ALREADY_RESOLVED` | Un `challengeId` no se reprocesa (decisión 2026-09-22) |
| Ítems al anular el intento | Persona 6 llama a `releaseReservedItemsForChallenge` de Persona 5 en la misma transacción | Si no, los ítems quedan `RESERVED` para siempre |
| `@Version` y `deleted_datetime` | No se agregan | `CLAUDE.md` deja `deleted_datetime` como opcional, solo para tablas cuyos registros se dan de baja lógica. Un hold nunca se da de baja: transiciona a un estado terminal (`COMMITTED` o `RELEASED`) y queda. V6 tampoco los tiene, y el lock pesimista alcanza sin `@Version` |
| Feature flag | `app.lifeholds.enabled`, `matchIfMissing = false`, prendido en `application.properties` | Con el flag apagado el módulo no se registra; prendido, todos los colaboradores son reales |

## Pendientes para charlar con el equipo

Siguen abiertos:

| # | Con quién | Tema |
|---|---|---|
| 7 | Persona 8 y Motor | Confirmar nombre y payload de `LIFE_HOLD_RELEASED` (publicado como `implemented` en el AsyncAPI) y avisar que `LIFE_HOLD_EXPIRED` desapareció y que `releaseReason` pasó de `CHALLENGE_CANCELLED` a `CHALLENGE_ABORTED` |
| 8 | Quien mantiene el modelo | `accounting-modelo.md` define `LIFE_HOLD_NOT_FOUND` como "no hay ningún `life_hold` `PENDING`", pero el código (y este documento) lo usa solo cuando no existe ningún hold; un hold terminal es `LIFE_HOLD_INVALID_STATE` |
| 10 | Equipo | Usuario de sistema para `created_user` / `last_updated_user` en los consumers (pendiente de `CLAUDE.md`). Hoy se usa `SystemActor.systemUserId()` |
| 12 | Persona 3 y Persona 7 | `persona-3-entrega-a.md` todavía menciona `RECOVERY_CHALLENGE_APPROVED`; el modelo actual liquida todo con `ChallengeResolutionService` |
| 13 | Motor | Confirmar los `reason` propuestos del endpoint de reserva: `CHALLENGE_ALREADY_RESOLVED` y `RESERVATION_IN_PROGRESS` |
| 14 | Motor | Reserva con `challengeType = LIVES` (recuperación de vida): **confirmado en el código de Motor (`develop` `03020b4`, 2026-10-09)**: no reserva en los intentos de recuperación (`AttemptResumption` los activa con ítems vacíos y sin hold). El request sigue recibiendo `challengeType`, pero Motor no lo usa para `LIVES` |
| 15 | Motor | Ítems con scope `NO_EXAMS`: nunca se reservan, porque el contrato de Motor no dice si un desafío es examen |

Cerrados desde la Entrega A:

| # | Tema | Cómo se cerró |
|---|---|---|
| 1 | Contratos de Persona 1 y Persona 8 | En `develop`; Persona 6 usa las clases reales |
| 2 | `reserveItemsForChallenge` y `releaseReservedItemsForChallenge` de Persona 5 | Expuestos en `InventoryItemService` con `accountId` primero |
| 3 | Firma Java del asiento de Persona 3 | `LivesLedgerWriteService.recordChallengeDeduct` |
| 4 | Firma de `resolveLifeHold` y mapeo de excepciones | Lo usa `ChallengeResolutionServiceImpl` y traduce por tipo a `LIQUIDATION_REJECTED` |
| 5 | Segundo pedido de reserva para un desafío con hold | Ver "Decisiones locales tomadas" |
| 6 | Entrada de la anulación | `CHALLENGE_ABORTED` de Motor (Persona 7, `resolveAbortedAttempt`); el motivo del hold se llama igual desde la #97 |
| 9 | `courseCohortId` contra `course_id` | La reserva arma `AccountKey(studentId, courseId)` y el hold guarda `key.courseCohortId()` como `course_id`: es el mismo valor |
| 11 | Orden de bloqueo en la reserva conjunta | La reserva por HTTP (PR #55) bloquea la cuenta antes que los ítems, y el modelo ya lo dice (`accounting-modelo.md` 4.b.b.b, paso 1) |
| 16 | `AccountCoinReservationsPort` de Persona 4 | `CoinHoldDeactivationAdapter` (PR #89): la baja real llega a `LifeHoldDeactivationAdapter` |
| 17 | Vencimiento por TTL de los life holds | Eliminado por la #97: un hold solo lo cierra un evento de Motor o la baja de la cuenta |

## Estado de las entregas

| Entrega | Contenido | PR |
|---|---|---|
| A | Contratos (este documento) | #17 |
| B | Entidad `LifeHoldEntity`, enums, repositorio y tests de persistencia | #19 |
| C | `createLifeHold` y la reserva al iniciar el desafío, por HTTP | #39, #55 |
| D | `resolveLifeHold` con el asiento real de Persona 3 | #43 |
| E | Liberación por baja y por cancelación, endpoint de salvaguarda y vencimiento por TTL (este último eliminado después por la #97) | #39, #40, #67 |
| F | Integración con los colaboradores reales, flag prendido y pruebas de espera y revalidación contra MySQL real | #55, #58, #67, #87 |
| G | Sin vencimiento por tiempo (#97): migración, dominio, evento y renombre del motivo | `feature/life-holds-remove-ttl` |

**Estado: integrada, sin huecos de código.** No hay dobles en `src/main` y cada colaborador es real: la cuenta y la baja (Persona 1, con los holds de monedas de Persona 4), el asiento (Persona 3), los ítems (Persona 5), la liquidación y la anulación (Persona 7) y el outbox (Persona 8). No falta código en la reserva con `challengeType = LIVES`: Motor no la invoca en los intentos de recuperación (punto 14). El resto de la tabla de pendientes son confirmaciones de contrato.
