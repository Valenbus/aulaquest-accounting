# Ejecución: compra directa y meta colectiva con Mercado real, desde el front (Sprint 3, HU104 T06 y HU57 T03)

> **Estado de esta guía:** armada el 25/10/2026 leyendo `develop` de Accounting (`f3894d27`) y de
> Mercado (`71a9ce5`), y el runbook `docs/runbooks/compra-real-mesh.md`, que tiene el detalle de cada
> paso. **Intento del 25/10/2026 (Aylen): no se ejecutó**, porque su máquina no tiene la instancia
> oficial y no había alumnos de prueba con monedas
> (`docs/runbooks/resultados/compra-mercado-mesh-2026-10-25.md`). Esta versión incorpora lo que
> encontró: el `mysqlc()` del paso 1.1 y el aviso de Prometheus. Antes de correrla hay que definir en
> el grupo quién tiene la instancia oficial y conseguir los alumnos con monedas (paso 1.3). Si algún
> comando no anda, anotá el error tal cual y no lo arregles.
>
> **Qué prueba:** que una compra hecha desde el front de la plataforma, con Mercado real, pase por
> Accounting como dice el contrato: se reservan las monedas (hold), se acredita el ítem, se confirma el
> cobro y queda el asiento de débito. Lo mismo para una meta colectiva de tres alumnos, que se cobra en
> un solo lote.
>
> **Escenario:**
>
> | Parte | Qué prueba | Quién hace qué |
> |---|---|---|
> | **A** | Compra directa: hold → `ITEM_CONFIRMED` → confirmación → débito | Un alumno compra desde el front; quien tiene la instancia mira Accounting |
> | **B** | Meta colectiva: tres aportes, un aumento y el cobro en lote | Tres alumnos aportan desde el front; el profesor cierra la meta |
> | **C** (opcional) | Variantes de la meta: meta fallida con devolución | Igual que B, en una meta nueva |
>
> **Por qué tiene que ser la instancia oficial:** a diferencia de las pruebas con headers a mano, acá
> Mercado manda sus comandos por el Kafka compartido, y los lee solo la instancia de Accounting que
> consume de ese bus. Una instancia local con `.compose` **no ve** nada de esta prueba. Por eso la corre
> **quien tiene levantada la instancia oficial en la mesh** (con `/preparar-plataforma`): es la única
> persona que puede leer sus logs, sus métricas y su base.
>
> **La subasta no entra en esta tanda.** No es porque Mercado no la soporte: en su `develop` ya se
> puede ofertar y retirar una oferta (`AuctionBidController`, commits `598b3259` y `b8570a4c`, 22 y
> 23/10). Falta definir y escribir sus casos, que van en una guía aparte.
>
> **No cambia código ni configuración del repo.**

---

## 0. Reglas antes de empezar

- Ejecutar las secciones en orden. Si falla un paso de preparación (sección 1), parar y anotar el fallo
  en el archivo de resultados, sin improvisar un arreglo.
- **Una sola instancia de Accounting en la mesh.** Si no la tenés vos, coordiná en el grupo con quien
  la tiene: o la corre esa persona, o la baja y la levantás vos.
- **Las compras son reales y compartidas:** las monedas que se gastan acá no vuelven. Usá alumnos de
  prueba, nunca la cuenta de una persona que esté cursando.
- **En la base, solo lectura.** Nunca un `UPDATE`, `INSERT` ni `DELETE`: tampoco para "cargar saldo".
  Si un alumno no tiene monedas, se anota y se frena (paso 1.3).
- Las credenciales, cookies y tokens **no van al repo**: ni el archivo de resultados ni un commit los
  llevan.
- Los comandos son para **Git Bash** (en Windows) o una terminal bash, en la máquina donde corre la
  instancia oficial.
- Si algo no sale como dice la columna "Esperado", **no lo arregles**: anotalo tal cual (mensaje, log,
  fila de la base) y seguí con el próximo caso. Arreglarlo le toca a Nacho.

## 1. Preparación

### 1.1 La instancia oficial

```bash
git rev-parse --short HEAD            # el commit que corre la instancia: va al archivo de resultados
curl -s http://localhost:8091/actuator/health        # {"status":"UP"...}
docker ps --format '{{.Names}}' | grep -i accounting # anotá el contenedor del micro y el de MySQL
```

