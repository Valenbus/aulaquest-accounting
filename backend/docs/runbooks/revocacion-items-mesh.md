# Runbook: probar la revocación de ítems con Mercado en la mesh (HU126 T14)

> **Borrador, sin ejecutar.** Los tests locales ya cubren la revocación (ver
> [inventory-reference.md](../app_doc/inventory-reference.md)). Esta guía es para dejar evidencia con
> Mercado, Kafka y MySQL reales. Hasta que exista una corrida con sus datos, T14 sigue pendiente.

Qué se prueba: cuando una compra de Mercado no se completa, Mercado manda `ITEM_REVOKE_REQUESTED` y
Accounting quita el ítem (o dice por qué no puede). Detalle de la regla en
[persona-5-inventario.md](../app_doc/persona-5-inventario.md), 4.7.

## 1. Requisitos

### Del lado de Accounting
- [ ] Desplegado en la mesh con `/preparar-plataforma`. **Una sola instancia a la vez**: coordinar
      antes con el equipo.
- [ ] Flags prendidos: `accounting.messaging.consumers-enabled=true` (el listener común),
      `app.holds.commands.enabled=true` (la compra) y `app.inventory.writer.enabled=true`
      (acreditar y revocar). Para mirar los ítems por HTTP: `app.inventory.queries.enabled=true`.
- [ ] Grafana abierto en la fila **Inventario**, panel **Revocaciones de ítems** (viene del #338).

### Del lado de Mercado (a confirmar con ellos: tpi-market#209)
- [ ] Mercado publica `ITEM_REVOKE_REQUESTED` en `accounting.events`, en snake_case, y lee
      `ITEM_REVOKED` / `ITEM_REVOKE_FAILED`.
- [ ] Una forma **acordada** de provocar una compra fallida. Lo que se leyó en su `develop`: el
      rollback corre con la orden en `ITEM_PROVISION_REQUESTED` o `ITEM_PROVISIONED` y lo dispara un
      hold vencido o liberado (**es lo que se leyó, no un acuerdo escrito**). No inventar un
      endpoint de prueba: pedirles cómo.

### Datos de prueba
- [ ] Un alumno matriculado (la cuenta se abre sola con `STUDENT_ENROLLED`) con **monedas
      suficientes**. No se cargan a mano en la base.
- [ ] Un ítem a la venta en Mercado, con stock.
- [ ] Anotar `studentId`, `courseId` y el `order_id` de cada caso.

## 2. Casos

Cada caso termina en una de las 4 series de `accounting_inventory_revocation_total{result}`.

| # | Situación al llegar la revocación | Respuesta a Mercado | Serie | Cómo dejar el caso armado |
|---|---|---|---|---|
| 1 | Ítem `AVAILABLE` (acreditado, compra sin completar) | `ITEM_REVOKED`, `revoked_item_count: 1` | `revoked` | Compra que falla después de `ITEM_CREDITED` |
| 2 | Ítem `EQUIPPED` | `ITEM_REVOKED`, 1 | `revoked` | Como el 1 + `PUT .../accounts/me/items/equipped`. Ojo: equipar exige hold `COMMITTED`, así que este caso **solo se arma con el flag `app.inventory.equip.require-confirmed-purchase=false`** o no existe en la práctica |
| 3 | Mismo pedido repetido (**mismo** `event_id`) | La misma respuesta de antes | no suma | Reenviar el mensaje |
| 4 | Otro pedido de la misma orden (otro `event_id`) | `ITEM_REVOKED`, 0 | `nothing` | Segundo pedido tras el caso 1 |
| 5 | La orden nunca tuvo ítem | `ITEM_REVOKED`, 0 | `nothing` | Revocar antes de `ITEM_CONFIRMED` |
| 6 | Llega `ITEM_CONFIRMED` de una orden ya revocada | `ITEM_CREDIT_FAILED`, `ORDER_REVOKED` | no suma | Después del caso 5 |
| 7 | Ítem `RESERVED` (en un desafío en curso) | `ITEM_REVOKE_FAILED`, `ITEM_RESERVED` | `reserved` | Iniciar un desafío con el ítem equipado |
| 8 | Ítem `CONSUMED` | `ITEM_REVOKE_FAILED`, `ITEM_ALREADY_CONSUMED` | `consumed` | Cerrar ese desafío con el ítem listado |

Los casos 2, 7 y 8 necesitan un ítem pagado (hold `COMMITTED`); en una compra real, Mercado **no
debería** pedir revocar una orden así. Sirven para probar el borde del lado de Accounting y se
arman a pedido, avisando a Mercado de que es un caso de prueba. Mínimo recomendado: **1, 3, 4 y 5**.

## 3. Qué mirar en cada caso

- **Grafana:** la serie esperada sube en 1 (y solo esa). El reenvío del caso 3 no suma.
- **Auditoría (`accounting.audit`):** línea `ITEM_REVOKED` con `result=SUCCESS` (casos 1 y 2) o
  `REJECTED` (7 y 8). Guardar `eventId`, `revokeReason` y `revokedItems`.
- **Respuesta:** el `ITEM_REVOKED` / `ITEM_REVOKE_FAILED` sale por `accounting.events` con el
  `correlation_id` del pedido y key `studentId:courseId`.
- **DLT:** `accounting.events.DLT` y `market.events.DLT` sin mensajes nuevos.

```sql
SELECT id, order_id, status, remaining_uses, last_updated_datetime
FROM inventory_items
WHERE account_id = :account_id AND order_id = :order_id;

SELECT order_id, revoke_reason, created_datetime
FROM revoked_orders
WHERE account_id = :account_id AND order_id = :order_id;

SELECT organization_id, event_id, event_type, source_service, processed_at
FROM processed_events
WHERE event_id IN (:revoke_event_id, :resend_event_id);
-- La clave es (organization_id, event_id): con mas de una organizacion, filtrar tambien
-- por organization_id.
```

Solo lectura: no tocar ítems ni `revoked_orders` para preparar un caso.

Por HTTP (con `app.inventory.queries.enabled=true`): un ítem `REVOKED` **no** aparece en
`GET /api/accounting/courses/{courseId}/accounts/me/items` y **sí** en
`GET .../accounts/{studentId}/items-history` (ADMIN) con su estado.

## 4. Si algo falla

| Síntoma | Qué revisar |
|---|---|
| No hay respuesta de Accounting | `consumers-enabled` y `app.inventory.writer.enabled`; que el mensaje esté en snake_case; `accounting.events.DLT` |
| Mensaje en el DLT | Mal formado: falta `order_id`, `student_id`, `course_id` o `revoke_reason`, o un id de más de 36 caracteres |
| La serie no se mueve | Mirar el panel con el `job` correcto; el contador se cuenta después del commit |
| `ITEM_REVOKE_FAILED` inesperado | El ítem estaba en un desafío o ya se gastó: conciliar a mano con Mercado (es justo lo que miden `reserved` y `consumed`) |

## 5. Registro de la ejecución

Para cada caso: fecha, entorno y perfil, `event_id` del pedido y de la respuesta, `order_id`,
`traceId` (si Mercado lo manda; si no, buscar por `event_id`), serie que subió, línea de auditoría
y resultado de las consultas. Enlazarlo desde la tarea de Taiga (HU126 T14) y marcar el recorrido
como hecho **solo** cuando esos datos existan.
