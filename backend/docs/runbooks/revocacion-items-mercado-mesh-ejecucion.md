# Ejecución: revocación de ítems cuando una compra de Mercado no se completa (Sprint 3, HU126 T14)

> **Estado de esta guía:** armada el 25/10/2026 leyendo `develop` de Accounting (`75d1dd9a`) y de
> Mercado (`72b1102`), y el runbook anterior `docs/runbooks/revocacion-items-mesh.md`. La **parte A se ejecutó el
> 25/10/2026** (Aylen, sobre `f32cc909`) y esta versión incorpora lo que esa corrida encontró; la
> **parte B no se ejecutó**. Si algún comando no anda, anotá el error tal cual y no lo arregles.
>
> **Qué prueba la tarea:** cuando una compra de Mercado no se completa, Mercado manda
> `ITEM_REVOKE_REQUESTED`. Accounting pasa el ítem de esa orden a `REVOKED` (disponible o equipado) y
> contesta `ITEM_REVOKED` con la cantidad real; si el ítem ya se gastó (`CONSUMED`) o está en un
> desafío (`RESERVED`), no lo quita y contesta `ITEM_REVOKE_FAILED`; si la revocación llega antes que
> el ítem, el `ITEM_CONFIRMED` posterior no se acredita y se contesta `ITEM_CREDIT_FAILED` con
> `ORDER_REVOKED`.
>
> **Escenario:**
>
> | Parte | Qué prueba | Contra qué | Necesita a Mercado |
> |---|---|---|---|
> | **A** | **Todo el lado de Accounting**: los 8 casos de la historia, con vos haciendo de Mercado (publicás los mensajes a mano) | Tu instancia **local**, con el Kafka y el MySQL **locales** de `.compose`. No toca la mesh | No |
> | **B** | El circuito de verdad: una compra real de Mercado que falla y Accounting que responde | La **mesh**: Mercado, Kafka y Accounting reales | **Sí** |
>
> La parte A deja verificado lo que depende solo de Accounting. La parte B es lo que pide el nombre de
> la tarea ("con Mercado real") y **hoy no se puede cerrar sin alguien de Mercado**: la pregunta de
> cómo provocar una compra fallida sigue sin respuesta en tpi-market#209 (ver sección 4).
>
> **No cambia código ni configuración del repo.**

---

## 0. Reglas antes de empezar

- Ejecutar las secciones en orden. Si falla un paso de preparación (sección 1), parar y anotar el
  fallo en el archivo de resultados, sin improvisar un arreglo.
- **Parte A, solo local.** Tu instancia consume de un Kafka que **es el de `.compose`
  (`localhost:9094`)**, nunca el de la mesh. Antes de arrancar, comprobá que no tengas cargada una
  variable que lo cambie (paso 1.2). Si apuntás tu instancia al bus compartido, estás leyendo y
  respondiendo mensajes reales de otros equipos.
- **Tu instancia local no se registra en Eureka** (`EUREKA_CLIENT_ENABLED=false`). Si se registra, el
  Gateway le empieza a mandar tráfico real. Si te olvidaste, bajala enseguida y avisá en el grupo.
- **Parte B: una sola instancia de Accounting a la vez en la mesh.** Coordiná en el grupo antes de
  desplegar. Solo se hace con alguien de Mercado conectado.
- Solo escribís en **tu MySQL local** (parte A), que es descartable. En la mesh, todo es de solo
  lectura: no se toca ningún ítem ni `revoked_orders`.
- Las credenciales y cookies **no van al repo**: ni el archivo de resultados ni un commit llevan un
  token, un secreto ni una contraseña.
- Los comandos son para **Git Bash** (en Windows) o una terminal bash, parado en `tpi-accounting/`.
- Si algo no sale como dice la columna "Esperado", **no lo arregles**: anotalo tal cual (mensaje,
  status, log) y seguí.

## 1. Preparación (parte A)

### 1.1 Código y servicios locales

```bash
git checkout develop && git pull
git rev-parse --short HEAD            # anotalo: va al archivo de resultados
cd .compose && docker compose up -d && cd ..
docker ps --format '{{.Names}}' | grep -E 'accounting-(mysql|kafka)'      # tienen que aparecer los dos
```

### 1.2 Levantar la instancia local, consumiendo del Kafka local

