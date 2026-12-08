# Runbook: holds de monedas

Qué mirar y qué hacer cuando algo de los holds de monedas no anda. Cada caso va de un síntoma a
su diagnóstico y a la acción. El funcionamiento normal está en la
[doc de holds](../app_doc/coin-holds-reference.md), y los casos que son de Mercado, en el
[catálogo de fallas de la compra](../known-purchase-failures.md).

> **Regla de oro:** nunca se corrige un saldo ni un hold con un `UPDATE` a mano. `reservedBalance`
> tiene que ser siempre la suma de los holds `PENDING`, y el ledger es inmutable. Un descuadre se
> diagnostica, se informa y lo resuelve el equipo con una decisión explícita.

## Dónde mirar

| Fuente | Qué da | Cómo |
|---|---|---|
| Dashboard "Accounting", fila "Holds de monedas" | comandos por resultado, rechazos por motivo, corridas del vencimiento | Grafana de la plataforma |
| Métricas crudas | lo mismo, en local | `curl -s localhost:8091/actuator/prometheus \| grep '^accounting_holds_'` |
| Auditoría (`accounting.audit`) | una línea por comando (`HOLD_CREATE`, `HOLD_CONFIRM`, `HOLD_EXPIRY_EXTEND`, ...), por cobro en lote (`COLLECTIVE_PURCHASE_CONFIRM`), por vencimiento (`HOLD_EXPIRE`) y por baja (`HOLDS_RELEASED_BY_DEACTIVATION`) | logs del servicio, filtrando por la acción o por el `eventId` |
| Log técnico | errores, `CRITICAL`, avisos del job | logs del servicio; cada línea lleva `traceId`, `spanId` y `requestId` |
| Base | estado real de holds, cuentas, outbox e idempotencia | consultas de abajo, con un usuario de solo lectura |

**El cobro en lote de una meta colectiva no tiene métrica propia:** no pasa por
`accounting_holds_commands_total`. Se sigue por la auditoría (`COLLECTIVE_PURCHASE_CONFIRM`, con
`result` `SUCCESS`, `REJECTED`, `DUPLICATE` o `CRITICAL`) y por su respuesta en el outbox.

En local, el MySQL es el del compose (`cd .compose && docker compose up -d`; credenciales de
desarrollo en `.compose/.env.example`).

## Consultas de diagnóstico

Todas son de lectura.

```sql
-- Los holds de una cuenta, del más nuevo al más viejo.
SELECT h.id, h.order_id, h.order_type, h.amount, h.status, h.release_reason, h.expires_at
FROM coin_holds h
JOIN student_accounts a ON a.id = h.account_id
WHERE a.student_id = :studentId AND a.course_cohort_id = :courseId
ORDER BY h.created_datetime DESC;

-- Cuentas cuyo reservedBalance no coincide con la suma de sus holds PENDING (tiene que dar vacío).
-- Recorre todas las cuentas: correrla fuera de hora pico, o acotarla con AND a.course_cohort_id = :courseId.
SELECT a.id, a.reserved_balance, COALESCE(SUM(h.amount), 0) AS pending_sum
FROM student_accounts a
LEFT JOIN coin_holds h ON h.account_id = a.id AND h.status = 'PENDING'
GROUP BY a.id, a.reserved_balance
HAVING a.reserved_balance <> COALESCE(SUM(h.amount), 0);

-- Holds PENDING que ya deberían haber vencido (el job los libera cada 45 s).
-- Asume expires_at en UTC, que depende de la zona horaria de la JVM (UTC en el contenedor).
SELECT id, account_id, order_id, amount, expires_at
FROM coin_holds
WHERE status = 'PENDING' AND expires_at < UTC_TIMESTAMP(6) - INTERVAL 2 MINUTE
ORDER BY expires_at;

-- ¿Llegó un comando de Mercado? (eventId del sobre)
SELECT organization_id, event_id, event_type, result_payload IS NOT NULL AS has_reply
FROM processed_events WHERE event_id = :eventId;
-- La clave es (organization_id, event_id): con mas de una organizacion, filtrar tambien
-- por organization_id o el mismo eventId puede devolver una fila por organizacion.

-- Respuestas de holds sin publicar todavía.
SELECT id, event_id, event_type, aggregate_id, created_datetime
FROM outbox_events
WHERE published_at IS NULL AND aggregate_type = 'COIN_HOLD'
ORDER BY id;

-- Todos los holds de una orden: los postores de una subasta o los aportes de una meta.
-- Usa idx_coin_holds_order; course_id acota a la cohorte, como hace Accounting.
SELECT h.id, h.student_id, h.order_type, h.amount, h.status, h.release_reason, h.expires_at
FROM coin_holds h
WHERE h.course_id = :courseId AND h.order_id = :orderId
ORDER BY h.account_id, h.id;

-- Débitos que dejó una orden en el ledger (subasta: uno por postor cobrado; meta: uno por aporte cobrado).
SELECT l.account_id, l.movement_type, l.amount, l.balance_after, l.created_datetime
FROM coins_ledgers l
WHERE l.source_reference_id = :orderId
  AND l.movement_type IN ('AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT', 'COLLECTIVE_PURCHASE_DEBIT', 'COLLECTIVE_FORFEIT_DEBIT')
ORDER BY l.created_datetime;

-- Respuestas que recibió Mercado por una orden: lotes y extensiones (key course_id:order_id).
SELECT id, event_id, event_type, published_at,
       JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) AS correlation_id,
       JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reason')) AS reason
FROM outbox_events
WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id = :orderId
ORDER BY id;
```