Que el commit sea un `develop` igual o más nuevo que `f3894d27`. Si es más viejo, el resultado no dice
nada de este código: actualizá y volvé a levantar, o anotalo.

Atajos (reemplazá los nombres por los que mostró `docker ps`):

```bash
export APP=<contenedor del micro>
export DB=<contenedor de MySQL>
read -rs -p 'db_password del equipo: ' DB_PASSWORD; echo   # se tipea, no queda en el historial
mysqlc() { docker exec -i -e MYSQL_PWD="$DB_PASSWORD" "$DB" mysql -uaccounting accounting "$@"; }
metricas() { curl -s http://localhost:8091/actuator/prometheus \
  | grep -E '^accounting_(holds_commands|inventory_credit|messaging_dlt)_total'; }
```

La contraseña viaja como variable de entorno del `docker exec` (`MYSQL_PWD`): con `-p` suelto,
`mysql` la pide por pantalla y `docker exec -i`, sin TTY, se queda esperando (lo encontró la corrida
del 25/10). Nunca la escribas en el archivo de resultados.

**Grafana puede estar vacío:** el 25/10 el Prometheus de la plataforma no estaba recolectando (sin red
de Docker, targets `down`). Esta guía no lo necesita, porque `metricas()` lee el actuator de la propia
instancia; si querés mirar el dashboard, avisale antes a quien administra el server.

### 1.2 Flags

Confirmá que están prendidos en la instancia (en su `.env` o en lo que levantó `/preparar-plataforma`):

- [ ] `accounting.messaging.consumers-enabled=true` (`KAFKA_CONSUMERS_ENABLED`): sin esto no lee nada.
- [ ] `app.holds.commands.enabled=true`: los comandos de hold de Mercado.
- [ ] `app.inventory.writer.enabled=true`: la acreditación del ítem.
- [ ] `app.holds.collective.enabled=true`: el cobro en lote (parte B).

Si falta alguno, anotalo y frená.

### 1.3 Datos de prueba

| Dato | Para qué | Cómo |
|---|---|---|
| Un **profesor** asignado a una cohorte | Publicar el ítem y la meta, y cerrarla | Cuenta real de la plataforma |
| **Tres alumnos** matriculados en esa cohorte | A: uno compra; B: los tres aportan | La cuenta en Accounting se abre sola con el `STUDENT_ENROLLED` de Cursos |
| **Monedas** en esas tres cuentas | Pagar | No hay endpoint para cargar saldo: las monedas salen de aprobar desafíos. Acordalo en el grupo antes. **Nunca a mano en la base** |
| Un **ítem a la venta** con stock | A | El profesor lo publica desde el front (Mercado → Catálogo → Publicar) con un precio menor o igual al saldo del alumno |
| Una **meta colectiva** abierta, **con ítem** | B | El profesor la publica (Mercado → Metas → Publicar), con un cierre corto y un objetivo que los tres aportes alcancen. Tiene que dar un ítem: una meta con un beneficio externo no manda ningún `ITEM_CONFIRMED` y B4 no se puede comprobar |

Anotá el `studentId` de cada alumno y el `courseId` (la cohorte). El saldo de cada uno, antes de
empezar:

```bash
mysqlc -e "SELECT student_id, total_balance, reserved_balance FROM student_accounts
           WHERE course_cohort_id = '<courseId>' AND student_id IN ('<alumno1>','<alumno2>','<alumno3>');"
```

Si un alumno no tiene cuenta o tiene `total_balance` 0, anotalo y frená esa parte.

### 1.4 El front

Entrá al front de la plataforma con los usuarios de prueba (o al front local de la mesh, si lo usás).
Una ventana de incógnito por usuario: en la misma ventana, entrar con otro cierra la sesión anterior.

### 1.5 La foto de antes

```bash
metricas > /tmp/metricas-antes.txt; cat /tmp/metricas-antes.txt
```

Y dejá los logs del micro corriendo en otra terminal, filtrando lo que interesa:

```bash
docker logs -f --since 1m "$APP" 2>&1 | grep -E "HOLD_|ITEM_CREDITED|COLLECTIVE_PURCHASE_CONFIRM|CRITICAL|DLT" \
  | tee "$HOME/compra-mesh-$(date +%F).log"
```

