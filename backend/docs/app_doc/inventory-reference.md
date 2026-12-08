# Inventario — referencia de hechos, registro de transiciones y pruebas

Estado al 2026-10-20. Lo que depende de un PR sin mergear va marcado. Este documento completa a
[`persona-5-inventario.md`](persona-5-inventario.md), que sigue siendo la referencia narrativa de cada flujo (compra, equipar,
reserva, liquidación, anulación, baja, revocación). Acá va lo que ese documento no tenía en un solo lugar: **qué fila escribe cada
transición**, **qué sale de cada hecho** (tablas, eventos, auditoría, métricas), **el registro de transiciones** con consultas listas
para usar, y **cómo se prueba todo**. Si algo contradice a `docs/accounting-modelo.md` o al `CLAUDE.md` del repo, mandan ellos.

## 1. Alcance

- Accounting guarda **instancias** ya compradas, una fila por unidad y por cuenta (alumno + curso). No define el catálogo ni aplica el
  efecto de un ítem sobre XP o monedas: eso es de Mercado y de Motor.
- Tablas de inventario: `inventory_items` (el estado actual), `inventory_item_transitions` (el ledger de ítems: la compra, la revocación y
  lo que le hizo cada desafío; ver la sección 4),
  `revoked_orders` (órdenes cuya revocación llegó antes que el ítem) y sus espejos `_audit`.
- Quién escribe: todo el inventario es de Juli (Persona 5). La reserva la llama el orquestador de desafíos (Flor); el ítem que se elige
  reservar lo decide `ChallengeItemSelector`, que también es de Flor.

## 2. Estados y qué fila escribe cada transición

```
   ITEM_CONFIRMED          equipar                reserva (inicio del desafío)
  ───────────────► AVAILABLE ◄──────► EQUIPPED ──────────────────────► RESERVED
                      ▲  desequipar                                      │
                      │                                                  │ liquidación / anulación / baja
                      └─── sin gastar, o gasta una y quedan cargas ◄─────┤
                                                                         ▼
                                                      gasta la última carga ──► CONSUMED  (terminal*)

   AVAILABLE o EQUIPPED ── la compra no se completó ──► REVOKED  (terminal)

   * La devolución de una carga lleva CONSUMED ──► AVAILABLE (reversión del intento, o rectificación a aprobado).
     Una rectificación a desaprobado puede gastar la última carga de un escudo AVAILABLE, EQUIPPED o RESERVED
     por otro intento y llevarlo a CONSUMED sin reservarlo para el intento rectificado (ver la sección 4).
```