## Casos

### 1. Mercado dice que mandó un comando y no recibió respuesta

1. Buscar el `eventId` en `processed_events`.
   - **No está:** el comando no llegó, o llegó y fue al DLT. Revisar `accounting.events.DLT`
     (sobre roto: sin `eventId` UUID, sin `producer`, payload que no es un objeto) y que estén
     prendidos `app.holds.commands.enabled` y `accounting.messaging.consumers-enabled` (este
     último está apagado en el repo y prendido en la plataforma).
   - **Está:** el comando se procesó. Buscar su respuesta en `outbox_events`.
2. Si la respuesta tiene `published_at` nulo, el relay no la pudo publicar: mirar el panel del
   outbox en la fila "Mensajería" y el log del relay. Se reintenta solo.
3. Si está publicada, el problema está del lado de Mercado (no la leyó, o no la deduplicó por
   `correlationId`). Pasarles el `eventId` de la respuesta.

**Acción:** ninguna sobre los datos. Mercado puede reenviar el mismo comando con el mismo
`eventId`: recibe la misma respuesta, sin doble efecto.

### 2. Un hold quedó `PENDING` después de vencer

1. Correr la consulta de "holds `PENDING` que ya deberían haber vencido".
2. Mirar el panel "Corridas del vencimiento": sin corridas `completed` en la última hora, el job
   está parado. Revisar `app.holds.expiration.enabled` y que el servicio esté arriba.
3. Si el job corre, buscar en el log `Coin hold <id> could not expire`: el error dice por qué
   falló ese hold. Queda `PENDING` y se reintenta en la corrida siguiente.
4. Si aparece `Coin hold expiration batch saturated`, el lote entero falló y tapa a los demás
   holds vencidos: hay que arreglar la causa de esos fallos primero.

**Acción:** arreglar la causa (por ejemplo, el `CRITICAL` del caso 3). El job los libera solo.
Nunca pasarlos a `RELEASED` a mano: eso no baja `reservedBalance` ni publica `HOLD_EXPIRED`.

### 3. Aparece un `CRITICAL` de `reservedBalance`

Textos posibles en el log:

- `CRITICAL: reservedBalance <x> of account <id> does not cover a reservation of <y>` (`StudentAccountEntity`).
  Justo después, `CoinHoldReserves` escribe un ERROR sin el prefijo con el hold:
  `PENDING coin hold <holdId> of <y> could not leave reservedBalance <x> of account <id>`.
- `CRITICAL: reservedBalance <x> of account <id> would exceed its totalBalance <y>` (`StudentAccountEntity`).
- `CRITICAL: account <id> keeps reservedBalance <x> after releasing its <n> PENDING coin holds`
- En auditoría, una línea `HOLD_CONFIRM` con `result=CRITICAL` y
  `reason=TOTAL_BALANCE_BELOW_RESERVED`.

1. Correr la consulta de "cuentas cuyo `reservedBalance` no coincide".
2. Si la cuenta aparece, es un descuadre real: la operación se revirtió entera y no cambió nada,
   pero la cuenta va a seguir fallando. Juntar los holds de la cuenta y su historial de auditoría.
3. Si la cuenta **no** aparece y el `CRITICAL` vino de una baja, conservar el `accountId`, el
   evento y los logs de esa transacción para investigar. La carrera del caso 15 ya está resuelta
   con `READ_COMMITTED`; no clasificar este error como esa carrera ni confiar en un reintento.