El log queda en `$HOME`, **fuera del repo**.

## 2. Parte A — Compra directa

**Tiempo:** el hold de una compra directa dura 300 s. Los pasos 2 a 4 los hace Mercado solo, en
segundos; si tarda más, el hold vence (`HOLD_EXPIRED`) y la confirmación se rechaza con
`INVALID_HOLD_STATE`. Anotalo si pasa.

| # | Qué hacés | Esperado en Accounting |
|---|---|---|
| A1 | El alumno 1 compra el ítem desde el detalle de la oferta | Línea `HOLD_CREATE ... result=SUCCESS`. Anotá el `eventId`, el `holdId` y el `orderId` |
| A2 | (Mercado, solo) acredita el ítem | Línea `ITEM_CREDITED`. El ítem aparece en el inventario del alumno (Economía → Inventario) como disponible |
| A3 | (Mercado, solo) confirma el cobro | Línea `HOLD_CONFIRM ... result=SUCCESS` |
| A4 | Mirás el saldo en el front (Economía) | Bajó exactamente el precio del ítem, y nada queda reservado |

Al terminar, en la base:

```bash
mysqlc -e "SELECT id, order_type, amount, status, release_reason FROM coin_holds WHERE order_id = '<orderId>';"
mysqlc -e "SELECT movement_type, amount, balance_after FROM coins_ledgers WHERE source_reference_id = '<orderId>';"
mysqlc -e "SELECT total_balance, reserved_balance FROM student_accounts
           WHERE course_cohort_id = '<courseId>' AND student_id = '<alumno1>';"
```

| Qué | Esperado |
|---|---|
| El hold | Una fila, `DIRECT_PURCHASE`, `COMMITTED` |
| El ledger | Una fila, `DIRECT_PURCHASE_DEBIT`, con el monto negativo |
| La cuenta | `total_balance` = el de antes menos el precio; `reserved_balance` = el de antes |

## 3. Parte B — Meta colectiva

| # | Qué hacés | Esperado en Accounting |
|---|---|---|
| B1 | Los alumnos 1, 2 y 3 aportan a la meta desde su detalle | Tres líneas `HOLD_CREATE ... result=SUCCESS`, una por alumno. Anotá el `orderId` (es el mismo para los tres) y cada `holdId` |
| B2 | Uno de los alumnos aumenta su aporte | Línea `HOLD_INCREASE ... result=SUCCESS`. Su `reserved_balance` sube solo la diferencia |
| B3 | La meta se cumple (los aportes llegan al objetivo) y se cierra: el profesor la cierra, o vence su plazo | **Una sola** línea `COLLECTIVE_PURCHASE_CONFIRM` para el lote |
| B4 | (Mercado, solo) entrega el ítem | Tres líneas `ITEM_CREDITED`, una por alumno que aportó (misma orden, tres cuentas): Mercado manda un `ITEM_CONFIRMED` por contribuyente (`GoalSettlementService`, leído en su código; confirmarlo en esta corrida) |

Si la meta no tiene forma de aumentar un aporte desde el front, anotá B2 como `NO EJECUTADO` con el
motivo.

Al terminar, en la base:

```bash
mysqlc -e "SELECT h.student_id, h.order_type, h.amount, h.status FROM coin_holds h
           WHERE h.course_id = '<courseId>' AND h.order_id = '<orderId>' ORDER BY h.account_id;"
mysqlc -e "SELECT account_id, movement_type, amount FROM coins_ledgers WHERE source_reference_id = '<orderId>';"
```

| Qué | Esperado |
|---|---|
| Los holds | Tres filas `COLLECTIVE_PURCHASE`, las tres `COMMITTED` |
| El ledger | Tres filas `COLLECTIVE_PURCHASE_DEBIT`, una por alumno, con su aporte en negativo |
| Cada cuenta | `total_balance` bajó en su aporte y `reserved_balance` volvió a como estaba |

## 4. Parte C (opcional) — Meta fallida con devolución

En una **meta nueva**, dos alumnos aportan y la meta vence sin llegar al objetivo (o el profesor la
cancela).

| # | Esperado |
|---|---|
| C1 | Una línea `HOLD_RELEASE ... result=SUCCESS` por aporte, con motivo `COLLECTIVE_GOAL_NOT_REACHED` (o `COLLECTIVE_CANCELLED` si se canceló). Los holds quedan `RELEASED`, **ningún** asiento en `coins_ledgers` y las monedas vuelven al disponible |

