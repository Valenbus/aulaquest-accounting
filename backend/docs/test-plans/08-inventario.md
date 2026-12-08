# 08 — Inventario: acreditación, equipar, revocar, consultas y movimientos

## Alcance

> **Depende de la PR #402, que no está en `develop`:** `items-movements`, la migración `V20261027120000` y los
> tipos `ACQUIRED`/`REVOKED` existen solo en esa rama. Lo que los nombra queda "n/a hasta #402".

- `ITEM_CONFIRMED` (`market.events`) → instancia `AVAILABLE` con `max_charges`/`remaining_uses`, fila `ACQUIRED` (PR #402), `ITEM_CREDITED`; rechazos `ITEM_CREDIT_FAILED` (`ACCOUNT_NOT_FOUND`, `ACCOUNT_INACTIVE`, `INVALID_ITEM`, `ORDER_REVOKED`; `UNSUPPORTED_ITEM_MODE` ya no se emite desde el #447).
- `PUT .../accounts/me/items/equipped` (selección completa, idempotente, exige hold `COMMITTED` de la orden: `PURCHASE_NOT_CONFIRMED`), auditoría `ITEMS_EQUIPMENT_UPDATED` con conteos.
- Comandos Kafka `ITEM_EQUIP_REQUESTED` / `ITEM_UNEQUIP_REQUESTED` (sin productor, camino alternativo).
- `ITEM_REVOKE_REQUESTED` → `REVOKED` (`ITEM_REVOKED`) o `ITEM_REVOKE_FAILED` (`ITEM_RESERVED`, `ITEM_ALREADY_CONSUMED`); revocación previa a la compra en `revoked_orders`.
- Consultas: `me/items`, `{studentId}/items`, `items-history`, `equip-summary`, y **`items-movements`** (PR #402).

## Cobertura existente

`InventoryKafkaListenerIntegrationTest`, `InventoryItemServiceIntegrationTest`, `InventoryAccountEndToEndTest`,
`InventoryQueryEndToEndTest`, `InventoryEquipAfterPurchaseConfirmedMySqlIntegrationTest`,
`InventoryEquipmentConcurrencyMySqlIntegrationTest`, `InventoryCreditOrderConcurrencyMySqlIntegrationTest`,
`ItemConfirmedAccountsConcurrencyMySqlIntegrationTest`, `ItemEquipRedeliveryMySqlIntegrationTest`,
`ItemUnequipDispatchMySqlIntegrationTest`, `ItemRevocationMetricsMySqlIntegrationTest`,
`InventoryItemTransitionsMySqlIntegrationTest` (incluye backfill `V20261027120000`).

## Acreditación

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| INV-01 | INT-K | Cuenta activa | `ITEM_CONFIRMED` escudo 2 cargas | Ítem `AVAILABLE`, `remaining_uses=2`; `ITEM_CREDITED`; con #402, fila `ACQUIRED` (`from_status=null`, `challenge_id=null`); métrica `credited` | P0 | ✅ |
| INV-02 | INT | Misma orden, otro `event_id` | `ITEM_CONFIRMED` | `ITEM_CREDITED` del ítem existente, sin segundo ítem; métrica `duplicate` | P0 | ✅ |
| INV-03 | INT | `max_charges` 0 / negativo | Acreditar | `ITEM_CREDIT_FAILED` `INVALID_ITEM`; nada escrito | P1 | ✅ |
| INV-04 | INT-K | `max_charges=null` + `duration_minutes` válida (1 a 525600), `effect` boost con `multiplier` válido | Acreditar | Ítem `AVAILABLE` sin cargas, con `duration_minutes` y `expires_datetime` nulo hasta el primer equipar (#584); `ITEM_CREDITED` | P1 | ⏳ |
| INV-04d | INT | Ítem por tiempo inválido: duración 0, decimal, texto o mayor que 525600, `effect` que no es boost, o boost sin `multiplier` válido | Acreditar | `ITEM_CREDIT_FAILED` `INVALID_ITEM` (ya no `UNSUPPORTED_ITEM_MODE`); nada escrito, nunca DLT | P1 | ⏳ |
| INV-04b | INT | `consumption_rule` `ALWAYS_CONSUME`, `CONSUME_ON_PASS_ONLY`, `null` o ausente | Acreditar | Se guarda por unidad en `inventory_items.consumption_rule` (`null` si no viene) y se acredita (#148) | P0 | ✅ `ChallengeConsumptionRuleMySqlIntegrationTest` |
| INV-04c | INT | `consumption_rule` desconocida: otro texto, `""`, con espacios, número, booleano, objeto o arreglo | Acreditar | `ITEM_CREDIT_FAILED` `INVALID_ITEM`, nada escrito, nunca DLT | P0 | ✅ `ChallengeConsumptionRuleMySqlIntegrationTest`, `ItemCreditFailureReportingHandlerTest`, `ItemConfirmedConsumptionRuleInboundTest` |
| INV-05 | INT-K | `max_charges` ausente sin `duration_minutes` | Acreditar | DLT sin reintentos, sin respuesta | P1 | ✅ |
| INV-06 | INT | Revocación llegó antes (`revoked_orders`) | `ITEM_CONFIRMED` | `ORDER_REVOKED` | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-07 | INT | Cuenta inactiva / inexistente | Acreditar | `ACCOUNT_INACTIVE` / `ACCOUNT_NOT_FOUND`; un solo `ITEM_CREDIT_FAILED` por mensaje | P1 | ✅ |
| INV-08 | INT | Falla el insert de `ACQUIRED` | Acreditar | Rollback del ítem | P0 | n/a hasta #402 |
| INV-09 | INT-K | Orden ya tenía otro ítem de catálogo | Acreditar | `CRITICAL` + auditoría `REJECTED`, **sin** `ITEM_CREDIT_FAILED` (pendiente HU110 T04: documentar) | P2 | ✅ comportamiento actual en `sameOrderWithAnotherCatalogItemIsAuditedWithoutASecondCreditOrFailureReply`; revisar al decidir HU110 T04 |

## Equipar por HTTP

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| INV-20 | E2E-SVC | `I1`, `I2` `AVAILABLE` con hold `COMMITTED` | PUT `[I1, I2]` | Ambos `EQUIPPED`; sin evento; auditoría con conteos y **sin** ids | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-21 | E2E-SVC | `I1`, `I2` equipados | PUT `[I2]` | `I1 → AVAILABLE`, `I2` sigue | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-22 | E2E-SVC | Idem | PUT `[]` | Todo desequipado | P1 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-23 | E2E-SVC | Idem | Mismo PUT dos veces | Sin cambios la 2.ª vez | P1 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-24 | E2E-SVC | Hold de la orden `PENDING` / `RELEASED` | PUT con ese ítem y otro pagado | Ese ítem vuelve en `rejected` con `PURCHASE_NOT_CONFIRMED`; el resto de la selección se aplica (se juzga ítem por ítem) | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-25 | E2E-SVC | Ítem de otro alumno / de otra cohorte del mismo alumno | PUT | `ITEM_NOT_OWNED_BY_STUDENT` | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-26 | E2E-SVC | Ítem `RESERVED`, `CONSUMED`, `REVOKED` | PUT incluyéndolo / excluyéndolo | No se puede equipar; un `RESERVED` excluido **no** se desequipa; listado en su misma fila no cambia nada y no se rechaza, en otra fila `ITEM_NOT_AVAILABLE` | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-27 | E2E-SVC | Dos ítems del mismo efecto en la misma fila | PUT con ambos | Uno queda `EQUIPPED` y el otro sale en `rejected` con `DUPLICATE_EFFECT_IN_ROW`; en filas distintas se admiten ambos; un `RESERVED` que conserva su fila también ocupa su efecto | P1 | ✅ `ReservationInventoryEndToEndMySqlIntegrationTest` |
| INV-28 | E2E-SVC | Body inválido (no array, ids no UUID, `null`) | PUT | 400 `ErrorApi`. Un id duplicado no es error: se cuenta una vez | P1 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-29 | E2E-SVC | Cuenta inactiva | PUT | 409 `ACCOUNT_INACTIVE` | P1 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |

## Equipar por Kafka y revocación

| ID | Nivel | Dado | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|---|
| INV-40 | INT-K | `ITEM_EQUIP_REQUESTED` | Equipar | `ITEM_EQUIP_RESULT`; reentrega republica la respuesta guardada | P2 | ✅ |
| INV-41 | INT-K | Ítem `AVAILABLE`/`EQUIPPED` | `ITEM_REVOKE_REQUESTED` | `REVOKED`, fila `REVOKED`, `ITEM_REVOKED`, métrica `revoked` | P0 | ✅ |
| INV-42 | INT | Ítem `RESERVED` / `CONSUMED` | Revocar | `ITEM_REVOKE_FAILED` `ITEM_RESERVED` / `ITEM_ALREADY_CONSUMED` | P0 | ✅ |
| INV-43 | INT | Orden sin ítem todavía | Revocar | Registro en `revoked_orders`, métrica `nothing`; luego `ITEM_CONFIRMED` → `ORDER_REVOKED` | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-44 | INT | Ítem revocado | Reserva de desafío / equipar | Nunca entra | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |
| INV-44b | UNIT | Boost por tiempo equipado, vigente / vencido / en el borde exacto (`expires = ahora`), reloj fijo | Reserva de desafío | Vigente entra; vencido y borde no (#447, PR B) | P0 | `InventoryTimeBasedReservationTest` |
| INV-44c | UNIT | Boost por tiempo reservado y vigente / vencido durante el intento | Cierre (`CHALLENGE_COMPLETED`), aunque Motor lo liste | Vigente vuelve a `EQUIPPED` sin cargas ni `consumption_rule`; vencido pasa a `CONSUMED` con `RESOLVED` sin carga y `ITEM_CONSUMED` `reason=EXPIRED` (el de cargas agotadas sale `CHARGES_EXHAUSTED`) | P0 | `InventoryTimeBasedReservationTest` |
| INV-44d | UNIT | Boost por tiempo reservado y vencido | Anulación o liberación | Vuelve a su fila, sin evento | P1 | `InventoryTimeBasedReservationTest` |
| INV-44e | UNIT | Boost por tiempo vencido | Equipar por HTTP y por Kafka; desequipar | `ITEM_EXPIRED` al equipar; desequipar funciona | P0 | `InventoryTimeBasedReservationTest` |
| INV-44f | INT-MySQL | `CONSUMED` de un boost por tiempo y su fila `RESOLVED` sin carga; el resto sigue rechazado | CHECK `chk_inventory_items_consumed` y `chk_inventory_item_transitions_charge`; registro de cargas gastadas | Se admite solo el caso del TTL; la reversión no lo lista (S2) | P0 | `InventoryTimeBasedConsumedMySqlIntegrationTest` |

## Consultas

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| INV-60 | E2E-SVC | `GET me/items` | Solo ítems de esa cuenta y cohorte, campos snake_case | P1 | ✅ |
| INV-61 | E2E-SVC | `GET {studentId}/items-history` inexistente | 404 | P2 | ✅ |
| INV-62 | E2E-SVC | `equip-summary` como MS+scope, ADMIN, STUDENT (propio y ajeno) | 200/200/200 propio; ALUMNO ajeno: fijar capa 2 (debería 403) | P0 | ✅ `EquipmentEndToEndMySqlIntegrationTest` |

## `items-movements` (PR #402)

Datos: un alumno con compra de escudo (2 cargas), reserva + desaprobado (gasta 1), rectificación a
aprobado (devuelve), rectificación a desaprobado rev 3 (gasta), reversión (devuelve), compra y
revocación de otro ítem, reserva + anulación de un tercero, aprobado sin gastar.

| ID | Nivel | Cuando | Entonces | Prio | Estado |
|---|---|---|---|---|---|
| IMV-01 | E2E-SVC | `GET me/items-movements` | Exactamente: `ACQUIRED`×2, `RESOLVED` con carga, `RECTIFICATION_RESTORED`, `RECTIFICATION_SPENT`, `CHARGE_RESTORED`, `REVOKED`; **no** aparecen `RESERVED`, `RELEASED` ni `RESOLVED` sin carga; del más nuevo al más viejo | P0 | n/a hasta #402 |
| IMV-02 | E2E-SVC | Cada fila | `movement_type`, `item_instance_id`, `item_name`, `item_type`, `order_id`, `remaining_uses_after`, `max_charges`, `challenge_id` (nulo en compra y revocación), `created_datetime` en snake_case | P1 | n/a hasta #402 |
| IMV-03 | E2E-SVC | `size=2`, `page=1`; `size=101`; `from`/`to` (from incluido, to excluido) | Paginación correcta; 400 | P1 | n/a hasta #402 |
| IMV-04 | E2E-SVC | `/me` sin cuenta | 404 `ACCOUNTING_ACCOUNT_PROVISIONING` | P1 | n/a hasta #402 |
| IMV-05 | E2E-SVC | ADMIN `{studentId}` inexistente | 404 `ACCOUNTING_ACCOUNT_NOT_FOUND`, igual que `coins-movements` | P1 | n/a hasta #402 |
| IMV-06 | E2E-SVC | ADMIN `{studentId}` | Línea de auditoría `ITEMS_MOVEMENTS_QUERY` visible en el `audit-trail` siguiente | P2 | n/a hasta #402 |
| IMV-07 | E2E-SVC | ALUMNO pide `{studentId}`; PROFESSOR | 403 | P0 | n/a hasta #402 |
| IMV-08 | INT | Ítem anterior a `V20261027120000` | Aparece su `ACQUIRED` con el `created_datetime` original | P2 | n/a hasta #402 |
| IMV-09 | INT | Conciliación de cargas (consulta 4.5) después de IMV-01 | Sin diferencias | P0 | n/a hasta #402 |
| IMV-10 | E2E-SVC | Ítem de la misma cuenta en otra cohorte | No aparece | P0 | n/a hasta #402 |