**Acción:** avisar al equipo (dueño de holds y dueño de cuentas) ante cualquier `CRITICAL` de baja.
No hay procedimiento automático de corrección: se decide caso por caso.

### 4. La baja de una cuenta termina en `courses.events.DLT`

1. Buscar en el log las líneas `CRITICAL:` con ese `accountId`. La de "does not cover a reservation"
   sale de `StudentAccountEntity`, y la línea `PENDING coin hold <holdId>` que la sigue dice qué hold
   era. La de "keeps reservedBalance after releasing" sale de `CoinHoldDeactivationAdapter`.
2. Ver el caso 3 e investigar la causa antes de reprocesar. La carrera del caso 15 no explica
   este fallo después del cambio a `READ_COMMITTED`.

**Acción:** reprocesar el mensaje recién cuando la causa esté resuelta y la consulta de descuadres
dé vacío para esa cuenta.

### 5. Muchos `HOLD_REJECTED` de golpe

1. En el panel "Comandos rechazados por motivo", ver qué motivo creció.
2. Lecturas habituales:
   - `malformed_command`: Mercado cambió el formato del payload (ver el catálogo, caso 12).
   - `invalid_hold_state` en `confirm`: la saga de Mercado está tardando más que el TTL de 300 s
     (caso 5).
   - `insufficient_balance` en `create`: es normal, el alumno no tenía saldo.
   - `insufficient_balance` en `confirm`: no debería pasar; va con un `CRITICAL` (caso 3).
   - `account_not_found` / `account_inactive`: Mercado ofrece compras a alumnos sin cuenta activa.

**Acción:** avisarle a Mercado con el motivo y un `eventId` de ejemplo.

### 6. Un cobro en lote de una meta se rechazó

Mercado recibe `COLLECTIVE_PURCHASE_REJECTED` y la meta no se cobró. El lote es todo o nada: si se
rechaza, nadie paga y los aportes siguen como estaban.

1. Buscar la respuesta con la consulta de "respuestas que recibió Mercado por una orden" y leer
   `reason`. En la auditoría, la línea `COLLECTIVE_PURCHASE_CONFIRM` con `result=REJECTED` lleva el
   mismo motivo y la cantidad de aportes.
2. Según el motivo:
   - `HOLD_SET_MISMATCH`: el lote no coincide con lo que hay en la base. Comparar los
     `expected_hold_ids` y el `expected_total_amount` del comando con la consulta de "todos los
     holds de una orden". Las causas habituales: un aporte ya no está `PENDING` (se liberó, se
     venció o ya se cobró), un aporte es de otra orden u otro tipo, o la suma de los montos no da
     el total que mandó Mercado (por ejemplo, porque alguien aumentó su aporte después de que
     Mercado armó el lote).
   - `BATCH_TOO_LARGE`: el lote pasa de `app.holds.collective.max-batch-size` (200). Mercado
     tiene que partir la meta.
   - `MALFORMED_COMMAND`: el payload no se pudo leer (ids que no son UUID, campos faltantes).
   - `INSUFFICIENT_BALANCE`: no es un saldo insuficiente común. Va con una línea
     `COLLECTIVE_PURCHASE_CONFIRM` `result=CRITICAL` con `reason=TOTAL_BALANCE_BELOW_RESERVED` y
     el `holdId` del aporte que rompió la invariante: es el caso 3.
   - `TECHNICAL_FAILURE`: el lote agotó los reintentos por una falla técnica y el comando está en
     `accounting.events.DLT`. Nada se cobró. La causa está en el log, no en la respuesta: si son
     esperas de lock, es el caso 8.

**Acción:** con `HOLD_SET_MISMATCH`, Mercado corrige el lote y lo vuelve a mandar con otro
`event_id`; con `BATCH_TOO_LARGE`, lo parte; con `TECHNICAL_FAILURE`, lo repite con otro `event_id`.
Ningún caso se arregla tocando la base.

### 7. Mercado mandó otra vez el cobro de una meta que ya se cobró

No es un error. Desde HU134, el mismo lote (mismos aportes, mismo total y mismo `settlement`) con
otro `event_id` recibe `COLLECTIVE_PURCHASE_CONFIRMED` con los datos del primer cobro y no se
debita nada otra vez. En la auditoría queda `COLLECTIVE_PURCHASE_CONFIRM` con `result=DUPLICATE` y
`reason=ALREADY_CHARGED`.