## 5. Lo que se mira al final de todo

```bash
metricas > /tmp/metricas-despues.txt
diff /tmp/metricas-antes.txt /tmp/metricas-despues.txt
```

| Qué | Esperado |
|---|---|
| `accounting_holds_commands_total{command="create",result="applied"}` | Subió en 4 (A1 + B1), o en 6 con la parte C |
| `{command="confirm",result="applied"}` | Subió en 1 (A3) |
| `{command="increase",result="applied"}` | Subió en 1 (B2), si se hizo |
| Cualquier serie con `result="rejected"` | No subió |
| `accounting_inventory_credit_total` | Subió en 4 (A2 y los tres de B4) |
| `accounting_messaging_dlt_total` | No apareció ni subió (ningún mensaje al DLT) |

Y que ninguna cuenta haya quedado descuadrada (tiene que salir vacío):

```bash
mysqlc -e "SELECT a.id, a.reserved_balance, COALESCE(SUM(h.amount), 0) AS pending_sum
           FROM student_accounts a LEFT JOIN coin_holds h ON h.account_id = a.id AND h.status = 'PENDING'
           WHERE a.course_cohort_id = '<courseId>'
           GROUP BY a.id, a.reserved_balance HAVING a.reserved_balance <> COALESCE(SUM(h.amount), 0);"
```

Y que no haya respuestas trabadas en el outbox (tiene que salir vacío, o con filas de hace segundos):

```bash
mysqlc -e "SELECT id, event_type, created_datetime FROM outbox_events WHERE published_at IS NULL ORDER BY id;"
```

### 5.1 Si algo falla

| Síntoma | Qué anotar |
|---|---|
| No aparece ninguna línea `HOLD_` | Los flags de 1.2; si Mercado dice que mandó el comando, pedile el `event_id` y buscalo en `processed_events` (`SELECT * FROM processed_events WHERE event_id = '<id>';`) |
| `HOLD_ ... result=REJECTED` | El motivo (`reason=`) de la línea y lo que mostró el front |
| `accounting_messaging_dlt_total` subió | Los tags `topic` y `reason` de esa serie |
| El ítem no aparece en el inventario | Si hubo línea `ITEM_CREDITED` o un `ITEM_CREDIT_FAILED`, y el `reason` |
| Una línea `CRITICAL` | La línea completa, sin datos personales: es lo más grave |

El diagnóstico detallado está en `docs/runbooks/coin-holds.md` y en `docs/known-purchase-failures.md`;
no hace falta leerlos para ejecutar, solo para quien corrige.

## 6. Cerrar

1. Cortá el `docker logs -f` (Ctrl+C) y borrá la contraseña de la terminal: `unset DB_PASSWORD`. La
   instancia **no** la bajes si la usa el resto del equipo.
2. El log de `$HOME` **no va al repo**. Copiá al archivo de resultados solo las líneas que pide la
   sección 7.

---

## 7. Cómo armar el archivo de resultados

Creá un archivo nuevo en esta ruta:

```
docs/runbooks/resultados/compra-mercado-mesh-<AAAA-MM-DD>.md
```

**Reglas del archivo:**
- Copiá la plantilla de abajo tal cual y completá cada `<...>`. No borres secciones: si algo no se pudo
  hacer, escribí `NO EJECUTADO` y el motivo.
- De los ids reales de alumnos y cursos dejá los primeros 8 caracteres y reemplazá el resto con `…`
  (ej. `7c9e6679-…`). `eventId`, `holdId` y `orderId` van completos: son los que sirven para buscar.
- Nunca un token, una cookie, una contraseña ni un header `Cookie:` / `Authorization:`.
- La columna **Resultado** es solo `✅`, `❌` o `⚠️`. `⚠️` es "pasó, pero con algo raro": explicalo en
  "Observaciones".
- Escribí lo que viste, no lo que creés que pasó. Las hipótesis van aparte.

**Para subirlo:** solo toca documentación, así que no hace falta `./mvnw verify`. Una rama desde
`develop` (`fix/docs-resultados-compra-mercado-mesh`), un commit que agregue solo ese archivo y un PR a
`develop` con Nacho como revisor. Con el skill `controlador-rama-destino` confirmás la rama y el destino.