```bash
# Que ninguna variable te lleve al bus de la mesh. Las dos tienen que salir vacías:
echo "KAFKA_SERVERS=[$KAFKA_SERVERS] KAFKA_BOOTSTRAP_SERVERS=[$KAFKA_BOOTSTRAP_SERVERS]"
unset KAFKA_SERVERS KAFKA_BOOTSTRAP_SERVERS      # así queda el valor por defecto: localhost:9094

export EUREKA_CLIENT_ENABLED=false          # no registrarse en Eureka (regla 0)
export KAFKA_CONSUMERS_ENABLED=true         # consumir accounting.events: SOLO del Kafka local

./mvnw spring-boot:run -Dspring-boot.run.profiles=dev 2>&1 | tee "$HOME/accounting-revocacion-$(date +%F).log"
```

El perfil `dev` ya trae `app.inventory.writer.enabled`, `app.holds.commands.enabled` y
`app.inventory.queries.enabled` prendidos. El log queda en `$HOME`, **fuera del repo**. En otra
terminal, esperá a que el health responda:

```bash
curl -s http://localhost:8091/actuator/health        # {"status":"UP"...}
```

Confirmá que **no** te registraste en Eureka (no tiene que aparecer el nombre de tu máquina):

```bash
hostname
curl -s http://tpi-plataforma.tail767776.ts.net:8761/eureka/apps/ACCOUNTING-SERVICE | grep -o '<instanceId>[^<]*'
```

### 1.3 Datos de prueba y atajos (solo en tu base local)

```bash
export MSYS_NO_PATHCONV=1      # Git Bash en Windows: que no convierta las rutas /opt/kafka/... del contenedor
export RUN=$(date +%s)         # distingue esta corrida: los ids de evento y de orden salen de acá
export COURSE=44444444-4444-4444-8444-444444444444
export STUDENT=22222222-2222-4222-8222-222222222222       # UUIDs inventados: solo existen en tu base
export BASE=http://localhost:8090/api/accounting
ord() { printf '%08x-1111-4000-8000-%012d' "$RUN" "$1"; }  # ord 1 -> id de la orden 1
mysqlc() { docker exec -i accounting-mysql mysql -uaccounting -paccounting accounting "$@"; }

mysqlc <<SQL
INSERT INTO student_accounts (id, student_id, course_cohort_id, enrollment_id, created_user, last_updated_user)
VALUES (UUID(), '$STUDENT', '$COURSE', UUID(),
        '00000000-0000-0000-0000-000000000000', '00000000-0000-0000-0000-000000000000');
SQL
```

Si el `INSERT` da un error de clave duplicada, la cuenta ya existe de una corrida anterior: seguí.

**Armar un ítem** en un estado dado, para la orden que se le pasa (un ítem por orden y cuenta):

```bash
item() {   # item <n_orden> <AVAILABLE|EQUIPPED|RESERVED|CONSUMED>
  local o; o=$(ord "$1"); local s=$2 rem=1 row=NULL res=NULL con=NULL cdt=NULL
  # Un EQUIPPED necesita fila (chk_inventory_items_equipped_row); el alcance ALL admite PRACTICAL.
  [ "$s" = EQUIPPED ] && row="'PRACTICAL'"
  [ "$s" = RESERVED ] && res="UUID()"
  [ "$s" = CONSUMED ] && { rem=0; con="UUID()"; cdt="NOW(6)"; }
  mysqlc <<SQL
INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,
    applicable_challenge_scope, order_id, status, max_charges, remaining_uses, equipped_row,
    reserved_challenge_id, consumed_challenge_id, consumed_datetime, created_user, last_updated_user)
SELECT UUID(), a.id, UUID(), 'Escudo de prueba', 'SHIELD', 'ABSORB_FAILURE', 'ALL', '$o', '$s', 1, $rem, $row,
       $res, $con, $cdt, '00000000-0000-0000-0000-000000000000', '00000000-0000-0000-0000-000000000000'
FROM student_accounts a WHERE a.student_id = '$STUDENT' AND a.course_cohort_id = '$COURSE';
SQL
}
```