| Transición | La dispara | Fila en `inventory_item_transitions` |
|---|---|---|
| (alta) `→ AVAILABLE` | `ITEM_CONFIRMED` (Mercado) | **`ACQUIRED`** (sin desafío) |
| `AVAILABLE ⇄ EQUIPPED` | Equipar / desequipar (HTTP o Kafka) | No |
| `EQUIPPED → RESERVED` | Reserva del desafío (`POST .../challenge-reservations`) | **`RESERVED`** (`EQUIPPED → RESERVED`) |
| `RESERVED → AVAILABLE` / `CONSUMED` | Liquidación (`CHALLENGE_COMPLETED`) | **`RESOLVED`** (con o sin carga gastada) |
| `RESERVED → AVAILABLE` | Anulación (`CHALLENGE_ABORTED`) | **`RELEASED`** |
| `RESERVED → AVAILABLE` | Baja de la cuenta (`STUDENT_UNENROLLED` y archivado de cohorte) | **`RELEASED`** |
| `AVAILABLE`/`EQUIPPED → REVOKED` | `ITEM_REVOKE_REQUESTED` (Mercado) | **`REVOKED`** (sin desafío) |
| `AVAILABLE`/`EQUIPPED → CONSUMED` (solo un TTL vencido) | Job de vencimiento (`InventoryExpirationScheduler`, #447 PR C) | **`EXPIRED`** (sin desafío, sin carga gastada, `remaining_uses_after` nulo) |
| `CONSUMED → AVAILABLE` (o el mismo estado) | Reversión de un intento liquidado (`CHALLENGE_REVERSED`) | **`CHARGE_RESTORED`** |
| `AVAILABLE`/`EQUIPPED`/`RESERVED` por otro intento `→ CONSUMED` (o el mismo estado) | Rectificación a desaprobado: gasta una carga del escudo | **`RECTIFICATION_SPENT`** |
| `CONSUMED → AVAILABLE` (o el mismo estado) | Rectificación a aprobado: devuelve la carga | **`RECTIFICATION_RESTORED`** |

Por qué estos tipos: el registro existe para contestar "qué hizo el intento X con este ítem" y, desde `V20261027120000`, también
"cuándo entró y cuándo salió el ítem" (el historial del alumno, sección 4.7). Equipar y desequipar no mueven valor y serían ruido.

## 3. Qué sale de cada hecho

| Hecho | Tablas que escribe | Evento que publica | Auditoría | Métrica |
|---|---|---|---|---|
| `ITEM_CONFIRMED` acreditado | `inventory_items`, **`inventory_item_transitions`** (`ACQUIRED`) | `ITEM_CREDITED` | `ITEM_CREDITED` (`SUCCESS`) | `accounting_inventory_credit_total{result="credited"}` |
| `ITEM_CONFIRMED` que no se puede acreditar | ninguna | `ITEM_CREDIT_FAILED` (motivos en la sección 5) | `ITEM_CREDITED` (`REJECTED`, con `reason`) | `…credit_total{result="rejected"}` |
| `ITEM_CONFIRMED` repetido (otra `eventId`, misma orden) | ninguna | `ITEM_CREDITED` del ítem que ya existe | — | `…credit_total{result="duplicate"}` |
| Equipar por HTTP (`PUT .../items/equipped`) | `inventory_items` | ninguno | `ITEMS_EQUIPMENT_UPDATED` (solo conteos) | `accounting_inventory_equipment_total` |
| Equipar por Kafka | `inventory_items` | `ITEM_EQUIP_RESULT` / `ITEM_UNEQUIP_RESULT` | — | `accounting_inventory_equipment_total` |
| Reserva de un desafío | `inventory_items`, **`inventory_item_transitions`** | ninguno | — | — |
| Liquidación (`CHALLENGE_COMPLETED`) | `inventory_items`, **`inventory_item_transitions`** | `ITEM_CONSUMED` (solo si llegó a `CONSUMED`) | `ITEM_CONSUMED` por cada carga gastada; `ACTIVE_ITEM_NOT_RESERVED` por cada id ajeno | `accounting_inventory_consumption_total` |
| Anulación (`CHALLENGE_ABORTED`) | `inventory_items`, **`inventory_item_transitions`** | ninguno por los ítems | — | — |
| Baja de la cuenta | `inventory_items`, **`inventory_item_transitions`** | ninguno por los ítems | — | — |
| Vencimiento de un TTL (job, cada `app.inventory.expiration-delay`) | `inventory_items` (`CONSUMED`, `consumed_challenge_id` nulo) e **`inventory_item_transitions`** (`EXPIRED`) | `ITEM_CONSUMED` con `reason` `EXPIRED` y `challenge_id` nulo | `ITEM_EXPIRED` (actor `SYSTEM`, `reason` `EXPIRED`) | `accounting_inventory_expiration_runs_total`, `accounting_inventory_expiration_items_total` (tag `result`) |
| Revocación (`ITEM_REVOKE_REQUESTED`) | `inventory_items` y **`inventory_item_transitions`** (`REVOKED`), o `revoked_orders` | `ITEM_REVOKED` / `ITEM_REVOKE_FAILED` | `ITEM_REVOKED` (`SUCCESS` o `REJECTED`) | `accounting_inventory_revocation_total` (tag `result`): `revoked`, `nothing`, `reserved` o `consumed` (ver `persona-5-inventario.md`, sección 10) |

Todo lo que escribe lo hace **en la misma transacción** del cambio de estado, con la cuenta ya bloqueada. El orden de bloqueos es
siempre cuenta, hold (si hay) e ítems. Los eventos salen por el outbox y la auditoría con `record`, después del commit.

## 4. Registro de transiciones (`inventory_item_transitions`) — issue #302

### 4.1 Para qué existe

`inventory_items` solo recuerda el último intento y solo cuando el ítem llega a `CONSUMED` (`consumed_challenge_id`). Un ítem de 3
cargas gastado en 2 intentos no dejaba rastro de cuáles. Sin eso no se puede revertir "las cargas que gastó el intento X", a diferencia
de monedas y vidas, donde cada asiento guarda su `source_reference_id`. La línea de auditoría `ITEM_CONSUMED` no sirve como fuente de
verdad: es un log, depende de `app.audit.store.enabled` y su guardado no le avisa a la transacción si falla.

Este registro es el **prerrequisito** de la reversión de ítems. La reversión en sí (restaurar cargas, `CONSUMED → AVAILABLE`) **ya está
implementada** (`InventoryChargeRestoreService`, fila `CHARGE_RESTORED`, ver `docs/accounting-modelo.md`, 4.b.b.f).

### 4.2 Qué tiene cada fila

| Columna | Qué guarda |
|---|---|
| `id`, `account_id`, `item_id` | Identidad de la fila, la cuenta y el ítem (FK `RESTRICT` a `student_accounts` e `inventory_items`) |
| `challenge_id` | El `attemptId` de Motor (llega como `challengeId` en el resto del servicio). `NULL` solo en `ACQUIRED`, `REVOKED` y `EXPIRED` |
| `transition_type` | `ACQUIRED` (Mercado confirmó la compra), `REVOKED` (Mercado revocó la compra), `RESERVED`, `RELEASED`, `RESOLVED`, `CHARGE_RESTORED` (la reversión de un intento devolvió la carga), `RECTIFICATION_SPENT` (una rectificación a desaprobado gastó la carga de un escudo) o `RECTIFICATION_RESTORED` (una rectificación a aprobado la devolvió) |
| `from_status`, `to_status` | Estado del ítem antes y después. `from_status` es `NULL` solo en `ACQUIRED`; `REVOKED` solo aparece como `to_status` de una fila `REVOKED` |
| `charge_spent` | `1` en una resolución que gastó una carga y en `RECTIFICATION_SPENT`; una devolución (`CHARGE_RESTORED` o `RECTIFICATION_RESTORED`) vale `0` |
| `remaining_uses_after` | Cargas que le quedan al ítem **después** de la transición |
| `result_revision` | La `result_revision` de la rectificación que la causó. Solo en `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED`; en los demás tipos es `NULL` |
| campos de auditoría | `created_*`, `last_updated_*`, `is_active` (el actor es `SystemActor.SYSTEM_USER_ID`) |

### 4.3 Qué garantiza la base

- Índice único `(item_id, COALESCE(challenge_id, ''), transition_type, COALESCE(result_revision, 0))`: un ítem se reserva, libera o resuelve una vez por intento, y una rectificación puede gastar y devolver la carga **una vez por revisión**. Un reintento no duplica la fila (el insert
  es `ON DUPLICATE KEY UPDATE id = id` y devuelve 0).
- `CHECK` de estados: `CHARGE_RESTORED` y `RECTIFICATION_RESTORED` conservan el estado del ítem (`from_status = to_status`) o lo llevan de `CONSUMED` a `AVAILABLE`; `RECTIFICATION_SPENT` sale de `AVAILABLE`, `EQUIPPED` o `RESERVED` (reservado por otro intento) y deja el mismo estado o `CONSUMED`; `RESERVED` es `EQUIPPED → RESERVED`; `RELEASED` es `RESERVED → EQUIPPED` (o `AVAILABLE` sin fila y en la baja de cuenta); `RESOLVED` sale de `RESERVED` y llega a
  `AVAILABLE` o `CONSUMED`.
- `CHECK` de carga: solo una resolución o un `RECTIFICATION_SPENT` gasta carga (y este siempre la gasta); un ítem llega a `CONSUMED` solo gastando la última (`charge_spent = 1` y
  `remaining_uses_after = 0`); y si gasta una carga y sigue `AVAILABLE`, le quedan cargas (`remaining_uses_after > 0`).
  `remaining_uses_after >= 0`.
- `CHECK` de revisión: `RECTIFICATION_SPENT` y `RECTIFICATION_RESTORED` llevan `result_revision >= 1`; los demás tipos la tienen nula.
- `CHECK` de desafío (`V20261027120000`, ampliado en `V20261106160147`): `ACQUIRED`, `REVOKED` y `EXPIRED` son las únicas filas sin `challenge_id`. `EXPIRED` es `AVAILABLE`/`EQUIPPED → CONSUMED`, con `charge_spent = 0` y `remaining_uses_after` nulo (un TTL no tiene cargas), y a lo sumo una por ítem. `ACQUIRED` es `NULL → AVAILABLE`
  (sin estado anterior) y `REVOKED` es `AVAILABLE`/`EQUIPPED → REVOKED`. El índice único usa `COALESCE(challenge_id, '')`, así que un
  ítem tiene a lo sumo un `ACQUIRED` y un `REVOKED`.
- Es append-only: la aplicación solo inserta. Lleva solo el trigger de `INSERT` hacia `inventory_item_transitions_audit`.

### 4.4 Cómo se escribe

`InventoryItemTransitionService` (`recordReserved`, `recordReleased`, `recordResolved`, `recordAcquired`, `recordRevoked`) se llama
**justo después** de cambiar el ítem, dentro de `InventoryItemServiceImpl` (acreditar, reservar, resolver y liberar), de
`ItemRevocationServiceImpl` (revocar) y de `InventoryAccountLifecycleServiceImpl` (baja de cuenta). Es
`Propagation.MANDATORY`, igual que el adaptador del repositorio: sin una transacción abierta **falla**, en vez de confirmar la fila aparte
del cambio que registra. Si la transacción se revierte (por ejemplo, un cierre rechazado), la fila también.

```
 Motor                 Accounting
   │  reserva (HTTP)      │
   │ ───────────────────► │  lock cuenta ► lock ítem ► item.reserve()
   │                      │  └─ fila RESERVED  (EQUIPPED → RESERVED, cargas = N)
   │                      │
   │  CHALLENGE_COMPLETED │
   │ ───────────────────► │  lock cuenta ► challenge_settlements ► item.resolve(gastó?)
   │                      │  └─ fila RESOLVED  (RESERVED → AVAILABLE|CONSUMED, charge_spent, cargas = N-1|N)
   │                      │
   │  (o) ABORTED / baja  │  item.release()
   │                      │  └─ fila RELEASED  (RESERVED → AVAILABLE, sin carga gastada)
   │                      │
   │  CHALLENGE_REVERSED  │  lock cuenta ► lock ítem ► item.restoreCharge()
   │ ───────────────────► │  └─ fila CHARGE_RESTORED  (CONSUMED → AVAILABLE, o el mismo estado; cargas = N+1)
   │                      │
   │  RESULT_RECTIFIED    │  lock cuenta ► lock del escudo ► item.spendChargeForRectification() | restoreCharge()
   │ ───────────────────► │  └─ fila RECTIFICATION_SPENT | RECTIFICATION_RESTORED  (con la revisión; cargas = N-1 | N+1)
```

La rectificación de la nota (`CHALLENGE_RESULT_RECTIFIED`) mueve la carga del **escudo** del intento (el ítem con efecto
`ABSORB_FAILURE` que el intento reservó; la reserva toma como máximo uno por efecto) con `InventoryShieldAdjustmentService`. Pasar a
desaprobado gasta una carga de un escudo libre (`AVAILABLE` o `EQUIPPED`, no revocado, con cargas): la vida se conserva. Pasar a
aprobado la devuelve (un `CONSUMED` vuelve a `AVAILABLE`; un `REVOKED` no la recupera). Los ítems que no son escudo no cambian. Nada de
esto viaja a Motor. `CHARGE_RESTORED` sigue significando solo "el intento fue revertido"; una devolución por rectificación nunca lo usa.

Un reintento de la reserva devuelve los ítems ya reservados **antes** de reservar nada, así que no escribe filas. El ítem se resuelve una
fila por ítem reservado: también el que Motor no listó (`charge_spent = 0`).

### 4.5 Consultas de ejemplo (solo lectura)

```sql
-- Cargas que gastó un intento en una cuenta, por ítem (lo que la reversión devuelve).
SELECT item_id, SUM(charge_spent) AS cargas_gastadas
FROM inventory_item_transitions
WHERE account_id = :cuenta AND challenge_id = :intento AND transition_type = 'RESOLVED'
GROUP BY item_id;

-- Historia completa de un ítem, en orden.
SELECT challenge_id, transition_type, from_status, to_status, charge_spent, remaining_uses_after, created_datetime
FROM inventory_item_transitions
WHERE item_id = :item
ORDER BY created_datetime, FIELD(transition_type, 'RESERVED', 'RESOLVED', 'RELEASED');

-- Ítems que un intento reservó y todavía no cerró ni liberó (un intento abierto legítimo también aparece).
SELECT r.item_id, r.challenge_id, r.created_datetime
FROM inventory_item_transitions r
LEFT JOIN inventory_item_transitions c
       ON c.item_id = r.item_id AND c.challenge_id = r.challenge_id
      AND c.transition_type IN ('RESOLVED', 'RELEASED')
WHERE r.transition_type = 'RESERVED' AND c.id IS NULL;

-- Conciliación: las cargas gastadas según el ítem tienen que coincidir con las que suma el registro
-- (un cierre o una rectificación a desaprobado), menos las que devolvió una reversión (CHARGE_RESTORED)
-- o una rectificación a aprobado (RECTIFICATION_RESTORED). Vale solo para ítems que se usaron
-- después de la tabla (no hay backfill).
SELECT i.id, (i.max_charges - i.remaining_uses) AS gastadas_en_el_item,
       COALESCE(SUM(CASE WHEN t.charge_spent = 1 THEN 1
                         WHEN t.transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED') THEN -1
                         ELSE 0 END), 0)         AS gastadas_en_el_registro
FROM inventory_items i
LEFT JOIN inventory_item_transitions t ON t.item_id = i.id
GROUP BY i.id, i.max_charges, i.remaining_uses
HAVING gastadas_en_el_item <> gastadas_en_el_registro;
```

La conciliación está probada en `InventoryItemTransitionsMySqlIntegrationTest`: después de gastar un ítem en dos intentos, la consulta no
devuelve diferencias.

### 4.6 Límites conocidos

- **Sin backfill de desafíos.** Lo anterior a la tabla no tiene filas de desafío; la conciliación de arriba no aplica a esos ítems. Las
  compras sí se cargaron: `V20261027120000` agregó un `ACQUIRED` por cada ítem existente, con su `created_datetime`. Las revocaciones
  anteriores no, porque no hay fecha exacta.
- Si un ítem se reserva sin hold de vida, la baja de la cuenta lo libera, la cuenta se reactiva y se reserva otra vez **para el mismo
  intento**, la segunda reserva choca con el `UNIQUE` y no deja fila nueva. Para la reversión no cambia nada (no se gastó carga). Es un
  caso muy raro: con hold, Motor no puede repetir ese intento.
- `remaining_uses_after` es una foto de ese momento. No reconstruye el historial anterior a la tabla.
- Una falla del insert **hace fallar** la reserva, la liquidación o la baja (no se traga): lo prueban los tests de servicio.
- Si el insert devuelve 0 (la fila ya existía) y era una **resolución que gastó una carga**, queda un log `CRITICAL`: no debería pasar, porque
  `challenge_settlements` frena un segundo cierre antes, y si pasara la carga faltaría en el registro y una reversión devolvería de menos. Una
  reserva o una liberación repetidas (un reintento) solo dejan un log de depuración.

### 4.7 Historial de movimientos de ítems

`GET .../accounts/me/items-movements` (`STUDENT`) y `GET .../accounts/{studentId}/items-movements` (`ADMIN`, auditado como
`ITEMS_MOVEMENTS_QUERY`) leen este registro con la misma forma que `coins-movements` y `lives-movements`: `page`, `size` (20 por
defecto, hasta 100), `from` inclusivo y `to` exclusivo, del más nuevo al más viejo. Una cuenta que no existe es un `404`, como en el resto de las consultas
por alumno (`endpoints.md`, "Alumno sin cuenta"). Muestran solo lo que mueve valor para el alumno: `ACQUIRED`, `RESOLVED` con carga gastada, `CHARGE_RESTORED`,
`RECTIFICATION_SPENT`, `RECTIFICATION_RESTORED` y `REVOKED`. Quedan afuera `RESERVED`, `RELEASED`, un `RESOLVED` que no gastó carga y `EXPIRED` (un TTL no mueve cargas; su fin sale en `ITEM_CONSUMED`).
Equipar y desequipar no se registran. Cada fila trae `movement_type`, el ítem (`item_instance_id`, `item_name`, `item_type`, `order_id`),
`remaining_uses_after`, `max_charges`, `challenge_id` (nulo en compra y revocación) y `created_datetime`.

## 5. Motivos de rechazo

| Evento | Motivo | Cuándo |
|---|---|---|
| `ITEM_CREDIT_FAILED` | `ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE` | La cuenta no existe o está inactiva |
| `ITEM_CREDIT_FAILED` | `INVALID_ITEM` | `max_charges` en cero o negativo, un dato que no se puede almacenar, un boost (`BOOST_XP`, `BOOST_COINS`) sin un `multiplier` válido, o un ítem por tiempo inválido: duración fuera de 1 a 525600, decimal o texto, un efecto que no es boost, o `max_charges` y `duration_minutes` juntos |
| `ITEM_CREDIT_FAILED` | `UNSUPPORTED_ITEM_MODE` | Ya no se emite desde el #447 (PR A): un ítem por tiempo se acredita. El valor se conserva |
| `ITEM_CREDIT_FAILED` | `ORDER_REVOKED` | La orden se revocó antes (o el ítem ya está `REVOKED`) |
| `ITEM_CREDIT_FAILED` | `TECHNICAL_FAILURE` | El `ITEM_CONFIRMED` agotó los reintentos por una falla técnica (#508). Nada se acreditó; el `event_id` de entrada no se registra. Si la orden ya está acreditada no se responde. El reenvío depende de Mercado (tpi-market#427 y #436) |
| `ITEM_REVOKE_FAILED` | `ITEM_RESERVED`, `ITEM_ALREADY_CONSUMED` | El ítem está en uso |
| rechazo por ítem al equipar | `PURCHASE_NOT_CONFIRMED`, `ITEM_NOT_AVAILABLE`, `ITEM_NOT_OWNED_BY_STUDENT`, `ROW_NOT_ALLOWED`, `DUPLICATE_EFFECT_IN_ROW` | Ver `persona-5-inventario.md`, 4.2 |

**Boost por tiempo (#447, PR A y activación al equipar).** Un boost por tiempo (`max_charges` nulo con `duration_minutes`, tpi-accounting#447) se acredita con `max_charges` y `remaining_uses` nulos, `duration_minutes` almacenado y `expires_datetime` nulo (`NULL`, todavía no activado). Al equiparlo por primera vez (`equip` con fila), su reloj arranca: `expires_datetime = reloj + duration_minutes`. Una vez activado, el reloj nunca se pausa ni se reinicia: desequipar, mover, reservar, anular, liberar o volver a equipar dejan `expires_datetime` inmutable. Un ítem no activado nunca vence (`isExpiredAt` retorna `false` y el scheduler de vencimiento saltea filas con fecha nula). `duration_minutes` es un entero de 1 a 525.600 (un año); fuera de ese rango, decimal o texto se responde `INVALID_ITEM`. Solo un boost por su `effect` (`BOOST_XP` o `BOOST_COINS`, no por `item_type`) con un `multiplier` válido puede ser por tiempo, y su `consumption_rule` se ignora (se guarda `NULL`). Con `max_charges` y `duration_minutes` juntos es `INVALID_ITEM`. El ítem se guarda `AVAILABLE` y se puede equipar, pero entra a la reserva, al preview y a los ids fijados **solo mientras está vigente** (`expires_datetime` posterior al reloj; el borde exacto cuenta como vencido): `findEquippedItems` lo filtra por la vigencia (PR B). `equip-summary` lo **omite** (también en la PR B, hasta que Roadmap acepte cargas nulas), porque Roadmap rechaza el resumen entero si un ítem trae cargas nulas (`HttpInventoryClient` de tpi-roadmap, `valid()` exige `maxCharges` y `remainingUses` no nulos); `GET .../inventory` y los movimientos lo muestran con cargas en `null`, `duration_minutes` informado y `expires_at` (nulo hasta su activación). Límite D6: cada intento tiene su reserva hasta que cierra, así que un TTL reservado no sirve a otro intento abierto. **Reserva y cierre (#447, PR B).** Un TTL vigente y equipado entra a la reserva; uno vencido que sigue `EQUIPPED` no (lo consume el job de vencimiento, PR C). El TTL nunca descuenta cargas ni lee `consumption_rule` (D5): al cerrar el intento pasa a `CONSUMED` si ya venció (reloj del cierre; la transición es `RESOLVED` con `charge_spent = false` y `remaining_uses_after` nulo; publica `ITEM_CONSUMED` con `reason` `EXPIRED`), y si no, vuelve a su fila. Al anular o liberar el intento vuelve siempre a su fila. Un `CHALLENGE_REVERSED` no lo revive (S2): no gastó cargas. Equipar uno vencido se rechaza con `ITEM_EXPIRED` (`ACCOUNTING_ITEM_EXPIRED`) por HTTP y por Kafka; desequiparlo no se bloquea. `ITEM_CONSUMED` suma `reason`: `CHARGES_EXHAUSTED` (los de ítems con cargas) o `EXPIRED`. Con el mismo `item_effect` compite con un ítem de cargas por el orden de siempre (el TTL, sin cargas, queda último entre empatados). **Vencimiento por job (#447, PR C).** El job `InventoryExpirationScheduler` (`app.inventory.expiration.enabled`, prendido; `app.inventory.expiration-delay` 60000 ms y `app.inventory.expiration-batch-size` 100) pasa a `CONSUMED` los TTL `AVAILABLE` o `EQUIPPED` cuyo `expires_datetime` ya pasó, uno por transacción (READ COMMITTED): bloquea la cuenta, abre su `OrganizationContext`, vuelve a leer el ítem con lock y recién ahí lo vence. Deja `consumed_challenge_id` nulo, `consumed_datetime` = el momento en que Accounting lo registra (el fin real queda en `expires_datetime`), la transición `EXPIRED`, `ITEM_CONSUMED` con `reason` `EXPIRED` y `challenge_id` nulo (`event_id` derivado del ítem y el motivo) y la línea de auditoría `ITEM_EXPIRED`. También vence los ítems de una cuenta inactiva: la baja los deja `AVAILABLE`. Un `RESERVED` no lo toca (D6); si vuelve a su fila vencido, lo toma la corrida siguiente. Nunca descuenta cargas (D5).

Un `max_charges` ausente **y sin** `duration_minutes` no se contesta: va al DLT como mal formado, sin reintentos. Es lo acordado con Mercado
(tpi-market#132: "ausente, `null` o menor o igual a 0 va al DLT"; tpi-accounting#204, comentario del 2026-10-18) y Mercado no emite ese caso: los
boosts por tiempo, que eran los únicos con `max_charges` nulo, están bloqueados de su lado. Lo fija `ItemConfirmedTimeBasedInboundTest`.

El control del `multiplier` corre antes de buscar la orden. Por eso un `ITEM_CONFIRMED` repetido sin factor, de una orden ya acreditada, responde
`ITEM_CREDIT_FAILED` aunque el ítem exista, igual que una `consumption_rule` desconocida. Y un repetido con factor no completa una fila anterior
al cambio: la orden repetida no modifica la instancia.

Un `ORDER_ITEM_MISMATCH` (la orden ya tenía otro ítem de catálogo) deja un log `CRITICAL` y se responde `ITEM_CREDIT_FAILED` con ese
motivo (#521, INV-02, 2026-11-21). Mercado acepta cualquier `reason` como texto y solo cancela una orden que sigue pendiente de acreditar,
así que una orden ya confirmada no se toca (leído en su `develop`, `2f557ef`). La orden se busca antes de mirar si la cuenta está activa
(INV-03): una orden ya acreditada recibe su `ITEM_CREDITED` aunque la cuenta se haya dado de baja, como en la compra de vidas.

## 6. Cómo se prueba

### 6.1 Comandos

```bash
./mvnw verify                                   # todo: tests, Checkstyle, PMD y cobertura (JaCoCo)
./mvnw -B test -Dtest='InventoryItemServiceImplTest'              # una clase
./mvnw -B test -Dtest='Inventory*Test,Item*Test'                  # todo inventario por patrón
bash .github/scripts/check-migrations.sh origin/develop           # orden de migraciones, después de `git fetch origin`
```

La máquina tiene poca memoria: correr `verify` **una sola vez**, en primer plano. Si se renombra o mueve una migración, usar `clean`
(`./mvnw clean verify`): sin él queda el archivo viejo en `target/classes` y Flyway corre las dos versiones.

### 6.2 Qué necesita cada grupo

| Grupo | Necesita | Ejemplos |
|---|---|---|
| Unitarios | nada | `InventoryItemServiceImplTest`, `InventoryItemTransitionEntityTest` |
| H2 (en memoria) | nada | `InventoryItemPersistenceTest`, `InventoryItemServiceIntegrationTest`, `InventoryQueryEndToEndTest` |
| MySQL real | **Docker** (Testcontainers, MySQL 8) | los que llevan `MySql` en el nombre |
| Broker + MySQL | **Docker** | `InventoryKafkaListenerIntegrationTest` |

H2 **no** tiene `ON DUPLICATE KEY`, `FOR SHARE` ni `ENUM`: lo que depende de eso (el registro de transiciones, `revoked_orders`) se prueba
contra MySQL, y los tests de H2 usan un doble en memoria (`InMemoryItemTransitions`). Los tests que borran ítems o cuentas borran antes
las filas de `inventory_item_transitions` (FK).

### 6.3 Mapa de pruebas por capa

Las cantidades entre paréntesis son **tests ejecutados** (cuentan cada caso de un test parametrizado) y figuran solo en las clases nuevas de
la issue #302.

| Capa | Clases | Qué prueban |
|---|---|---|
| Entidad y estado | `InventoryItemEntityTest`, `InventoryItemTransitionEntityTest` (14) | La máquina de estados, sus invariantes y cómo se arma la fila de una transición |
| Servicio de inventario | `InventoryItemServiceImplTest`, `InventoryItemServiceReserveFilterTest`, `InventoryItemTransactionServiceImplTest`, `InventoryEquipmentServiceImplTest` | Acreditar, reservar, resolver, liberar, equipar; qué ítems entran a una reserva |
| Registro de transiciones | `InventoryItemTransitionServiceImplTest` (10), parte de `InventoryItemServiceImplTest` y `InventoryAccountLifecycleServiceImplTest` | Cada llamada escribe su fila, varios ítems, ids ajenos, y que un fallo del registro **no** se traga |
| Baja de cuenta | `InventoryAccountLifecycleServiceImplTest`, `AccountInventoryLifecycleIntegrationTest`, `AccountDeactivationMySqlIntegrationTest` | Liberar reservados y marcar inactivo, en la misma transacción que la baja |
| Revocación | `ItemRevocationServiceImplTest`, `ItemRevokeInboundHandlerTest` | Qué se quita, qué no, y la respuesta |
| Métrica de revocaciones | `InventoryMetricsTest`, `ItemRevocationServiceImplTest`, **`ItemRevocationMetricsMySqlIntegrationTest`**, `GrafanaDashboardTest` | Cada forma de terminar suma una vez y en su serie, después del commit; las cuatro series nacen en 0; con MySQL y el despachador, un reenvío con el mismo `event_id` no cuenta dos veces; y el panel existe |
| Rechazo de acreditación | `ItemCreditFailureReportingHandlerTest`, `ItemCreditFailureReporterImplTest`, `ItemCreditFailedContractTest`, `ItemConfirmedTimeBasedInboundTest` | `ITEM_CREDIT_FAILED`: motivos, una vez por mensaje, contrato JSON |
| Consultas y permisos | `InventoryQueryServiceImplTest`, `InventoryQueryControllerSecurityTest`, `InventoryQueryEndToEndTest` | Quién puede pedir qué, con la cadena de seguridad real |
| Equipar | `InventoryEquipmentControllerSecurityTest`, `InventoryEquipmentConcurrencyMySqlIntegrationTest`, `InventoryEquipAfterPurchaseConfirmedMySqlIntegrationTest` | Solo el alumno y su cuenta; la carrera con la reserva; no se equipa sin hold `COMMITTED` |
| Contratos JSON y métricas | `InventoryMessagingJsonContractTest`, `InventoryMetricsTest` | Nombres de campo del cable y de cada métrica |
| Persistencia | `InventoryItemPersistenceTest`, `InventoryRepositoryWiringTest`, `InventoryOutboxAdapterMySqlIntegrationTest`, `InventoryIdempotencyAdapterMySqlIntegrationTest` | DDL, `CHECK`, FK, y que el ítem y su evento comparten commit |
| Base de datos del registro | **`InventoryItemTransitionRepositoryMySqlIntegrationTest`** (31) | `UNIQUE`, 13 combinaciones inválidas rechazadas por `CHECK`, 5 válidas aceptadas, un desafío nunca revoca, FK, no se borra un ítem con transiciones, actor técnico y el trigger de auditoría copiando **cada columna de cada tipo de fila** |
| Flujo completo | **`InventoryItemTransitionsMySqlIntegrationTest`** (26), `ChallengeFlowEndToEndMySqlIntegrationTest`, `ChallengeAbortMySqlIntegrationTest` | Del `ITEM_CONFIRMED` al cierre, con las filas que quedan |
| Eventos sobre un broker real | `InventoryKafkaListenerIntegrationTest` | Acreditar, equipar, revocar y rechazar por Kafka de punta a punta |
| Auditoría y concurrencia | `ItemConsumptionAuditRollbackMySqlIntegrationTest`, `InventoryCreditOrderConcurrencyMySqlIntegrationTest` | Las líneas de consumo salen con el commit; una orden acredita una vez aunque lleguen dos |

### 6.4 Los casos del registro de transiciones

Además de lo que ya cubre la tabla, el flujo completo prueba contra MySQL (`InventoryItemTransitionsMySqlIntegrationTest`):

- **un ítem de dos cargas gastado en dos intentos** deja las filas de los dos con las cargas que quedaban (2→1→0) y la conciliación cierra;
- una reserva con **varios ítems** (de efectos distintos) deja una fila por ítem, y el cierre registra cada uno con su resultado;
- el **escudo**: conservado por un aprobado (no gasta) y consumido por un desaprobado con vida en juego (gasta);
- **dos cuentas con el mismo intento** no se mezclan;
- un **segundo cierre** del mismo intento (mismo `eventId` o distinto) se descarta o se rechaza sin tocar las filas;
- una **anulación después del cierre** se rechaza y no deja un `RELEASED`;
- una **anulación rechazada** (cuenta inactiva) se revierte y no deja la fila de liberación;
- un intento **sin ítems** o con un ítem equipado tarde no escribe nada;
- el registro **se niega a escribir fuera de una transacción** (`IllegalTransactionStateException`);
- **dos cierres a la vez** del mismo intento (dos hilos, distinto `eventId`) dejan **una sola** fila `RESOLVED`: gana uno, el otro se
  rechaza como `ATTEMPT_ALREADY_SETTLED` y el ítem gasta una sola carga;
- la **conciliación**: después de gastar un ítem en dos intentos y de dos cierres simultáneos, las cargas que dice el ítem coinciden
  con las que suma el registro;
- **las consultas de la sección 4.5 de este documento se ejecutan** (`theQueriesOfTheReferenceDocumentRunAndFindWhatTheyPromise`): el test
  lee este archivo, saca los bloques `sql` y comprueba lo que cada una promete. Si alguien rompe una consulta o cambia una columna,
  falla un test.
- el **ledger de ítems**: la compra deja un `ACQUIRED` y la revocación un `REVOKED` con el estado anterior; si su fila falla, la compra
  o la revocación se revierten con ella (el ítem no se crea, o sigue `EQUIPPED`); el `CHECK` de desafío rechaza las dos direcciones
  (un `ACQUIRED` o `REVOKED` con desafío, un `RESERVED` o `RESOLVED` sin él); el backfill de `V20261027120000` le da un `ACQUIRED` a
  cada ítem viejo, también a uno ya `CONSUMED`, con su fecha y su fila de auditoría; y el historial muestra solo lo que mueve valor.

Nota: desde `0e79f47b` (2026-10-19) la reserva toma **a lo sumo un ítem por efecto**. Desde el cambio de equipamiento
por fila del 2026-11-03, tampoco se equipan dos instancias del mismo efecto en una misma fila; en filas distintas sí.

### 6.5 Evidencia por mutación

Pasar los tests no alcanza: hay que ver que **fallan cuando el código se rompe**. Para el registro de transiciones se rompió el código
a propósito, de a una cosa por vez, y se corrieron las pruebas de inventario. Resultado:

| # | Qué se rompió | Dónde | Quién lo detecta |
|---|---|---|---|
| 1 | Sacar la llamada que registra una **reserva** | `InventoryItemServiceImpl` | `reservingAnItemRecordsOneReservedRow` |
| 2 | Sacar la llamada que registra una **liberación** | `InventoryItemServiceImpl` | `releasingAnItemRecordsOneReleasedRowWithoutSpendingACharge` |
| 3 | Sacar la llamada que registra una **resolución** | `InventoryItemServiceImpl` | `resolvingWithoutSpendingARecordsAResolvedRowWithoutACharge` y `resolvingTheLastChargeRecordsConsumed` |
| 4 | Sacar la llamada que registra la liberación por **baja de cuenta** | `InventoryAccountLifecycleServiceImpl` | `deactivateRecordsAReleasedRowOnlyForTheReservedItem` |
| 5 | Registrar siempre "sin carga gastada" al resolver | `InventoryItemServiceImpl` | 3 tests, entre ellos `resolvingASpentChargeRecordsItAndTheChargesThatAreLeft` |
| 6 | El estado de origen siempre `RESERVED` | `InventoryItemTransitionEntity` | 2 tests (servicio y entidad) |
| 7 | Permitir gastar una carga fuera de una resolución | `InventoryItemTransitionEntity` | `onlyAResolutionCanSpendACharge` |
| 8 | Tomar un estado final fijo en vez del real del ítem | `InventoryItemTransitionEntity` | 10 tests |
| 9 | Guardar siempre cero cargas restantes | `InventoryItemTransitionEntity` | 10 tests |
| 10 | Quitar el `ON DUPLICATE KEY` del insert | `JpaInventoryItemTransitionRepository` | 2 tests (duplicado y auditoría) |
| 11 | Quitar el `UNIQUE` de la tabla | migración | 3 tests |
| 12 | Quitar el `CHECK` de carga gastada | migración | `theCheckRejectsAnIncoherentTransitionAndLeavesNothing` |
| 13 | Dejar que una resolución termine `RESERVED` | migración | `theCheckRejectsAnIncoherentTransitionAndLeavesNothing` |
| 14 | Quitar la FK al ítem | migración | `anItemWithTransitionsCannotBeDeleted` y `theForeignKeysRejectAnItemOrAnAccountThatDoNotExist` |
| 15 | El trigger copia siempre `'RESERVED'` como tipo | migración | `theInsertTriggerCopiesEveryColumnOfEveryKindOfRowToTheAuditTable` |
| 16 | Quitar el `MANDATORY` del adaptador | `InventoryItemTransitionRepositoryAdapter` | `theRegistryRefusesToWriteOutsideATransaction` |
| 17 | Escribir en una transacción aparte (`REQUIRES_NEW`) | `InventoryItemTransitionRepositoryAdapter` | los casos de ciclo, de reintento y de cierre rechazado del flujo |
| 18 | Quitar del `CHECK` que un ítem que gasta una carga y sigue `AVAILABLE` tenga cargas restantes | migración | `theCheckRejectsAnIncoherentTransitionAndLeavesNothing` |

**Las 18 se detectan.** La número 15 sobrevivió la primera vez: el test del trigger probaba solo una fila `RESERVED`, así que un trigger
que copiaba siempre `'RESERVED'` daba el mismo resultado. Se reforzó para probar las cinco combinaciones válidas y ahora la detecta.
Es el tipo de cosa que solo aparece rompiendo el código a propósito, y por eso queda anotado.

Cómo repetirlo: cambiar a mano la línea de la tabla (por ejemplo, sacar `UNIQUE KEY` de la migración) y correr
`./mvnw -B test -Dtest='InventoryItemTransitionRepositoryMySqlIntegrationTest,InventoryItemTransitionsMySqlIntegrationTest'`;
tiene que fallar. Después, deshacer el cambio.

**La métrica de revocaciones** se probó igual, con 6 roturas: no contar el ítem quitado, contar siempre `consumed` en un rechazo, contar un ítem
ya revocado como `revoked`, no contar una cuenta inexistente, contar antes del commit y no registrar las series en 0. Las 6 se detectan
(`aRevokedItemIsCountedOnce`, `aFailedRevocationCountsByWhyItFailed`, `whenThereIsNothingToTakeBackItCountsAsNothing`, `isLostOnRollback`,
`everySeriesStartsAtZero`).

## 7. Pendientes

| Qué | Dueño | Estado |
|---|---|---|
| Reversión de ítems (restaurar cargas, `CONSUMED → AVAILABLE`) | Flor | Hecha: usa el registro de la sección 4 (`CHARGE_RESTORED`) |
| `ORDER_ITEM_MISMATCH` como `ITEM_CREDIT_FAILED` | Juli, con Mercado | Hecho en #521 (HU110 T04) |
| Prueba de la revocación y de equipar en la mesh | Juli | HU126 T14 y HU108 T08 |
| Pantalla de equipar desde los desafíos y el mensaje de `PURCHASE_NOT_CONFIRMED` | Juli, con Valentina | HU108 y HU126 T19 |
| Soporte real de ítems por tiempo | #447 (PR A, B y C) | Acreditar y guardar (PR A) y reservar por vigencia, cerrar el intento y rechazar equipar uno vencido (PR B) están hechos. El job que pasa a `CONSUMED` los vencidos sin desafío también está hecho (PR C). Mercado tiene bloqueada su venta |