### Plantilla

````markdown
# Resultados: compra directa y meta colectiva con Mercado real (HU104 T06, HU57 T03)

| Dato | Valor |
|---|---|
| Fecha y hora (con zona) | <2026-10-26 10:30 -03:00> |
| Quién ejecutó | <nombre> |
| Commit de Accounting en la instancia oficial | <git rev-parse --short HEAD> |
| Flags de 1.2 | <los cuatro en true / cuál falta> |
| Front usado | <el de la plataforma / el local de la mesh> |
| Alumnos y cohorte | <7c9e6679-…, …> |

## Resumen

| # | Caso | Resultado | Una línea |
|---|---|---|---|
| A1 | Hold de la compra | <✅/❌/⚠️/NO EJECUTADO> | |
| A2 | Ítem acreditado | | |
| A3 | Cobro confirmado | | |
| A4 | Saldo en el front | | |
| A-base | Hold `COMMITTED`, asiento `DIRECT_PURCHASE_DEBIT`, cuenta | | |
| B1 | Tres aportes | | |
| B2 | Aumento de un aporte | | |
| B3 | Cobro en lote | | |
| B4 | Entrega del ítem | | |
| B-base | Tres holds `COMMITTED` y tres asientos `COLLECTIVE_PURCHASE_DEBIT` | | |
| C1 | Meta fallida con devolución | | |
| Final | Métricas, descuadres y outbox (sección 5) | | |

## Detalle por caso

### Caso <A1>
- `eventId`: `<...>`
- `holdId`: `<...>`
- `orderId`: `<...>`
- Línea de log:
  ```
  <línea HOLD_CREATE ...>
  ```
- Lo que mostró el front: <...>

<!-- repetir para cada caso ejecutado -->

## Base
- Saldos antes (1.3):
  ```
  <...>
  ```
- Consultas de la parte A:
  ```
  <...>
  ```
- Consultas de la parte B:
  ```
  <...>
  ```

## Métricas (sección 5)
```
<salida del diff>
```

## Observaciones
<lo que fue distinto de la columna "Esperado", demoras, holds vencidos, lo que mostró Mercado, etc.>

## Hipótesis de quien ejecutó (opcional)
<qué creés que causa cada ❌ o ⚠️>

## Para Nacho: qué revisar
<los casos con ❌ o ⚠️, en orden de gravedad. Primero cualquier `CRITICAL`, descuadre o mensaje al DLT>
````

---

## 8. Para quien lee los resultados (Nacho)

Con el archivo mergeado o en la rama del PR, en Claude Code:

> Leé `docs/runbooks/resultados/compra-mercado-mesh-<fecha>.md` y, para cada caso con ❌ o ⚠️, decime
> la causa probable con referencias al código y proponé el cambio.

| Síntoma | Dónde está |
|---|---|
| No llegó ningún comando | Flags de 1.2, `HoldCommandsInboundHandler`, `InboundEventDispatcher`; en Mercado, `market.messaging.transport` |
| `HOLD_CREATE` rechazado | `HoldTransactionServiceImpl` y el motivo en `HoldRejectionReason` |
| Hold vencido antes de la confirmación | `CoinHoldExpirationScheduler`, `t08.holds.direct_purchase_ttl_seconds` de la organización (300 de fábrica) |
| El ítem no se acreditó | `ItemConfirmedHandlerImpl`, `app.inventory.writer.enabled`; es de Juli |
| El lote no se cobró o se rechazó | `CollectiveChargeProcessor` (`HOLD_SET_MISMATCH`, `BATCH_TOO_LARGE`, `TECHNICAL_FAILURE`) |
| Descuadre de `reserved_balance` | `StudentAccountEntity` (el `CRITICAL` de la cuenta) y `CoinHoldReserves.requireWithinTotal`; es lo más grave: frenar y avisar al equipo |

Con A y B en ✅ se cierran en Taiga HU104 T06 (anotando que la subasta va en una guía aparte) y HU57
T03, con el enlace al archivo. La parte A también sirve para HU57 T04 (el asiento de débito):
avisarle a Flor. Después se anota la prueba en `docs/app_doc/coin-holds-reference.md` y se marca
"ejecutada" el estado de esta guía.