**Hacer de Mercado**: publicar un mensaje en `accounting.events` del Kafka **local**. El sobre es el
común de la plataforma (`event_id`, `event_type`, `event_version`=1, `timestamp`, `producer`,
`payload`), en snake_case, con la key `studentId:courseId`. **Cada tipo va a su tópico**:
`ITEM_REVOKE_REQUESTED` a `accounting.events` y `ITEM_CONFIRMED` a `market.events` (si lo publicás en el
otro, el mensaje se ignora en silencio: sin respuesta, sin fila de idempotencia y sin DLT). El `event_id` sale del número de caso y de
`RUN`: publicar dos veces el mismo número en la misma corrida es **el mismo mensaje repetido** (lo que
pide el caso 3).

```bash
publicar() {   # publicar <n_caso> <event_type> <payload json en una línea> [tópico]
  local ev ts; ev=$(printf '%08x-0000-4000-8000-%012d' "$RUN" "$1"); ts=$(date -u +%Y-%m-%dT%H:%M:%S.000Z)
  echo "event_id: $ev"
  printf '%s|{"event_id":"%s","event_type":"%s","event_version":1,"timestamp":"%s","producer":"market-service","payload":%s}\n' \
    "$STUDENT:$COURSE" "$ev" "$2" "$ts" "$3" |
    docker exec -i accounting-kafka /opt/kafka/bin/kafka-console-producer.sh \
      --bootstrap-server localhost:9094 --topic "${4:-accounting.events}" \
      --property parse.key=true --property key.separator='|'
}
revocar() {    # revocar <n_caso> <n_orden> [motivo]
  publicar "$1" ITEM_REVOKE_REQUESTED "{\"correlation_id\":\"corr-$1\",\"order_id\":\"$(ord "$2")\",\"student_id\":\"$STUDENT\",\"course_id\":\"$COURSE\",\"revoke_reason\":\"${3:-PURCHASE_NOT_COMPLETED}\"}"
}
confirmar() {  # confirmar <n_caso> <n_orden>   (el ITEM_CONFIRMED de Mercado)
  publicar "$1" ITEM_CONFIRMED "{\"student_id\":\"$STUDENT\",\"course_id\":\"$COURSE\",\"order_id\":\"$(ord "$2")\",\"catalog_item_id\":\"$(ord 99)\",\"item_name\":\"Escudo de prueba\",\"item_type\":\"SHIELD\",\"effect\":\"ABSORB_FAILURE\",\"max_charges\":1,\"applicable_challenge_scope\":\"ALL\"}" market.events
}
leer() {       # leer <n_orden>   -> las respuestas de Accounting sobre esa orden
  docker exec accounting-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9094 \
    --topic accounting.events --from-beginning --timeout-ms 8000 --property print.key=true 2>/dev/null |
    grep -E 'ITEM_REVOKED|ITEM_REVOKE_FAILED|ITEM_CREDIT_FAILED' | grep "$(ord "$1")"
}
```

## 2. Parte A — Los 8 casos de Accounting (instancia local)

Después de cada caso esperá unos **5 segundos** (la respuesta sale por el outbox) y corré
`leer <n_orden>`. Anotá lo que pide la sección 6.

