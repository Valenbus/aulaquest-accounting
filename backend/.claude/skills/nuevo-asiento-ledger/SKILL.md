---
name: nuevo-asiento-ledger
description: Registra un movimiento de monedas o vidas en coins_ledgers o lives_ledgers con recordEntry, que inserta el asiento, resuelve el eventType según el movementType y escribe el outbox en una sola transacción. Actualiza totalBalance, currentLives o totalLivesLost. También arma el asiento compensatorio cuando un ADMIN pide una reversión de monedas. Nunca hace UPDATE ni DELETE sobre los ledgers. No usar para eventos que no nacen de un asiento (para eso está nuevo-evento-kafka).
---

# nuevo-asiento-ledger

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (secciones "Reglas del dinero (ledger)" y "Holds (reservas en dos fases) e inventario"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- Los detalles salen del modelo de Accounting (grep por `LedgerWriteService`, `LivesLedgerWriteService`, `LedgerReversalService` o `confirmHold`). El archivo no se lee entero. El `CLAUDE.md` lo ubica en `tpi-accounting/docs/accounting-modelo.md`; confirmar dónde está realmente, porque figura en sus pendientes.
- Si el modelo contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si el tema está en "Pendientes" del `CLAUDE.md`, o la regla no está clara, preguntar. No inventar reglas de negocio.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir código hasta que el plan esté aprobado.

## Inmutabilidad (regla absoluta)

- `coins_ledgers` y `lives_ledgers` son inmutables: **nunca** UPDATE ni DELETE, ni en código, ni en SQL, ni en migraciones, ni como sugerencia.
- El repositorio del ledger no expone `delete*`, ni `@Modifying` sobre esas tablas, ni `save()` sobre un asiento existente.
- Corregir es insertar un asiento compensatorio nuevo, con `reversion_of_id` apuntando al asiento original. El original queda intacto.
- La base también lo controla (`V20261117184244__ledgers_db_immutability.sql`): rechaza todo UPDATE, todo DELETE (salvo el de la limpieza de los tests, que prende la variable de sesión `@accounting_ledger_cleanup = 1` con `LedgerCleanup`; el código de `src/main/java` nunca la nombra), una reversión de otra cuenta y, en monedas, un monto con el signo equivocado para su tipo (`chk_coins_ledgers_amount_sign`). Un tipo de movimiento de monedas nuevo se suma a ese `CHECK` en la misma migración que lo agrega al `ENUM`, y al esquema H2 (`db/coins/h2/001_coins_ledgers.sql`).
- En un test de integración, los asientos se borran solo con `LedgerCleanup` (`support/`): un `DELETE` directo lo rechaza el trigger.

## Cómo se escribe un asiento

Todo asiento se escribe con `recordEntry`, que en **una sola transacción**:
1. inserta el asiento,
2. resuelve el `eventType` según el `movementType`,
3. escribe la fila del outbox (`outbox_events`).

No escribir el outbox aparte ni publicar a Kafka desde el caso de uso. Si hay que publicar un evento que no nace de un asiento, se usa `nuevo-evento-kafka`.

- Toda escritura sobre una cuenta toma un lock pesimista (`SELECT ... FOR UPDATE`) sobre la fila de `student_accounts`, no solo control optimista con `@Version`. En el archivado de curso, el lock es por cuenta.
- Según el modelo, los métodos `append*` no toman lock propio: reciben la cuenta ya bloqueada por quien los llama, calculan `balanceAfter` y delegan en `recordEntry`.
- El `movementType` depende del dominio y de la operación. Nunca es un valor único fijo para todo el servicio.
- Antes de tocar cualquier saldo, el valor recibido (`amount`, `quantity`, `coinsAwarded`) tiene que ser mayor a 0 (salvo los asientos de ajuste de vidas de la rectificación, que pueden valer 0: ver más abajo). El signo del asiento lo pone el método: positivo en los créditos, negativo en los débitos.

### Vidas (`LivesLedgerWriteService`)

| Método | movementType | eventType publicado |
|---|---|---|
| `appendDebitEntry(accountId, quantity, sourceReferenceId, description)` | `CHALLENGE_DEDUCT` (el débito del cierre; los de la rectificación van por `recordAdjustment`) | `LIFE_DEBITED` |
| `appendCreditEntry(accountId, quantity, movementType, sourceReferenceId, description)` | `CHALLENGE_RECOVERY_CREDIT`, `LIFE_PURCHASE_CREDIT` o `INITIAL_CREDIT` (los créditos de la rectificación van por `recordAdjustment`) | `LIFE_CREDITED` |

- **Compra de vidas (`LIFE_PURCHASE_CREDIT`).** El método es `applyPurchaseCredit(eventId, studentId, courseId, orderId, quantity)`. El `sourceReferenceId` es siempre el `orderId` de Mercado y nunca un `challengeId`, porque este flujo no nace del motor de desafíos. El ejemplo de `LIFE_CREDITED` del modelo muestra `"sourceReferenceId": "chl-999"`: no copiar ese valor.
- **Tope de vidas.** Si un crédito superaría el máximo configurado (PAR-12), se trunca. El delta aplicado es `min(quantity, maxLives - currentLives)`, y en el ledger se asienta ese delta real, no la cantidad pedida. Lo calcula y lo aplica la cuenta: `StudentAccount.creditLives(cantidad, maxLives)` devuelve lo acreditado (#517); nunca copiar la cuenta en un servicio. Para quitar vidas, `debitLives` (antes, el control de holds pendientes con `wouldUncoverReservedLives`), y el contador de pérdidas con `countLifeLost` y `restoreLifeLost`, nunca con los setters.

### Monedas (`LedgerWriteService`)

| Método | movementType | eventType publicado |
|---|---|---|
| `post(account, draft)` | cualquiera fuera de un hold: `CHALLENGE_CREDIT`, ajustes, recompensas, monedas a mano | el de su `movementType` |
| `appendDebitEntry(accountId, amount, movementType, sourceReferenceId, description)` | `DIRECT_PURCHASE_DEBIT` o `AUCTION_WIN_DEBIT` | `BALANCE_DEBITED` |
| reversión (ver abajo) | `COINS_REVERSAL` | `MOVEMENT_REVERSED` |

**El débito de monedas se resuelve con el `orderType` del hold.** `appendDebitEntry` lo invoca `confirmHold`, que es el único método de holds que toca `totalBalance` y escribe en el ledger. El hold persistido guarda el `orderType` que llegó de Mercado al crearlo, y con ese valor se elige el asiento:

| `orderType` del hold | movementType del débito |
|---|---|
| `DIRECT_PURCHASE` | `DIRECT_PURCHASE_DEBIT` |
| `AUCTION_BID` | `AUCTION_WIN_DEBIT` |

El `sourceReferenceId` es el `orderId` del hold. No hace falta preguntar nada: el comando `HOLD_CONFIRM_REQUESTED` no repite el `orderType` porque ya está en el hold.

Release, escudo y baja de cuenta nunca escriben en el ledger. En los holds, solo `confirmHold` asienta.

**Un movimiento de monedas fuera de un hold va por `post` (#517, COIN-09).** Recibe la cuenta ya bloqueada y el `LedgerEntryDraft` con el `balanceAfter` que deja: verifica que sea el saldo bloqueado más el monto (si no, `CRITICAL:` y corta sin escribir), escribe el asiento con `recordEntry` y recién después mueve el saldo con `moveBalance` y guarda la cuenta. Nunca escribir el asiento y mover el saldo por separado: la cuenta no tiene setters, y `AccountStateArchTest` impide llamar a los de la entidad desde `src/main` (los tests arman el estado inicial con `support.AccountState`). Para un lote de cuentas en la misma transacción (las monedas a mano) va `postAll(List<LedgerPosting>)`: verifica todos los drafts antes del primer asiento y guarda todos los saldos con un solo flush (#520, COIN-02). El control de holds pendientes antes de un débito se pregunta a la cuenta con `wouldUncoverReservedBalance`. La reversión de un intento con varios asientos va por `postReversal(cuenta, drafts)`: verifica la cadena de `balanceAfter`, escribe los asientos y mueve el saldo una sola vez por el neto, porque los holds pendientes se controlan sobre el neto (#552), no en cada paso. Solo acepta `COINS_REVERSAL`.

Si aparece un `movementType` que no está en estas tablas, preguntar. No agregar valores al enum por cuenta propia.

## Invariantes de la cuenta (misma transacción que el asiento)

- `totalBalance`, `currentLives` y `totalLivesLost` se guardan y se actualizan junto con el asiento (denormalización documentada).
- `totalBalance` puede quedar negativo por reversiones. `reservedBalance`, `reservedLives`, `currentLives` y `totalLivesLost` nunca son negativos.
- `availableBalance` no se persiste: es `totalBalance - reservedBalance` y se calcula al armar la respuesta.
- `reservedBalance` nunca supera a `totalBalance`. Si pasa, es **error crítico**: se loguea y se corta, y nunca se ajusta el valor en silencio (nada de "clamp").
- `totalLivesLost` nunca baja, salvo en la reversión de la pérdida de un intento liquidado (`LIFE_REVERSAL` de `CHALLENGE_REVERSED`) y en la devolución de esa pérdida al rectificar a aprobado (`CHALLENGE_LOSS_ADJUSTMENT_CREDIT`): baja 1 aunque el asiento se trunque en el máximo. Sube con `CHALLENGE_DEDUCT` y `CHALLENGE_LOSS_ADJUSTMENT_DEBIT`.
- `currentLives` nunca supera el máximo configurado (parámetro de BackOffice PAR-12). No hardcodear el máximo.
- Cada asiento pertenece a una cuenta `studentId + courseId`. Ninguna operación suma ni mezcla montos de distintos cursos.
- Accounting no calcula valores: recibe el monto ya resuelto (por ejemplo `coinsAwarded`), lo valida y lo registra.

## Corrección de un asiento previo (asiento compensatorio)

Accounting no corrige saldos por iniciativa propia: la reversión de un intento ya liquidado la pide el profesor a través de Motor (`CHALLENGE_REVERSED`, actor `PROFESSOR` o `ADMIN`) y el pedido directo de monedas (apagado) solo lo puede pedir un ADMIN; en los dos casos queda logueada como auditoría. La reversión de **monedas** es Fase 1 (`COINS_REVERSAL`). Según el modelo, el pedido llega de BackOffice como `COIN_LEDGER_REVERSAL_REQUESTED`.

Flujo del modelo, `LedgerReversalService.reverseTransaction(eventId, ledgerEntryId, reason, actorId, actorRole)`:
1. Abrir la transacción.
2. Buscar el asiento original. Si no existe: `LedgerEntryNotFoundException`.
3. Validar la cuenta y tomar un lock pesimista.
4. Si el asiento ya tiene una reversión (`existsByReversionOfId`): `DuplicateReversalException`.
5. Si `reason` está vacío: `InvalidReasonException`.
6. Calcular `compensatingAmount = -original.amount` y hacer `totalBalance += compensatingAmount`.
7. Armar el asiento nuevo: `movementType = COINS_REVERSAL`, `reversion_of_id` apuntando al original, actor, rol y `description` con el `reason`.
8. Persistirlo con `recordEntry`.

Según el `CLAUDE.md`, `totalBalance` puede quedar negativo después de una reversión.

**[TODO: confirmar con el equipo un caso que el `CLAUDE.md` no resuelve.]**
Si la reversión deja `totalBalance` por debajo de `reservedBalance`, choca con la regla "`reservedBalance` nunca supera a `totalBalance`". Eso pasa siempre que `totalBalance` queda negativo, porque `reservedBalance` nunca es negativo. Antes de implementar la reversión, preguntar cómo se trata ese caso; no resolverlo por cuenta propia.

**Reversión de asientos de vidas: ya existe**, como parte de la reversión de un intento liquidado (`LifeReversalService.reverseAttemptEntry` y `reverseAttemptLife`, `LIFE_REVERSAL`, tope de PAR-12; si el intento no dejó asiento, el `LIFE_REVERSAL` no tiene original). No hay que implementarla de nuevo. Ver `docs/accounting-modelo.md`, 4.b.b.f.

**Ajustes de la rectificación de nota** (`LivesLedgerWriteService.recordAdjustment`): cuatro movementType (`CHALLENGE_LOSS_ADJUSTMENT_DEBIT` y `_CREDIT`, `CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT` y `_CREDIT`) que salen en `LIFE_DEBITED` y `LIFE_CREDITED`. Pueden tener cantidad 0 (cuenta en 0 vidas o en el máximo): se escriben y se publican igual. Los dos `LOSS` mueven `totalLivesLost`. Ver 4.b.b.g.

Log de auditoría obligatorio en toda reversión: actor, asiento original y motivo. `traceId`, `spanId` y `requestId` los agrega el patrón de log desde el MDC.

## Tests obligatorios

- El asiento y la fila del outbox quedan en la misma transacción: si falla el outbox, no queda el asiento.
- El `eventType` se resuelve bien para cada `movementType`.
- **Débito de monedas:** `DIRECT_PURCHASE` genera `DIRECT_PURCHASE_DEBIT` y `AUCTION_BID` genera `AUCTION_WIN_DEBIT`, en los dos casos con `sourceReferenceId = orderId`.
- **Montos positivos:** si el valor recibido (`amount`, `quantity`, `coinsAwarded`) es 0 o negativo, se rechaza antes de tocar cualquier saldo, y no queda ni asiento ni fila de outbox. Excepción: los ajustes de vidas de la rectificación (`recordAdjustment`) aceptan 0.
- **Origen de la compra de vidas:** en `LIFE_PURCHASE_CREDIT`, el `sourceReferenceId` es siempre el `orderId` y nunca un `challengeId`.
- **Saldos no negativos:** `reservedBalance`, `reservedLives`, `currentLives` y `totalLivesLost` no quedan negativos bajo ninguna circunstancia. Probar como mínimo débitos, créditos truncados y reversiones.
- **Invariantes:** `reservedBalance > totalBalance` da error crítico sin ajuste silencioso, `currentLives` no pasa el máximo y `totalLivesLost` solo baja en los dos casos de arriba.
- **Tope de vidas:** un crédito que superaría el máximo asienta el delta real, no la cantidad pedida.
- **Reversión de monedas:**
  - el original no cambia;
  - el compensatorio tiene signo contrario y `reversion_of_id` apunta al original;
  - una segunda reversión del mismo asiento se rechaza;
  - una reversión sin `reason` se rechaza.

Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.

## Al terminar

Explicar en lenguaje simple qué movimiento se registró, cómo quedó el saldo y qué evento sale.