1. Confirmar con la consulta de "débitos que dejó una orden" que hay **un solo** débito por
   aportante.
2. Si el segundo lote vino distinto del primero (otro `settlement`, otro total u otros aportes),
   la respuesta es `HOLD_SET_MISMATCH`: los aportes ya están `COMMITTED`.

**Acción:** ninguna. Si hay dos débitos para el mismo aportante en la misma meta, es un error grave:
avisar al equipo.

### 8. Comandos que fallan mientras corre un lote grande

Un lote cobra un aporte por vez y retiene el lock de cada cuenta hasta terminar. Con 200 aportes
tarda unos 3 s (`docs/observability/metrics.md`, "Holds de monedas"). Un comando sobre una de esas
cuentas espera ese tiempo. Si la espera pasa de `innodb_lock_wait_timeout` (5 s), el comando falla
como error técnico: el consumer lo reintenta (3 intentos con 2 s de espera) y, si sigue fallando,
termina en `accounting.events.DLT`.

1. Buscar en el log errores de espera de lock (`Lock wait timeout exceeded`) en la misma ventana
   que una línea `COLLECTIVE_PURCHASE_CONFIRM`.
2. Si coinciden, es este caso. Normalmente el reintento entra.

**Acción:** si se repite con lotes grandes, bajar `app.holds.collective.max-batch-size` y pedirle a
Mercado que parta la meta. No subir el timeout del lock.

### 9. Una extensión de vencimiento no extendió lo que Mercado esperaba

Mercado manda `HOLD_EXPIRY_EXTEND_REQUESTED` y recibe `HOLDS_EXPIRY_EXTENDED` (key
`course_id:order_id`) con `extended_hold_ids`, o un `HOLD_REJECTED` con la misma key.

1. Si la respuesta es `HOLD_REJECTED` con `INVALID_TTL`, la fecha pedida es pasada, pasa del tope
   del tipo (de fábrica, 16 días para una subasta y 63 para una meta, contados desde ahora; el vigente depende de la organización) o acortaría algún hold
   de la orden. Se rechaza la orden entera y no cambia nada.
2. Si la respuesta lista menos holds de los que esperaba Mercado, mirar con la consulta de "todos
   los holds de una orden" los que faltan. Quedan afuera, sin error, los que ya no están `PENDING`,
   los que ya vencieron (aunque el job todavía no los haya liberado) y las compras directas. Una
   lista vacía no es un rechazo.

**Acción:** ninguna sobre los datos. Un hold vencido no se recupera: es del job de vencimiento.

### 10. El ganador de una subasta no se pudo cobrar

Al cerrar la subasta, Mercado manda `HOLD_CONFIRM_REQUESTED` del ganador y recibe `HOLD_REJECTED`
con `INVALID_HOLD_STATE`.

1. Mirar el hold con la consulta de "los holds de una cuenta". Lo habitual: `RELEASED` con
   `TTL_EXPIRED` (venció antes del cierre), o todavía `PENDING` pero con `expires_at` pasado (la
   confirmación se rechaza igual, aunque el job no lo haya liberado), o `RELEASED` con
   `ACCOUNT_DEACTIVATED` (el alumno se dio de baja).
2. Si venció, Mercado no extendió el hold antes del cierre.

**Acción:** la regla de qué hacer con la subasta (pasar al siguiente postor, cancelar o reabrir) es
de Mercado, que la respondió en tpi-market#200 (2026-11-03): si el hold termina antes de evaluar al
ganador, esa puja queda afuera y gana la siguiente; si termina después, o el confirm se rechaza, la
subasta pasa a `FAILED_SETTLEMENT` y la resuelve un administrador con `retry` o `cancel`, sin
reapertura. Accounting no revive ni extiende un hold
vencido.

### 11. Un postor no puede volver a ofertar en una subasta

Recibe `HOLD_REJECTED` con `HOLD_ALREADY_EXISTS`.

1. Con la consulta de "todos los holds de una orden", ver el hold de ese alumno en esa subasta.
2. Si está `RELEASED` con `AUCTION_BID_WITHDRAWN`, retiró su oferta y no hay reingreso (DEC-032 de
   Mercado). Con cualquier otro estado pasa lo mismo: una orden tiene un solo hold por cuenta para
   siempre.

**Acción:** ninguna. Si el postor sigue `PENDING`, Mercado tiene que mandar un
`HOLD_INCREASE_REQUESTED` para mejorar la oferta, no otro create.