| # | Qué se arma | Comando | Esperado |
|---|---|---|---|
| 1 | Ítem **disponible** de la orden 1 | `item 1 AVAILABLE` y `revocar 1 1` | Una respuesta `ITEM_REVOKED` con `revoked_item_count: 1` y `correlation_id: corr-1`. El ítem queda `REVOKED` |
| 2 | Ítem **equipado** de la orden 2 | `item 2 EQUIPPED` y `revocar 2 2` | `ITEM_REVOKED` con `revoked_item_count: 1`. El ítem queda `REVOKED` |
| 3 | **El mismo mensaje repetido** (mismo `event_id`) | `revocar 1 1` otra vez, justo después del caso 1 | Reenvía **la misma respuesta** de antes (mismo `event_id`, `timestamp` y payload): en el tópico quedan dos registros iguales. No cambia nada en la base y la métrica no suma |
| 4 | **Otro pedido** de la orden 1 (otro `event_id`) | `revocar 4 1` | `ITEM_REVOKED` con `revoked_item_count: 0` (no hay nada para quitar, no es un error). **No deja línea de auditoría** |
| 5 | La orden **nunca tuvo ítem** (la revocación llega antes) | `revocar 5 5` | `ITEM_REVOKED` con `revoked_item_count: 0`. Queda una fila en `revoked_orders` para la orden 5 |
| 6 | Llega el `ITEM_CONFIRMED` de esa orden ya revocada | `confirmar 6 5`, después del caso 5 (va a `market.events`) | `ITEM_CREDIT_FAILED` con `reason: ORDER_REVOKED`; el payload trae la orden en `source_reference_id` y no trae `correlation_id`. **No** se crea ningún ítem para la orden 5 |
| 7 | Ítem **reservado** en un desafío | `item 7 RESERVED` y `revocar 7 7` | `ITEM_REVOKE_FAILED` con `reason: ITEM_RESERVED`. El ítem sigue `RESERVED` |
| 8 | Ítem **consumido** | `item 8 CONSUMED` y `revocar 8 8` | `ITEM_REVOKE_FAILED` con `reason: ITEM_ALREADY_CONSUMED`. El ítem sigue `CONSUMED` |
| 9 | **Otro motivo** de revocación | `revocar 9 9 OTRO_MOTIVO` | Se acepta (no se rechaza): `ITEM_REVOKED` con conteo 0, y en `revoked_orders` queda `revoke_reason = OTRO_MOTIVO` |
| 10 | Mensaje **mal formado** (sin `order_id`) | `publicar 10 ITEM_REVOKE_REQUESTED "{\"correlation_id\":\"corr-10\",\"order_id\":\"\",\"student_id\":\"$STUDENT\",\"course_id\":\"$COURSE\",\"revoke_reason\":\"PURCHASE_NOT_COMPLETED\"}"` | **No** hay respuesta. Tras los reintentos (esperá 1 minuto) el mensaje aparece en `accounting.events.DLT` |

En los casos 7 y 8 la respuesta lleva también `message` (una explicación corta en inglés). En el 7
y el 8 anotá además si **quedó una línea de auditoría** (sección 2.2): la historia dice que tiene que
quedar para conciliar con Mercado.

### 2.1 Qué mirar en la base y en las métricas (una vez, al terminar los 10 casos)

```bash
mysqlc -e "SELECT i.order_id, i.status, i.remaining_uses
           FROM inventory_items i JOIN student_accounts a ON a.id = i.account_id
           WHERE a.student_id = '$STUDENT' AND a.course_cohort_id = '$COURSE' ORDER BY i.created_datetime;"
mysqlc -e "SELECT r.order_id, r.revoke_reason, r.event_id
           FROM revoked_orders r JOIN student_accounts a ON a.id = r.account_id
           WHERE a.student_id = '$STUDENT' AND a.course_cohort_id = '$COURSE' ORDER BY r.created_datetime;"
mysqlc -e "SELECT event_id, event_type, source_service FROM processed_events
           WHERE event_type IN ('ITEM_REVOKE_REQUESTED','ITEM_CONFIRMED') ORDER BY processed_at;"
curl -s http://localhost:8091/actuator/prometheus | grep accounting_inventory_revocation
```

Esperado, **si arrancaste la instancia recién** (los contadores empiezan en 0):

| Orden | Estado del ítem | ¿Fila en `revoked_orders`? |
|---|---|---|
| 1 | `REVOKED` | **no** |
| 2 | `REVOKED` | **no** |
| 5 | (no hay ítem) | sí |
| 7 | `RESERVED` | **no** |
| 8 | `CONSUMED` | **no** |
| 9 | (no hay ítem) | sí, con `OTRO_MOTIVO` |

- `revoked_orders` solo se llena cuando la orden **todavía no tiene ítem** (casos 5 y 9): si el ítem existe, queda `REVOKED` y esa marca ya frena un `ITEM_CONFIRMED` tardío. Es por diseño.
- `processed_events`: una sola fila por `event_id`. El repetido del caso 3 no agrega otra. **No hay ninguna fila de `ITEM_CONFIRMED`**: un crédito rechazado (caso 6) no registra idempotencia.
- Métrica `accounting_inventory_revocation_total{result=...}`: `revoked` = 2 (casos 1 y 2),
  `nothing` = 3 (casos 4, 5 y 9), `reserved` = 1 (caso 7), `consumed` = 1 (caso 8). El caso 3 no suma.
