# Persona 2 — Entrega A: contratos de monedas (ledger, crédito, débito, reversión)

Estado al 23/09/2026: **contratos publicados, sin implementación todavía.** Existe para desbloquear a Persona 4 (débito por confirmación de hold) y Persona 7 (crédito por liquidación de desafío) sin esperar el módulo completo de Persona 2.

**Actualización (24/09/2026):** implementadas y con tests pasando (unitarios + H2 real) las Entregas B (ledger y lectura), C (escrituras y crédito), D (API de historial), E completa (reversión + manejador desacoplado, detrás de puerto propio sin conectar al transporte real en ese momento; la entrada por `accounting.events` y la respuesta al outbox ya existen, ver la actualización del 2026-10-02 en §9) y F-parcial (conciliación: faltaba el scheduler, que ya existe: `CoinsReconciliationJob`, PR #53). Este documento se corrigió para reflejar las firmas y decisiones reales, no las propuestas originales — donde algo cambió respecto a lo publicado el 23/09 queda anotado explícitamente en vez de borrarlo.

**Estado del build (24/09/2026):** `./mvnw verify` corre completo y en verde — 119 tests, 0 violaciones de Checkstyle, 0 de PMD, en todo el repositorio (no solo en el módulo de monedas). Se corrigió en el camino un bug real que rompía el arranque de la aplicación completa: `CoinsHistoryController` era el único bean del módulo sin `@ConditionalOnProperty`, así que exigía `CoinsHistoryService` (sí condicionado a `app.coins.history.enabled`) y tumbaba el contexto entero — incluso pruebas sin relación con monedas (`ApplicationTests`, `PingControllerTest`). Ya está alineado con el resto del módulo.

**Actualización (26/09/2026) — integración con `develop`:** se mergeó `develop` en la rama dos veces (PR #18 de Persona 1, PR #21 de coin holds y PR #25 de inventario). `./mvnw verify` en verde con 606 tests en todo el repositorio. Efectos sobre este módulo:
- Seguridad: se eliminaron el `SecurityConfig` y el `GatewayIdentityFilter` propios de monedas; rige la seguridad común de Persona 1 (`configs.SecurityConfig`), que traduce `ALUMNO` → `STUDENT` y `PROFESOR` → `PROFESSOR`. Un pedido sin identidad válida ahora responde **401** (antes 403). La correlación de logs (`traceparent`/`X-Request-Id` en el MDC) pasó a `configs.TraceCorrelationFilter`.
- Errores: se eliminó `RestExceptionHandler`; `GlobalExceptionHandler` (Persona 1) mapea ahora `HistoryAccessDeniedException` (403), `InvalidHistoryQueryException` (400) y parámetros mal formados (400).
- Excepciones de cuenta: se usan las canónicas de Persona 1 (`exceptions.accounts`); se borraron las copias espejo.
- **Entrega G pendiente y ya desbloqueada:** las tres dependencias de §14 están en `develop`, pero los puertos de monedas todavía no tienen adaptador real y los flags `app.coins.*` siguen apagados. Queda para una PR aparte.

**Actualización (26/09/2026) — Entrega G, parte 1 (rama `feature/coins-integration`):** los puertos de monedas tienen adaptador real y el módulo está encendido.

| Puerto de monedas | Adaptador (`services.impl.coins`) | Implementación real |
|---|---|---|
| `CoinsAccountPort` / `CoinsAccountHandle` | `AccountAccessCoinsAccountAdapter` / `StudentAccountCoinsHandle` | `AccountAccessService` / `StudentAccount` (Persona 1) |
| `CoinsOutboxPort` | `OutboxEventCoinsOutboxAdapter` | `OutboxEventPort` (Persona 8) |
| `CoinsIdempotencyPort` | `ProcessedEventCoinsIdempotencyAdapter` | `ProcessedEventRepository` (Persona 8) |

- Los adaptadores solo delegan: lock pesimista, regla MANDATORY, excepciones canónicas de cuenta y resolución de tópico siguen siendo de sus dueños.
- `app.coins.writer.enabled`, `app.coins.history.enabled`, `app.coins.reconciliation.enabled` y `app.coins.reversal-handler.enabled` quedan en `true` en `application.properties`. El handler de reversión está cableado pero nadie lo invoca hasta que exista el listener de Kafka (§14).
- `CoinsAuditConstants` se eliminó: el usuario de sistema es `SystemActor.SYSTEM_USER_ID` de Persona 8 (mismo UUID provisorio, un solo lugar para cambiarlo).
- La identidad del historial sigue en `SecurityContextIdentityProvider` propio **a propósito**: el `AccountIdentityProvider` de Persona 1 solo existía con `app.accounts.queries-enabled=true` (hasta la #190; hoy se carga siempre), y el historial de monedas no debe depender de ese flag.
- Pruebas contra MySQL 8 real (Testcontainers), en `coins.integration`: adaptador de cuenta (commit/rollback, handle de lectura no escribible, MANDATORY), outbox (saldo + asiento + fila de outbox comparten commit y rollback; ruteo `COINS_LEDGER` y clave `studentId:courseId`), idempotencia (duplicado → 0, reversión aplicada una vez con respuesta guardada, rechazo `NOT_AUTHORIZED`) y aplicación completa con los cuatro flags (historial por headers de gateway: ALUMNO/ADMIN 200, PROFESOR 403, sin identidad 401; conciliación consistente). Smoke manual con el MySQL de `.compose` y perfil `dev`: 16 migraciones, `health` `UP`, logs con `[traceparent requestId]`. `./mvnw clean verify`: 664 tests en verde, Checkstyle y PMD en cero.
- **Falta de la Entrega G** (ver §14): prueba del pedido `COIN_LEDGER_REVERSAL_REQUESTED` y de sus respuestas contra un broker real (F1.2; el consumo ya está conectado, ver §9), integración con los llamadores de Personas 4 y 7, y la decisión sobre los cambios de la rama de Persona 7 en este módulo (`PROFESSOR` en `ActorRole` y `reverseChallengeCredit`). Esos cambios están **condicionados a la PR #30**, que sigue en discusión, y hoy no forman parte de `CLAUDE.md` (reversión de monedas solo por ADMIN; anulación de intento en Fase 2).
- **Actualización (27/09/2026):** la Entrega G está cerrada como "lista para integrar". Estado final y pendientes en §14 y §15.

## 1. Alcance de Persona 2

Dominio propio: ledger inmutable de `coins_ledgers`, crédito por desafío aprobado, registro de débitos ya ejecutados por holds, reversión administrativa, historial paginado, conciliación ledger↔saldo, eventos contables vía outbox de Persona 8.

No toca: `StudentAccount` ni su ciclo (Persona 1), `coin_holds` ni `reservedBalance` (Persona 4), vidas (Personas 3/6), inventario (Persona 5), outbox/idempotencia/Kafka (Persona 8), liquidación de desafíos (Persona 7).

## 2. Tipos de movimiento, signos y referencias

| movementType | Signo de `amount` | `sourceReferenceId` | Evento (eventType) |
|---|---|---|---|
| `CHALLENGE_CREDIT` | positivo | `challengeId` | `BALANCE_CREDITED` |
| `DIRECT_PURCHASE_DEBIT` | negativo | `orderId` | `BALANCE_DEBITED` |
| `AUCTION_WIN_DEBIT` | negativo | `orderId` | `BALANCE_DEBITED` |
| `COINS_REVERSAL` | exactamente `-original.amount` | copia el del original | `MOVEMENT_REVERSED` |

- `eventId` ≠ `sourceReferenceId`: el primero identifica el mensaje, el segundo el negocio.
- Asientos ordinarios: `reversionOfId`, `performedByActorId`, `performedByActorRole` en NULL (lo garantiza el CHECK de `V2`).
- El evento se elige por `movementType`, nunca por el signo: revertir un débito da `amount > 0` y aun así emite `MOVEMENT_REVERSED`.

## 3. Firmas publicadas

**Actualización (24/09/2026):** estas son las firmas reales, no las propuestas el 23/09. Cambios respecto a la versión original:
- `applyChallengeCredit` suma `eventId` como primer parámetro — cambio de contrato de Persona 7 (PR de actualización a `ATTEMPT_CORRECTED`, ver `docs/accounting-modelo.md`). No se usa para idempotencia (eso lo sigue haciendo el orquestador una sola vez); solo correlación en logs.
- `reverseTransaction` **no** recibe `eventId`: la idempotencia y la correlación de esa parte del flujo quedaron para el manejador desacoplado del transporte (§9), que todavía no existe. Lo que hoy existe es solo la lógica de negocio pura. `expectedAmount` es `BigDecimal` (magnitud), no `String`.
- `LedgerQueryService.getEntryForAccount` no se implementó: ningún colaborador lo necesitó todavía. Se agrega cuando aparezca un consumidor real, no antes.
- `BalanceReconciliationService` suma `reconcileCohort`, que no estaba en la propuesta original.
- El tipo de retorno real de los asientos es `CoinsLedgerEntryEntity` (`ar.edu.utn.frc.tup.p4.entity.coins`), no `LedgerEntry`.
- Se agrega `CoinReversalRequestHandler`, que no estaba en la propuesta original: el manejador desacoplado del comando de reversión (§9), ya implementado y testeado.

```java
// ar.edu.utn.frc.tup.p4.services.coins
public interface CoinsCreditService {
    CoinsLedgerEntryEntity applyChallengeCredit(String eventId, UUID accountId, String challengeId,
                                                BigDecimal coinsAwarded);
}

public interface LedgerWriteService {
    CoinsLedgerEntryEntity appendCreditEntry(UUID accountId, BigDecimal amount, String sourceReferenceId,
                                             String description);
    CoinsLedgerEntryEntity appendDebitEntry(UUID accountId, BigDecimal amountMagnitude, CoinDebitType type,
                                            String orderId, String description);
    CoinsLedgerEntryEntity recordEntry(LedgerEntryDraft draft);
}

public interface LedgerReversalService {
    // Lógica de negocio pura, sin eventId ni idempotencia — eso vive en CoinReversalRequestHandler (§9).
    // Exige una transacción ya abierta por el llamador (MANDATORY-style, igual que LedgerWriteService);
    // no abre ni comitea una propia.
    CoinsLedgerEntryEntity reverseTransaction(UUID ledgerEntryId, UUID actorId, ActorRole actorRole,
                                              String reason, BigDecimal expectedAmount);
}

public interface LedgerQueryService {
    Page<LedgerEntryView> getLedgerForAccount(UUID accountId, LedgerHistoryQuery query);
}

public interface BalanceReconciliationService {
    AccountReconciliationResult reconcileAccount(UUID accountId);
    CohortReconciliationReport reconcileCohort(String courseCohortId, int batchSize);
}

public interface CoinReversalRequestHandler {
    // Decoupled from transport: takes already-parsed command content, never reads JSON/Kafka itself.
    // Owns two transactions (attempt, and rejection if the attempt is refused): see section 9.
    // Call it WITHOUT a transaction open: it fails fast with IllegalTransactionStateException.
    // A request without ledgerEntryId is malformed (MalformedInboundEventException, DLT).
    void handle(CoinLedgerReversalRequest request);
}
```

`CoinDebitType`: solo `DIRECT_PURCHASE_DEBIT` | `AUCTION_WIN_DEBIT`.

## 4. Quién modifica el saldo

| Flujo | Modifica `totalBalance` | Registra en ledger | Transacción e idempotencia |
|---|---|---|---|
| Crédito por desafío | **Persona 2** (`applyChallengeCredit`, una sola suma) | Persona 2 (`recordEntry`) | Persona 7 |
| Débito por confirmación de hold | **Persona 4** (antes de llamarnos) | Persona 2 (`appendDebitEntry`) | Persona 4 |
| Reversión administrativa | **Persona 2** (una sola compensación) | Persona 2 (`recordEntry`) | Persona 2 (lógica) + infraestructura de Persona 8 (idempotencia, aún no conectada) |
| Conciliación | Nadie — solo lectura | No | Persona 2, transacción corta propia por cuenta, sin corrección |

Reglas duras:
- `appendDebitEntry` **nunca** descuenta saldo ni reservas: solo valida y asienta el saldo ya descontado.
- `reservedBalance` nunca lo escribe Persona 2. `reverseTransaction` solo lo **lee** (vía `CoinsAccountHandle.getReservedBalance()`, del contrato de Persona 1, nunca de `coin_holds`) para rechazar una reversión que dejaría las reservas descubiertas (ver §10.2). La conciliación de reservas sigue siendo del dueño de `reservedBalance` (Persona 4).
- Un solo evento de saldo por asiento, escrito por `recordEntry`. Persona 7 no emite otra copia de `BALANCE_CREDITED`.
- **Corrección (24/09/2026):** `reverseTransaction` **no** abre su propia transacción — se corrigió a mitad de la Entrega E. Primero se lo diseñó como dueño de su propia transacción (siguiendo literal el paso 1 del algoritmo de `accounting-modelo.md`), pero al componerlo dentro de `CoinReversalRequestHandler` (que necesitaba capturar un rechazo de negocio y seguir escribiendo su propia respuesta en la misma unidad de trabajo; desde el 2026-10-02 ya no es así: el rechazo revierte el intento y se contesta en una segunda transacción, ver §9) esa anotación propia marcaba la transacción del handler como rollback-only en el propio boundary de `reverseTransaction`, antes de que el `catch` del handler llegara a ejecutarse — commit final con `UnexpectedRollbackException`, aun habiendo capturado la excepción. Se resolvió sacando la anotación: `reverseTransaction` ahora exige una transacción activa del llamador (MANDATORY-style, igual que `LedgerWriteService`) y nunca abre la propia. Como efecto colateral se detectó y corrigió también un problema real de orden: el asiento ahora se inserta **antes** de actualizar `totalBalance` (al revés del orden que describe el modelo), para que una colisión de unicidad nunca deje el saldo modificado sin su asiento correspondiente, sin importar qué haga la transacción externa después.

## 5. Precondiciones por contrato

**`applyChallengeCredit`** (la llama Persona 7 dentro de su liquidación):
1. `coinsAwarded` magnitud > 0 con precisión decimal válida; si no → `InvalidChallengeCreditAmountException` (excepción propia, pública, tipada — Persona 7 la traduce a `LIQUIDATION_REJECTED` / `INVALID_COINS_AWARDED`; cualquier otro tipo de excepción se trata como fallo técnico y el mensaje se reintenta).
2. Cuenta bloqueada vía `CoinsAccountPort` (espejo local de `AccountAccessService` de Persona 1, swap pendiente); cuenta inexistente → `AccountNotFoundException` de Persona 1 (sin envolver); inactiva → `AccountInactiveException` de Persona 1 (sin envolver).
3. `setTotalBalance(saldoActual + coinsAwarded)` exactamente una vez, y `appendCreditEntry` con `sourceReferenceId = challengeId`.
4. No calcula recompensa, no consulta PAR-03, no acredita por recuperación de vidas ni por racha/misión.
5. Nunca bloquea el crédito por deuda previa: si `totalBalance` ya es negativo por una reversión, el crédito lo suma igual (política de §10.1, satisfecha por no tener ninguna validación de signo sobre el saldo resultante).

**`appendDebitEntry`** (la llama Persona 4 tras descontar saldo y reservas, misma transacción, cuenta ya bloqueada):
1. Magnitud > 0; tipo ∈ {`DIRECT_PURCHASE_DEBIT`, `AUCTION_WIN_DEBIT`}.
2. Lee `totalBalance` ya actualizado; si quedó negativo → excepción propia `NegativeBalanceDebitException` (distinta de fallo técnico; Persona 4 aplica su política). No ajusta saldo.
3. Asiento: `amount = -magnitud`, `balanceAfter = totalBalance` leído, `sourceReferenceId = orderId`.
4. Si falla el insert o el outbox, la excepción revierte la confirmación completa de Persona 4.

**`reverseTransaction`** (lógica de negocio pura; la invoca `CoinReversalRequestHandler`, al que llega el pedido `COIN_LEDGER_REVERSAL_REQUESTED` por `accounting.events` — ver §9):
1. Solo ADMIN (`actorRole == ActorRole.ADMIN`, `actorId` no nulo) → si no, `UnauthorizedReversalActorException`.
2. Original existe (`LedgerEntryNotFoundException` si no) y no es en sí una reversión (`ReversalOfReversalNotAllowedException` — **decidido y ya implementado**, no queda como pendiente).
3. Cuenta del original bloqueada y activa — inactiva → `AccountInactiveException` (**decidido**: se rechaza igual que el crédito, no se reactiva ni se infiere permiso por ser ADMIN).
4. No tiene ya una reversión (`DuplicateReversalException`, verificado por una consulta con lock y respaldado por `UNIQUE(reversion_of_id)`). **Corrección (26/09/2026):** una colisión de concurrencia que pasa el chequeo previo **no** se traduce a `DuplicateReversalException`: el repositorio la convierte en `DataIntegrityViolationException` (nunca SQL crudo), que el manejador trata como fallo técnico — rollback completo, incluido `registerIfAbsent` — y la reentrega la rechaza limpia como `ALREADY_REVERSED` desde el chequeo previo. Cubierto por `CoinReversalRequestHandlerIntegrationTest`.
5. Motivo no vacío y de hasta 100 caracteres, el largo de la columna `description` (`InvalidReversalReasonException` en los dos casos, que sale como `INVALID_REASON`). Se valida antes de escribir; si no, el límite saltaría dentro de `recordEntry` como un fallo técnico y el pedido no se contestaría.
6. `expectedAmount`, si viene, se interpreta como **magnitud** (siempre positivo) y se compara contra `original.amount.abs()` — **decidido**: no contra el valor con signo (`ExpectedAmountMismatchException` en discrepancia).
7. Compensación = `-original.amount` **siempre desde el asiento persistido**; `expectedAmount` nunca se usa para calcularla.
7 bis. Si `totalBalance + compensación < reservedBalance` → `ReversalBlockedByPendingHoldsException`, antes de escribir nada (ver §10.2). Con `reservedBalance = 0` el saldo resultante puede ser negativo.
8. **`recordEntry` primero** (orden invertido respecto al modelo, ver nota de la corrección del 24/09 en §4): inserta el asiento con el `balanceAfter` ya calculado; recién si el insert tuvo éxito aplica `totalBalance += compensatingAmount` sobre la cuenta bloqueada. No valida el signo del saldo resultante.
9. Devuelve el asiento compensatorio, nunca modifica el original.

**`reconcileAccount` / `reconcileCohort`** (lectura, nunca corrige):
1. `reconcileAccount` bloquea la cuenta primero (fuerza a que cualquier escritor en vuelo termine y comitee) y recién después suma el ledger, dentro de la misma transacción corta — así el observado y el reconstruido salen de un único punto consistente.
2. `reconcileCohort` pagina cuentas por cohorte (nunca mezcla cohortes) y llama a `reconcileAccount` una vez por cuenta, en su propia transacción corta cada vez — nunca mantiene un lock global sobre el lote.
3. Un fallo verificando una cuenta se registra y no interrumpe el resto del lote.
4. Nunca corrige: solo devuelve diagnóstico (`observedBalance`, `reconstructedBalance`, `difference`).

**`CoinReversalRequestHandler.handle`** (único punto que hoy invoca `reverseTransaction`; dueño real de las transacciones). *Actualizado el 2026-10-02 (F0.1): ahora son dos transacciones y la respuesta sale al outbox, ver §9.*
1. **Intento** (una transacción): `registerIfAbsent(eventId, "COIN_LEDGER_REVERSAL_REQUESTED", producer)` vía `CoinsIdempotencyPort`. Si devuelve 0 (reentrega), no vuelve a ejecutar nada: reenvía la respuesta ya guardada con el mismo `eventId` (`CoinsOutboxPort.resend`).
2. Si es la primera vez: parsea `actorRole` (string crudo) contra `ActorRole`; si no matchea (solo existe `ADMIN`), rechaza como `NOT_AUTHORIZED` sin invocar `reverseTransaction`.
3. Invoca `reversalService.reverseTransaction(...)`. Éxito → escribe `COIN_LEDGER_REVERSAL_COMPLETED` en el outbox y guarda esa misma respuesta con `saveResultPayload`, en la misma transacción que el asiento. Excepción de negocio conocida (las 8 de §9, mapeadas 1 a 1) → el intento **se revierte entero** (saldo, asiento e idempotencia) y se contesta en el paso 4.
4. **Rechazo** (segunda transacción, independiente): vuelve a registrar el pedido, escribe `COIN_LEDGER_REVERSAL_REJECTED` en el outbox y lo guarda como respuesta; si otra entrega ya lo resolvió, reenvía la respuesta guardada en su lugar.
5. Excepción **no** mapeada (fallo técnico real) → se propaga sin contestar, el intento hace rollback (incluido el `registerIfAbsent`), y una reentrega futura vuelve a intentar el procesamiento completo.

## 6. Modelo `coins_ledgers`

Ya migrado en `V2__create_coins_ledgers.sql`. Reglas de aplicación:
- PK `id CHAR(36)` propio; FK `account_id` y `reversion_of_id` con RESTRICT (ambas ya en V2).
- `UNIQUE(reversion_of_id)` → un original, una compensación, también bajo concurrencia.
- `amount`/`balance_after` DECIMAL(12,2), BigDecimal en Java. Cero prohibido en movimientos ordinarios (validación de aplicación). Sin CHECK `balance_after >= 0` (la deuda por reversión es un estado válido).
- Sin UNIQUE global sobre `source_reference_id`: original y reversión lo comparten.
- Repositorio público del módulo: solo inserción y consulta. Sin update, sin delete, sin `save()` que pueda hacer merge. `is_active` siempre 1; `deleted_datetime` siempre NULL.
- Orden de historial: `created_datetime DESC, id DESC` (desempate estable) — índice `idx_coins_ledgers_account_created` reemplazado en `V11` para cubrir `id` como prefijo compuesto; `V2` no se tocó.

## 7. Eventos de salida

`recordEntry` → valida invariantes → inserta → resuelve `eventType` → construye payload → `OutboxEventPort.append(OutboxMessage)` (Persona 8), **misma transacción**. Nunca publicación directa a broker, nunca segundo repositorio de outbox.

`OutboxMessage`: `aggregateType = COINS_LEDGER` (constante de `AggregateTopicResolver` de Persona 8, que lo rutea a `accounting.ledger.events`; hasta el 25/09/2026 se usaba `"ledger"`, que ese resolvedor rechaza con `UnroutableEventException`), `partitionKey` = `studentId:courseId`. Payload (JSON): `accountId`, `studentId`, `courseId`, `ledgerEntryId`, `amount`, `totalBalance`, `movementType`, `sourceReferenceId`, `description`, `createdDatetime`. Campos extra de reversión: pendientes de acuerdo con el consumidor.

**Corrección (26/09/2026):** los nombres JSON se alinearon con `accounting-modelo.md` (evento `BALANCE_CREDITED` que escucha Notificaciones) y con lo que ya hace Inventario: `courseCohortId` se publica como `courseId` y `balanceAfter` como `totalBalance`, vía `@JsonProperty` en `CoinLedgerEventPayload`. Los nombres Java no cambiaron.

**Nota (26/09/2026):** `OutboxEventPort`/`OutboxMessage` de Persona 8 ya están en `develop` con exactamente la forma de `CoinsOutboxPort`/`CoinsOutboxMessage`; el swap es parte de la Entrega G.

## 8. Historial (los dos endpoints)

| Ruta (`${app.api.private-path}`) | Acceso |
|---|---|
| `GET /courses/{courseId}/accounts/me/coins-movements` | STUDENT sobre su propia cuenta (identidad del contexto, nunca de la URL) |
| `GET /courses/{courseId}/accounts/{studentId}/coins-movements` | ADMIN |

Sin PROFESOR. Parámetros `page`, `size` (default 20, máx 100), `from` (inclusivo), `to` (exclusivo), ISO-8601 con zona. Cuenta inexistente → página vacía (no 404; ese es el endpoint de estado de Persona 1). **Cambió el 2026-10-28:** ahora es 404 (`ACCOUNTING_ACCOUNT_PROVISIONING` en `/me`, `ACCOUNTING_ACCOUNT_NOT_FOUND` en la de ADMIN), ver `endpoints.md`, "Alumno sin cuenta". Fallo de base ≠ página vacía. `reversedByEntryId` por `LEFT JOIN` sobre el propio ledger, no consulta por fila.

**Implementado (24/09/2026):** `CoinsHistoryController`, `CoinsHistoryServiceImpl`, `LedgerQueryServiceImpl`, con tests unitarios, `@WebMvcTest` y H2 real. Identidad resuelta por el `GatewayIdentityFilter` común de Persona 1 + `SecurityContextIdentityProvider` de monedas a partir de los headers de gateway (`X-Principal-Type`, `X-User-Id`, `X-User-Roles`). **Actualización (26/09/2026):** el filtro espejo propio se eliminó al integrar `develop`; la ruta `/me` exige `hasRole('STUDENT')` (el filtro común traduce `ALUMNO`). ~~Pendiente para la Entrega G: reemplazar `SecurityContextIdentityProvider` por el `AccountIdentityProvider` de Persona 1.~~ **Decidido (26/09/2026):** no se reemplaza, porque el de Persona 1 depende de `app.accounts.queries-enabled`. Con `app.coins.history.enabled=true` los endpoints ya están registrados en la aplicación real.

## 9. Respuesta a BackOffice — propuesta, NO contrato cerrado

| Resultado | eventType propuesto | Contenido |
|---|---|---|
| Aplicada | `COIN_LEDGER_REVERSAL_COMPLETED` | `correlationId`, `ledgerEntryId`, `reversalEntryId`, `studentId`, `courseId`, `amount` con signo, `totalBalance` |
| Rechazada | `COIN_LEDGER_REVERSAL_REJECTED` | `correlationId`, `ledgerEntryId`, `reason`, `message` |

Motivos: `LEDGER_ENTRY_NOT_FOUND`, `ALREADY_REVERSED`, `REVERSAL_OF_REVERSAL_NOT_ALLOWED`, `INVALID_REASON`, `EXPECTED_AMOUNT_MISMATCH`, `NOT_AUTHORIZED`, `ACCOUNT_STATE_NOT_ALLOWED`, `REVERSAL_BLOCKED_BY_PENDING_HOLDS`.

Se implementó **detrás de puerto propio con tests** (24/09/2026); desde el 2026-10-02 el pedido entra por `accounting.events` (`CoinReversalInboundHandler`) y la respuesta sale al outbox, con los nombres todavía por confirmar con BackOffice y Tema 11. `MOVEMENT_REVERSED` sigue saliendo igual desde `recordEntry`; la respuesta no lo reemplaza.

**Estado (24/09/2026, superado en lo de la transacción única y la publicación por la actualización del 2026-10-02 de más abajo): implementado detrás del puerto propio, todavía sin conectar a ningún transporte real. La entrada por Kafka y la respuesta al outbox sí existen desde la actualización del 2026-10-02.** `CoinReversalRequestHandler`/`CoinReversalRequestHandlerImpl` reciben `CoinLedgerReversalRequest` (contenido ya parseado: `eventId`, `producer`, `ledgerEntryId`, `expectedAmount`, `description`, `actorId`, `actorRole` crudo) — nunca leen JSON ni un header de Kafka. Registran idempotencia vía `CoinsIdempotencyPort` (espejo propio de `ProcessedEventRepository` de Persona 8: `registerIfAbsent`, `saveResultPayload`, `findResultPayload` — mismos nombres y firma que su contrato real, visible en su rama abierta), invocan `reverseTransaction` y guardan `CoinLedgerReversalCompletedNotice` o `CoinLedgerReversalRejectedNotice` serializado, en una única transacción (superado el 2026-10-02: ahora son dos, ver la actualización de abajo). El handler no tiene `@KafkaListener` propio: el pedido llega por `CoinReversalInboundHandler` y el despacho común, y la respuesta sale al outbox desde el 2026-10-02 (ver la actualización de abajo). Motivos de rechazo cubiertos: los 8 de la tabla de arriba, uno a uno desde las excepciones de `reverseTransaction` (`REVERSAL_BLOCKED_BY_PENDING_HOLDS` desde `ReversalBlockedByPendingHoldsException`, ver §10.2).

**Actualización (2026-10-02, F0.1 del sprint 2): la respuesta ya sale al outbox.** `CoinReversalRequestHandlerImpl` siempre contesta el pedido: `COIN_LEDGER_REVERSAL_COMPLETED` o `COIN_LEDGER_REVERSAL_REJECTED`, con `correlationId` = `eventId` del pedido, en `accounting.events` (aggregate `COINS_LEDGER` con el id de la cuenta, key `studentId:courseId`; si el asiento no existe, ambos son el id del asiento). Sigue el patrón de `HoldCommandProcessor`, con dos transacciones independientes:

1. **Intento:** `registerIfAbsent`, la reversión, la respuesta en el outbox y `saveResultPayload`, todo junto. Un rechazo de negocio revierte esta transacción entera (saldo, asiento e idempotencia).
2. **Rechazo:** en una transacción nueva se vuelve a registrar el pedido y se escribe `COIN_LEDGER_REVERSAL_REJECTED`, con su respuesta guardada. Si otro consumidor ya lo resolvió mientras tanto, se reenvía la respuesta guardada en vez de escribir otra.
3. Cualquier otra excepción es un fallo técnico: se propaga, el transporte reintenta y no se contesta nada.

El `result_payload` guarda la respuesta tal como salió (`StoredCoinReversalReply`, con su `eventId`). Un pedido repetido no vuelve a ejecutar la reversión: reenvía esa misma respuesta con `OutboxEventPort.resend` (mismo `eventId`; el receptor deduplica). Un pedido anterior a este cambio, cuya respuesta guardada tiene el formato viejo, no se reenvía y se deja una línea WARN. Una respuesta guardada con el formato nuevo pero incompleta (falta alguno de sus campos) es un fallo técnico con un mensaje claro, no un reenvío roto.

El payload de la aplicada usa `courseId` (antes `courseCohortId`), como el resto de los eventos. La auditoría (`accounting.audit`) registra cada reversión aplicada o rechazada con actor, asiento y motivo codificado; la descripción libre del pedido **no** se loguea, porque puede traer datos personales. Los nombres siguen siendo una propuesta hasta que los confirmen BackOffice y Tema 11.

**Actualización (2026-10-04, revisión de la PR #81).**
- **Cuándo no se contesta.** "Se contesta siempre" tiene dos excepciones, y en las dos no sale ninguna respuesta: un pedido malformado (sin `ledgerEntryId`, o con un campo que no se puede leer) va directo al DLT sin reintentos, y un fallo técnico se reintenta 3 veces y termina en el DLT.
- **Sin transacción afuera.** `CoinReversalRequestHandlerImpl.handle` abre sus dos transacciones, así que falla de inmediato con `IllegalTransactionStateException`, antes de escribir nada, si lo llaman con una transacción abierta. Dentro de una, el rechazo se uniría a una transacción ya marcada para rollback y el pedido no se contestaría nunca. Las plantillas conservan la propagación por defecto a propósito: `PROPAGATION_NEVER` ejecutaría sin ninguna transacción y `REQUIRES_NEW` quedaría esperando los locks de la externa suspendida.
- **Dónde va la respuesta.** El `aggregateId` es el id de la **cuenta**, como el resto de las filas `COINS_LEDGER`; la key es `studentId:courseId`. Si el asiento no existe no hay cuenta, y las dos son el id del asiento. El intento resuelve ese destino una sola vez y la `CoinReversalRejectedException` lo lleva, así que el rechazo no vuelve a leer el asiento ni la cuenta.
- **Texto del rechazo.** El `message` de `COIN_LEDGER_REVERSAL_REJECTED` es un texto fijo por motivo (en `CoinLedgerReversalRejectionReason`), sin ids, montos ni nada copiado del pedido. El detalle de la excepción queda solo como causa interna. Informativo: el dato para decidir es el `reason`.
- **Motivo libre.** La descripción de una reversión queda en el asiento, que es la pista de auditoría. No se loguea ni se publica: `MOVEMENT_REVERSED` sale con `description` nula. Se valida que sea no vacía y de hasta 100 caracteres (§5).
- **Auditoría.** La línea del rechazo se escribe después del commit y solo si la respuesta se guardó; si el commit falla, o si otra entrega ya lo había resuelto, no se loguea.
- **Estado en el contrato.** El pedido y las respuestas figuran `handler-only` en el AsyncAPI, no `implemented`: no hay prueba contra un broker (F1.2).
- **Pedidos de antes del cambio.** Su respuesta guardada tiene el formato viejo, no se reenvía y deja un WARN. La decisión de producto con BackOffice sigue pendiente.

## 10. Decisiones — actualizado con lo resuelto en esta sesión (24/09/2026)

1. **Deuda y crédito posterior** — **resuelto implícitamente**: `applyChallengeCredit` nunca valida el signo del saldo resultante, así que un crédito sobre una cuenta en deuda simplemente suma (`-80 + 30 = -50`), sin caso especial. No hace falta código adicional: es la ausencia de una validación, no una regla nueva.
2. **Reversión con reservas pendientes** — **cambiado el 24/09/2026 por acuerdo con Persona 4** (objeción de Cáceres en el PR #14, propuesta de su plan §17 bis; CLAUDE.md actualizado). Antes se permitía que `totalBalance` quedara por debajo de `reservedBalance` como excepción provisoria. Ahora `reverseTransaction`, con la cuenta ya bloqueada, compara el saldo resultante contra `reservedBalance` (leído del handle de Persona 1, nunca de `coin_holds`). Si queda por debajo, rechaza con `ReversalBlockedByPendingHoldsException` → `REVERSAL_BLOCKED_BY_PENDING_HOLDS`, sin escribir asiento, sin tocar saldo ni holds. Sin reservas pendientes, o si el resultado las sigue cubriendo, la reversión sigue igual, incluso dejando el saldo negativo.
3. **`expectedAmount`** — **resuelto**: magnitud (valor absoluto), comparado contra `original.amount.abs()`. Implementado y testeado (`ExpectedAmountMismatchException`).
4. **Reversión de reversión** — **resuelto e implementado**: rechazo explícito, `ReversalOfReversalNotAllowedException`.
5. **Cuenta inactiva/archivada + reversión** — **resuelto**: se rechaza (`AccountInactiveException`), mismo criterio que el crédito. No se reactiva la cuenta ni se infiere permiso por ser ADMIN.
6. **Canal de respuesta a BackOffice** — la respuesta sale al outbox y se publica en `accounting.events` desde el 2026-10-02 (§9); los nombres `COIN_LEDGER_REVERSAL_COMPLETED`/`REJECTED` y la forma del payload siguen por confirmar con BackOffice y Tema 11.
7. **Crédito "ya consumido"** — sigue sin evidencia contable en el esquema; no se inventa FIFO ni tabla de asignación de gastos.
8. **Scheduler de conciliación — resuelto por la PR #53 (G12-HU04a, 27/09/2026).** `CoinsReconciliationJob` recorre todas las cuentas de todas las cohortes con `AccountAccessService.findAccountIds` de Persona 1 (keyset, sin necesitar la lista de cohortes), en una transacción corta por cuenta y en READ COMMITTED, y solo diagnostica. El ADMIN tiene además el reporte por cohorte en `GET ${app.api.private-path}/courses/{courseId}/coins-reconciliation`. Queda pendiente solo prender `app.coins.reconciliation.job-enabled` en cada entorno. *Antecedente (24/09/2026), ya superado:* Se revisó el contrato real de Persona 1 (`StudentAccountRepository.findAccountIds(cohortId, afterId, limit)`, rama `account-contracts`): también está scoped por cohorte, igual que el `CoinsAccountPort` propio. **Ningún lugar del sistema expone un descubrimiento global de cohortes.** No es un pendiente temporal de "esperar a que Persona 1 publique algo": la conciliación por cohorte va a necesitar siempre un disparador externo (endpoint ADMIN que reciba `courseCohortId`, o un evento de Cursos avisando alta/archivado de cohorte). Pendiente de decidir con el equipo/profesor, no con otra persona del backend.
9. **Reversión de vidas + `ATTEMPT_CANCELED`** — Fase 2, explícitamente fuera de esta entrega (ver `CLAUDE.md`, sección Pendientes, actualización del 23/09/2026 de Persona 7). Cuando se implemente, la reversión de monedas por este evento automático vive en `ChallengeResolutionService` (Persona 7), no acá — pero sigue siendo `COINS_REVERSAL` de este módulo, así que hay que revisar esta entrega cuando llegue.

## 11. Excepciones del módulo

| Excepción | Cuándo | Dueño |
|---|---|---|
| `InvalidChallengeCreditAmountException` | `coinsAwarded <= 0` | Persona 2 — **comunicada a Persona 7** |
| `InvalidLedgerAmountException` | monto/balance pierde precisión, fuera de rango, o cero en un movimiento ordinario | Persona 2 |
| `NegativeBalanceDebitException` | débito ordinario dejaría saldo negativo | Persona 2 — la maneja Persona 4 |
| `AccountNotFoundException` | cuenta inexistente | Persona 1 (reutilizada, sin envolver) |
| `AccountInactiveException` | cuenta inactiva en crédito o en reversión | Persona 1 (reutilizada, sin envolver) |
| `LedgerEntryNotFoundException` | reversión sobre asiento inexistente | Persona 2 |
| `DuplicateReversalException` | original ya revertido (chequeo previo o colisión real de `UNIQUE(reversion_of_id)`) | Persona 2 |
| `InvalidReversalReasonException` | motivo vacío | Persona 2 |
| `ReversalOfReversalNotAllowedException` | el original de la reversión es en sí un `COINS_REVERSAL` | Persona 2 |
| `UnauthorizedReversalActorException` | actor no ADMIN, o sin `actorId` | Persona 2 |
| `ExpectedAmountMismatchException` | `expectedAmount` no coincide con la magnitud del original | Persona 2 |
| `ReversalBlockedByPendingHoldsException` | la reversión dejaría `totalBalance` por debajo de `reservedBalance` | Persona 2 (política acordada con Persona 4) |
| `HistoryAccessDeniedException` | sin identidad verificada del gateway al consultar historial | Persona 2 |
| `InvalidHistoryQueryException` | página/tamaño/rango de fechas inválido | Persona 2 |

Ninguna envuelve a las de Persona 1. Ninguna convierte errores genéricos en "saldo insuficiente".

**Corrección (24/09/2026):** no existe `TransactionRequiredException` como clase propia — un escritor invocado sin transacción activa falla con `IllegalStateException` desde `JpaCoinsLedgerRepository.requireWriteTransaction()`. Es un guard interno del repositorio, no una excepción pública tipada; no se le asignó un tipo dedicado porque ningún colaborador necesita distinguirla de otro `IllegalStateException`.

## 12. Qué NO hace Persona 2

- No crea cuentas, no modifica `reservedBalance`, no toca holds ni inventario ni vidas.
- No tiene consumidor propio de liquidación de desafíos (eso es Persona 7 llamando a `applyChallengeCredit` dentro de `ChallengeResolutionService`).
- No publica a Kafka directamente (lo hace el relay) y, por fuera de `recordEntry`, solo escribe en el outbox la respuesta a un pedido de reversión (`COIN_LEDGER_REVERSAL_COMPLETED`/`REJECTED`) y su reenvío (§9).
- No corrige saldos en conciliación: solo emite diagnóstico.
- No expone POST de crédito, débito directo ni reversión por HTTP.
- No tiene `@KafkaListener` propio: el manejador de `COIN_LEDGER_REVERSAL_REQUESTED` lo conecta `CoinReversalInboundHandler` a través del despacho común (§9), sin prueba contra un broker real todavía (F1.2). El scheduler de conciliación sí existe desde la PR #53 (ver §10.8).

## 13. Cómo ejecutar las pruebas propias

Parado en `tpi-accounting/`:

```
./mvnw test -Dtest='ar.edu.utn.frc.tup.p4.coins.**'
```

**Actualización (26/09/2026):** desde la Entrega G, el paquete `coins.integration` corre contra un MySQL 8 real con Testcontainers, así que ese subconjunto **necesita Docker corriendo**. El resto (unitarias y H2) sigue sin necesitar Docker ni MySQL. Para correr solo lo que no usa Docker: `./mvnw test -Dtest='ar.edu.utn.frc.tup.p4.coins.**,!ar.edu.utn.frc.tup.p4.coins.integration.**'`.

Corre las suites unitarias (mocks, sin Spring) y las de integración (contexto Spring reducido de `testconfig.CoinsWriteIntegrationConfiguration`/`CoinsPersistenceConfiguration`, que viven fuera del paquete escaneado a propósito para no aparecer en el contexto real de la aplicación). Para correr el módulo completo del repositorio, incluida la aplicación completa:

```
./mvnw verify
```

`verify` además corre Checkstyle y PMD (`.code_quality/pmd_rules.xml`) sobre todo el árbol, no solo sobre monedas — un archivo ajeno con violaciones rompe el build igual. Ambos gates están en cero hoy (24/09/2026) en todo el repositorio.

## 14. Dependencias reales pendientes

| Dependencia | De quién | Qué falta | Bloquea |
|---|---|---|---|
| `AccountAccessService` real (o equivalente) | Persona 1 | **Resuelto (26/09/2026):** `AccountAccessCoinsAccountAdapter` | — |
| `OutboxEventPort`/`OutboxMessage` reales | Persona 8 | **Resuelto (26/09/2026):** `OutboxEventCoinsOutboxAdapter`. **Actualización (27/09/2026):** el relay ya está en `develop` (PR #11 mergeada) | — |
| `ProcessedEventRepository` real | Persona 8 | **Resuelto (26/09/2026):** `ProcessedEventCoinsIdempotencyAdapter` | — |
| Kafka en `develop` (`spring-kafka`, relay, reenvío de respuestas) | Persona 8 | **Resuelto (27/09/2026):** PR #11 mergeada. El listener de `COIN_LEDGER_REVERSAL_REQUESTED` ya es posible técnicamente; lo que falta es el tópico de BackOffice (fila de abajo) | — |
| Llamador de `appendDebitEntry` | Persona 4 | **Resuelto (27/09/2026):** PR #31 mergeada a `develop` e integrada en esta rama. `HoldTransactionServiceImpl` llama a `appendDebitEntry`; `HoldCommandsMySqlIntegrationTest` lo prueba de punta a punta contra MySQL 8 con el `LedgerWriteServiceImpl` real | — |
| Llamador de `applyChallengeCredit` y de `reverseChallengeCredit` | Persona 7 | PR #30 abierta y en discusión (según su último commit, `CHALLENGE_ABORTED` ya no revierte ledger). Todo lo de `reverseChallengeCredit` queda **condicionado a la PR #30**. Persona 2 dio OK condicionado (27/09/2026): tests propios de `reverseChallengeCredit` y de su query, y un texto único de `CLAUDE.md` para la anulación. Condición: que la PR #30 se mergee a `develop`; recién ahí se prueba el crédito de punta a punta con el llamador real | Crédito de punta a punta con el llamador real |
| Nombres y forma de `COIN_LEDGER_REVERSAL_COMPLETED`/`REJECTED` (§9) | BackOffice y Tema 11 | Confirmar los nombres y el payload; la respuesta ya sale al outbox (2026-10-02, F0.1) | Pasar el AsyncAPI de `handler-only` a `implemented` cuando haya prueba contra un broker (F1.2) |
| Descubrimiento de cohortes para conciliación | — | **Resuelto por la PR #53 (G12-HU04a):** `CoinsReconciliationJob` recorre todas las cuentas con `AccountAccessService.findAccountIds` de Persona 1, más el reporte ADMIN por cohorte (ver §10.8). Único pendiente: prender `app.coins.reconciliation.job-enabled` en cada entorno | Ninguna |
| Reversión de vidas + `CHALLENGE_ABORTED` (antes `ATTEMPT_CANCELED`) | Persona 7 (`ChallengeResolutionService`) + Personas 3/6 (`LifeReversalService`) | Fase 2, explícitamente fuera de esta entrega (ver §10.9 y `CLAUDE.md`). **Condicionado a la PR #30:** el acuerdo Persona 2 + Persona 7 del 26/09 (`PROFESSOR` en `ActorRole`, `reverseChallengeCredit`, vía apagada detrás de un flag) vive solo en esa PR, que sigue en discusión: su último commit plantea que `CHALLENGE_ABORTED` no revierte ledger. Nada de eso está en `develop` ni en `CLAUDE.md` | Reversión automática de monedas por anulación |
| Valor final del usuario de sistema | Equipo (pendiente común, `CLAUDE.md`) | Monedas usa `SystemActor.SYSTEM_USER_ID` de Persona 8 (`00000000-0000-0000-0000-000000000000`, provisorio). Si cambia, se cambia en un solo lugar y monedas lo toma sin tocar código propio | Nada funcional: solo el valor que queda en `created_user`/`last_updated_user` |

## 15. Informe de la Entrega G — cierre (27/09/2026)

Responde el §26 del plan de Persona 2. **La Entrega G está cerrada** en el estado **"lista para integrar"**, no "completamente integrada" (ver punto 10).

**Cambio de criterio (27/09/2026):** el 26/09 se había decidido no cerrar G hasta que se resolvieran los PR #30 y #31. El plan pide integrar las implementaciones reales *ya disponibles*, no esperar las que siguen abiertas. La PR #31 (débito) ya está mergeada e integrada. La PR #30 (crédito y anulación) sigue abierta y pasa a ser una dependencia pendiente del §14, con responsable y condición, igual que el resto de lo que depende de otros.

**1. Qué se implementó dentro de Persona 2.** Ledger inmutable de monedas (`recordEntry`, `appendCreditEntry`, `appendDebitEntry`), crédito por desafío (`applyChallengeCredit`), reversión administrativa (`reverseTransaction`) con su manejador desacoplado del transporte (`CoinReversalRequestHandler`), historial paginado (dos endpoints, §8), conciliación ledger↔saldo (`reconcileAccount`/`reconcileCohort`, solo diagnóstico) y el contenido de los eventos contables (§7). En la Entrega G, los tres puertos de monedas pasan a los adaptadores reales de Personas 1 y 8, y se prenden los cuatro flags `app.coins.*`.

**2. Archivos y migraciones propios cambiados en G.** Sin migraciones nuevas (`coins_ledgers` sigue en `V2`). Nuevos: `AccountAccessCoinsAccountAdapter`, `StudentAccountCoinsHandle`, `OutboxEventCoinsOutboxAdapter`, `ProcessedEventCoinsIdempotencyAdapter` y el paquete de pruebas `coins.integration`. Modificados: `ActorIdentity`, `CoinsAccountHandle`, `LedgerWriteServiceImpl`, `LedgerWriteServiceTest`, `CoinsHistoryControllerTest`, `testconfig.CoinsWriteIntegrationConfiguration`. Borrado: `CoinsAuditConstants`, reemplazado por `SystemActor` de Persona 8. Archivos compartidos: `application.properties` (solo se agregaron las cuatro líneas `app.coins.*`) y `CLAUDE.md` (solo el renombre `ATTEMPT_CANCELED` → `CHALLENGE_ABORTED`; el texto sobre la anulación lo trae la PR #30 junto con su código).

**3. Interfaces para Personas 4 y 7.** Persona 4: `LedgerWriteService.appendDebitEntry(accountId, amountMagnitude, CoinDebitType, orderId, description)`. Persona 7: `CoinsCreditService.applyChallengeCredit(eventId, accountId, challengeId, coinsAwarded)` y, **condicionado a la PR #30** (en discusión), `LedgerReversalService.reverseChallengeCredit`. Precondiciones en §5.

**4. Quién modifica el saldo.** En el crédito, Persona 2, con una sola suma. En el débito, Persona 4, antes de llamar a `appendDebitEntry`, que solo asienta. En la reversión, Persona 2, con una sola compensación, después de insertar el asiento. La conciliación no modifica nada (§4).

**5. Ledger y outbox en la misma transacción.** `recordEntry` exige una transacción abierta por el llamador (estilo MANDATORY) e inserta el asiento y la fila de outbox dentro de ella, vía `OutboxEventPort` de Persona 8. `CoinsOutboxAdapterMySqlIntegrationTest` prueba contra MySQL real que saldo, asiento y fila de outbox comitean juntos y hacen rollback juntos.

**6. Pruebas ejecutadas.** `./mvnw clean verify` sobre `feature/coins-integration`: en verde (26/09/2026) — 664 tests, 0 fallos, 0 errores, 0 omitidos; Checkstyle y PMD en cero. Incluye las suites de `coins.integration` contra MySQL 8 real (Testcontainers), cubriendo cuenta, outbox, idempotencia y la aplicación completa con los cuatro flags. Smoke manual (26/09/2026) con el MySQL de `.compose` y perfil `dev`: 16 migraciones, `health` `UP` y logs con `traceparent`/`requestId`. **Actualización (27/09/2026):** después de integrar `develop` (PR #11 de Kafka y PR #31 de débito), `./mvnw clean verify` sigue en verde con Docker: 806 tests, 0 fallos, 0 errores, 0 omitidos; Checkstyle y PMD en cero. Incluye `HoldCommandsMySqlIntegrationTest`, que prueba el débito de punta a punta con el llamador real de Persona 4 y el `LedgerWriteServiceImpl` real.

**7. Pruebas que no se pudieron ejecutar.** Crédito de punta a punta con el llamador real, porque la PR #30 no está mergeada. Consumo de `COIN_LEDGER_REVERSAL_REQUESTED`, porque BackOffice no confirmó el tópico. Pruebas a través del Gateway, porque no está confirmada la allowlist.

**8. Integraciones faltantes.** Detalle en §14: el crédito y la anulación (Persona 7, PR #30), el tópico y formato de la reversión (BackOffice) y el valor final del usuario de sistema (equipo). Ya resueltas: el relay y Kafka (Persona 8, PR #11), el débito (Persona 4, PR #31) y el disparador de la conciliación (PR #53; falta solo prender `app.coins.reconciliation.job-enabled` en cada entorno).

**9. Decisiones pendientes del PDF.** Deuda: se permite `totalBalance` negativo por reversión y el crédito nunca se bloquea por deuda (§10.1). Reservas: se aplica la política de Persona 4 del 24/09/2026 (PR #14): una reversión que dejaría `totalBalance < reservedBalance` se rechaza con `REVERSAL_BLOCKED_BY_PENDING_HOLDS` (§10.2). Siguen abiertos el disparador del scheduler, el motivo de auditoría definitivo para `CHALLENGE_ABORTED`, `active_item` en un intento anulado y la reversión de vidas (Fase 2).

**10. Estado: "lista para integrar".** Se cumple el §25: el código compila y pasa el build, los dobles quedan limitados a pruebas (los adaptadores reales se usan en la aplicación), no hay escrituras directas a tablas ajenas (el saldo se toca solo con el setter de `StudentAccount` de Persona 1, y outbox e idempotencia solo mediante los puertos de Persona 8), no hay doble descuento (`appendDebitEntry` no toca el saldo), no hay consumidor de `CHALLENGE_APPROVED`, hay un único evento por asiento, la conciliación no corrige y los casos de Fase 2 quedan visibles y apagados. **No** está "completamente integrada": falta el llamador real de Persona 7 (PR #30) y el transporte de la reversión, y el valor del usuario de sistema es provisorio. El débito de Persona 4 ya está conectado y probado. Ninguno de los faltantes frena el cierre de la Entrega G: quedan como pendientes documentados en el §14.