- Si algún valor no coincide, **no cuentes cuánto debería ser**: pegá la salida completa.

**Por HTTP** (los headers simulan al Gateway). Un ítem `REVOKED` **no** aparece en lo que ve el alumno
ni en el resumen de equipamiento, y **sí** en el historial del ADMIN con su estado:

```bash
H_ALUMNO=(-H "X-Principal-Type: user" -H "X-User-Id: $STUDENT" -H "X-User-Roles: ALUMNO")
H_ADMIN=(-H "X-Principal-Type: user" -H "X-User-Id: 11111111-1111-4111-8111-111111111111" -H "X-User-Roles: ADMIN")
H_ROADMAP=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS,accounting.account.read")

curl -s "${H_ALUMNO[@]}" "$BASE/courses/$COURSE/accounts/me/items"
curl -s "${H_ROADMAP[@]}" "$BASE/courses/$COURSE/accounts/$STUDENT/equip-summary"
curl -s "${H_ADMIN[@]}" "$BASE/courses/$COURSE/accounts/$STUDENT/items-history"
```

Esperado: las órdenes 1 y 2 **no** salen en los dos primeros (sí salen las órdenes 7 y 8) y **sí**
salen en el historial con `status: REVOKED`.

### 2.2 Auditoría

```bash
LOG="$HOME/accounting-revocacion-$(date +%F).log"
grep "ITEM_REVOKED" "$LOG" | tail -10
mysqlc -e "SELECT action, result, created_datetime FROM audit_entries WHERE action = 'ITEM_REVOKED' ORDER BY created_datetime DESC LIMIT 10;"
```

Esperado (verificado en la corrida del 25/10): 6 líneas `ITEM_REVOKED`. `result=SUCCESS` en los casos 1, 2,
5 y 9 (en el 5 y el 9 con `revokedItems=0`) y `result=REJECTED` en el 7 y el 8. **El caso 4 no deja
línea**: es una orden cuyo ítem ya estaba `REVOKED`. Si falta alguna de las otras 6 o aparece una del
caso 4, anotalo.

## 3. Cerrar la parte A

1. Bajá la instancia local (Ctrl+C en la terminal de `spring-boot:run`).
2. Si querés, bajá `.compose` (`cd .compose && docker compose down`). Sin `-v` se conserva la base;
   con `-v` se borran la cuenta y los ítems de prueba, que es lo mismo.
3. `unset KAFKA_CONSUMERS_ENABLED EUREKA_CLIENT_ENABLED RUN`.
4. El log de `$HOME` **no va al repo**. Copiá al archivo de resultados solo las líneas que pide la
   sección 6, sin tokens.

## 4. Parte B — Con Mercado real en la mesh

**Hoy esta parte no se puede ejecutar sola.** Necesita una compra de Mercado que falle, y en
tpi-market#209 Julieta les preguntó cómo provocarla (21/10) y no hay respuesta escrita. Lo que sigue es
lo que se leyó en el código de `develop` de Mercado; **es lo que se leyó, no un acuerdo**.

### 4.1 Qué hay que confirmar con Mercado antes de empezar

- [ ] **Su instancia de la mesh corre con `market.messaging.transport=kafka`.** Con `mock` (el valor por
      defecto fuera de `prod`) Mercado usa un cliente simulado que **nunca publica**
      `ITEM_REVOKE_REQUESTED` en el bus. Sin esto, la prueba no puede pasar.
- [ ] **Una forma acordada de provocar una compra fallida.** Mercado pide revocar solo si la orden está
      en `ITEM_PROVISION_REQUESTED` o `ITEM_PROVISIONED` y **no es una compra de vidas** (una compra de
      vidas no pide revocación). Lo dispara el rollback de la compra, y en su código se llega por:
      1. el alumno cancela la compra (`POST .../orders/{orderId}/cancel`) mientras está en
         `ITEM_PROVISION_REQUESTED`; esa ventana puede ser muy corta;
      2. un hold liberado o vencido;
      3. el job de plazo de confirmación (cada 15 s, con 90 s de margen) para órdenes que siguen en
         `ITEM_PROVISIONED`.
      No inventar un endpoint de prueba: pedirles cuál usan ellos.
- [ ] **Quién corre las compras** (alguien de Mercado) y con qué alumno y qué ítem.
- [ ] **Qué hace Mercado con un ítem consumido o reservado**: según su respuesta del 21/10 marca la orden
      con `revoke_failed` y deja un log `ERROR` para revisión manual. Confirmar que sigue así.

### 4.2 Del lado de Accounting (quien lo corre)

- [ ] Accounting desplegado en la mesh con `/preparar-plataforma`. **Una sola instancia a la vez**: avisar
      en el grupo antes.
- [ ] Flags prendidos: `accounting.messaging.consumers-enabled=true` (viene de `KAFKA_CONSUMERS_ENABLED`),
      `app.holds.commands.enabled=true`, `app.inventory.writer.enabled=true` y, para mirar los ítems
      por HTTP, `app.inventory.queries.enabled=true`.
- [ ] Grafana abierto en la fila **Inventario**, panel **Revocaciones de ítems**.
- [ ] Un alumno matriculado (la cuenta se abre sola con `STUDENT_ENROLLED`) con **monedas suficientes**,
      y un ítem a la venta en Mercado con stock. Anotar `studentId`, `courseId` y el `order_id` de cada
      caso.

### 4.3 Casos

Cada caso termina en una de las 4 series de `accounting_inventory_revocation_total{result}`. Mínimo
recomendado para cerrar la tarea: **B1, B3 y B4**. Los demás solo si Mercado los arma a pedido.

| # | Situación al llegar la revocación | Respuesta a Mercado | Serie | Cómo dejarlo armado |
|---|---|---|---|---|
| B1 | Ítem `AVAILABLE` (acreditado, compra sin completar) | `ITEM_REVOKED`, `revoked_item_count: 1` | `revoked` | Una compra que falla después de acreditarse el ítem (4.1) |
| B2 | Ítem `EQUIPPED` | `ITEM_REVOKED`, 1 | `revoked` | Como B1 + equipar. **Ojo:** equipar exige hold `COMMITTED`; este caso solo se arma si se apaga `app.inventory.equip.require-confirmed-purchase`, y en una compra real no debería existir |
| B3 | Otro pedido de la misma orden (otro `event_id`) | `ITEM_REVOKED`, 0 | `nothing` | Segundo pedido tras B1 |
| B4 | La orden nunca tuvo ítem | `ITEM_REVOKED`, 0 | `nothing` | Revocar antes de `ITEM_CONFIRMED` |
| B5 | Llega `ITEM_CONFIRMED` de una orden ya revocada | `ITEM_CREDIT_FAILED`, `ORDER_REVOKED` | no suma | Después de B4 |
| B6 | Ítem `RESERVED` (en un desafío en curso) | `ITEM_REVOKE_FAILED`, `ITEM_RESERVED` | `reserved` | Iniciar un desafío con el ítem equipado |
| B7 | Ítem `CONSUMED` | `ITEM_REVOKE_FAILED`, `ITEM_ALREADY_CONSUMED` | `consumed` | Cerrar ese desafío con el ítem listado |

El reenvío del **mismo** mensaje (caso 3 de la parte A) no se puede forzar desde Mercado: ya lo cubre la
parte A. Los casos B2, B6 y B7 necesitan un ítem ya pagado, que Mercado **no debería** mandar a revocar
en una compra real: sirven para probar el borde y se arman a pedido, avisando a Mercado de que es una
prueba.

### 4.4 Qué mirar en cada caso

- **Grafana:** la serie esperada sube en 1 (y solo esa).
- **Auditoría (`accounting.audit`):** línea `ITEM_REVOKED` con `result=SUCCESS` (B1 y B2) o `REJECTED`
  (B6 y B7). Guardar `eventId`, `revokeReason` y `revokedItems`.
- **Respuesta:** el `ITEM_REVOKED` / `ITEM_REVOKE_FAILED` sale por `accounting.events` con el
  `correlation_id` del pedido y la key `studentId:courseId`.
- **DLT:** `accounting.events.DLT` y `market.events.DLT` sin mensajes nuevos.
- **Base de la instancia que corre en la mesh** (solo lectura): las mismas tres consultas de 2.1, con el
  `account_id` y el `order_id` del caso.
- **Por HTTP:** un ítem `REVOKED` no aparece en `GET .../accounts/me/items` y sí en
  `GET .../accounts/{studentId}/items-history` (ADMIN), con su estado.
- **Del lado de Mercado** (pedírselo a quien corre la compra): la orden queda cancelada y, en B6 y B7,
  marcada con `revoke_failed`.

### 4.5 Si algo falla

| Síntoma | Qué revisar |
|---|---|
| No hay respuesta de Accounting | `consumers-enabled` y `app.inventory.writer.enabled`; que el mensaje esté en snake_case; `accounting.events.DLT` |
| Mercado nunca publica la revocación | Que su `market.messaging.transport` no sea `mock`; que la orden esté en `ITEM_PROVISION_REQUESTED` o `ITEM_PROVISIONED`; que no sea una compra de vidas |
| Mensaje en el DLT | Mal formado: falta `order_id`, `student_id`, `course_id` o `revoke_reason`, o un id de más de 36 caracteres |
| La serie no se mueve | Mirar el panel con el `job` correcto; el contador se cuenta después del commit |
| `ITEM_REVOKE_FAILED` inesperado | El ítem estaba en un desafío o ya se gastó: conciliar a mano con Mercado (es justo lo que miden `reserved` y `consumed`) |

---

## 5. Cómo armar el archivo de resultados

Creá un archivo nuevo en esta ruta (si la carpeta `resultados/` no existe, creala):

```
docs/runbooks/resultados/revocacion-items-mercado-mesh-<AAAA-MM-DD>.md
```

**Reglas del archivo:**
- Copiá la plantilla de abajo tal cual y completá cada `<...>`. No borres secciones: si algo no se
  pudo hacer, escribí `NO EJECUTADO` y el motivo (la parte B puede quedar entera así).
- Los mensajes de Kafka y los cuerpos van completos, en un bloque de código. Los ids de la parte A son
  inventados y pueden ir tal cual. En la parte B, de los ids reales de alumno y curso dejá los primeros
  8 caracteres y reemplazá el resto con `…`. `event_id`, `order_id` y `correlation_id` van completos.
- Nunca un token, una cookie, un secreto ni un header `Authorization:`.
- La columna **Resultado** es solo `✅`, `❌` o `⚠️`. `⚠️` es "pasó, pero con algo raro": explicalo en
  "Observaciones".
- Escribí lo que viste, no lo que creés que pasó. Las hipótesis van aparte.

### Plantilla

````markdown
# Resultados: revocación de ítems de Mercado (HU126 T14)

| Dato | Valor |
|---|---|
| Fecha y hora (con zona) | <2026-10-25 10:30 -03:00> |
| Quién ejecutó | <nombre> |
| Commit de `develop` en la instancia local | <git rev-parse --short HEAD> |
| ¿La instancia local se registró en Eureka? | <no / sí (y qué se hizo)> |
| `KAFKA_SERVERS` al arrancar | <vacío (localhost:9094) / otro (¡avisar!)> |
| Parte B: quién de Mercado, y su `market.messaging.transport` | <nombre y valor / NO EJECUTADO> |

## Resumen

| # | Caso | Resultado | Una línea |
|---|---|---|---|
| 1 | Ítem disponible → `ITEM_REVOKED` 1 | <✅/❌/⚠️> | <...> |
| 2 | Ítem equipado → `ITEM_REVOKED` 1 | | |
| 3 | Mismo mensaje repetido → misma respuesta, sin cambios | | |
| 4 | Otro pedido de la misma orden → conteo 0 | | |
| 5 | Orden sin ítem → conteo 0 y orden marcada | | |
| 6 | `ITEM_CONFIRMED` de orden revocada → `ORDER_REVOKED` | | |
| 7 | Ítem reservado → `ITEM_REVOKE_FAILED` `ITEM_RESERVED` | | |
| 8 | Ítem consumido → `ITEM_REVOKE_FAILED` `ITEM_ALREADY_CONSUMED` | | |
| 9 | Otro motivo → se acepta | | |
| 10 | Mensaje mal formado → DLT, sin respuesta | | |
| A-HTTP | Un ítem `REVOKED` no se ve en `me/items` ni en `equip-summary`; sí en `items-history` | | |
| A-MET | Métricas `revoked`=2, `nothing`=3, `reserved`=1, `consumed`=1 | | <valores reales> |
| A-AUD | Auditoría `ITEM_REVOKED` (SUCCESS en 1, 2, 5 y 9; REJECTED en 7 y 8; ninguna en el 4) | | |
| B1 | Mercado real: ítem disponible revocado | <✅/❌/NO EJECUTADO> | |
| B3 | Mercado real: segundo pedido, conteo 0 | | |
| B4 | Mercado real: orden sin ítem | | |
| B2/B5/B6/B7 | Otros casos con Mercado | | |

## Detalle por caso

### Caso <n>
- Comando: `<...>`
- `event_id` publicado: `<...>`
- Respuesta encontrada con `leer` (completa):
  ```json
  <mensaje>
  ```
- Estado del ítem antes y después: `<...>` → `<...>`
- Serie de la métrica que subió: `<...>`
- ¿Coincide con "Esperado"? <sí/no, y qué difiere>

<!-- repetir para cada caso ejecutado -->

## Base y métricas (2.1)
```
<salida de las tres consultas SQL y del grep de la métrica>
```

## Auditoría (2.2)
```
<líneas ITEM_REVOKED del log y del SELECT de audit_entries>
```

## DLT (caso 10)
- ¿Apareció el mensaje en `accounting.events.DLT`? <sí/no, y cuánto tardó>

## Parte B
<si se ejecutó: por caso, `order_id`, `event_id` del pedido y de la respuesta, serie que subió, línea de
auditoría y lo que informó Mercado. Si no, `NO EJECUTADO` y el motivo.>

## Observaciones
<lo que fue distinto de la columna "Esperado", demoras de la respuesta, lo que pareció raro.>

## Hipótesis de quien ejecutó (opcional)
<qué creés que causa cada ❌ o ⚠️. Es solo una ayuda: no reemplaza los datos de arriba>

## Para Juli: qué revisar
<los casos con ❌ o ⚠️, en orden de gravedad. Primero 1, 2, 6, 7 y 8>
````

---

## 6. Para quien lee los resultados (Juli)

Con el archivo mergeado o en la rama del PR, en Claude Code:

> Leé `docs/runbooks/resultados/revocacion-items-mercado-mesh-<fecha>.md` y, para cada caso con ❌ o
> ⚠️, decime la causa probable con referencias al código y proponé el cambio.

Dónde mirar según el síntoma:

| Síntoma | Dónde está |
|---|---|
| Nunca responde | `ItemRevokeInboundHandler` (`@ConditionalOnProperty app.inventory.writer.enabled`) y `accounting.messaging.consumers-enabled` |
| Caso 1 o 2: el ítem no queda `REVOKED` | `ItemRevocationServiceImpl` y `ItemRevokeRequestedHandlerImpl` |
| Caso 3 duplica la respuesta o la métrica | La idempotencia por `event_id` (`processed_events`) en `ItemRevokeRequestedHandlerImpl` |
| Caso 6 acredita un ítem | `ItemConfirmedHandlerImpl` y `RevokedOrderRepository` (`revoked_orders`, único por cuenta y orden) |
| Caso 7 u 8 quita el ítem | `ItemRevocationServiceImpl` (estados `RESERVED` y `CONSUMED`) |
| Un ítem `REVOKED` sigue viéndose | `InventoryQueryServiceImpl` y `InventoryItemRepository.findViewsByAccountId` |
| El mensaje mal formado no va al DLT | `ItemRevokeInboundHandler.require` y `KafkaMessagingConfig` (reintentos y DLT) |
| Métrica en 0 | `InventoryMetrics.REVOCATION` (`accounting.inventory.revocation`) |
| Parte B: Mercado no publica | `OutboxItemRevokeClient` y `market.messaging.transport` en Mercado; `PurchaseRollbackServiceImpl` |

Cuando los 10 casos de la parte A den ✅, **el lado de Accounting de HU126 está verificado**. HU126 T14
(#9428) dice "con Mercado real": recién con B1, B3 y B4 en ✅ se marca la tarea en Taiga, con el enlace
al archivo, y se saca la marca "Borrador, sin ejecutar" de `docs/runbooks/revocacion-items-mesh.md`.
Mientras Mercado no responda cómo provocar la compra fallida, conviene dejar en Taiga la parte A como
evidencia y pedir en tpi-market#209 que alguien de Mercado corra la parte B.
