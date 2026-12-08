# Ejecución: el resumen de equipamiento (`equip-summary`) exige el scope de lectura de cuentas y Roadmap lo consulta con su token (Sprint 3, HU62b T03)

> **Estado de esta guía:** armada el 25/10/2026 leyendo `develop` de Accounting (`75d1dd9a`), de
> Roadmap (`cbc01c8`) y el registro de la plataforma. La **parte A se ejecutó el 25/10/2026**
> (Aylen, sobre `f32cc909`) y esta versión incorpora lo que esa corrida encontró; las **partes B y C no se
> ejecutaron** (hace falta la sesión de un alumno real). Si algún comando no anda, anotá el error tal cual
> y no lo arregles.
>
> **Qué prueba la tarea:** HU62b pide que `GET .../accounts/{studentId}/equip-summary` exija el
> scope de servicio con el que Roadmap lo consulta, y que un pedido sin ese scope reciba `403`.
>
> **Dato que cambia cómo leer los resultados:** el scope que el endpoint exige hoy es
> `accounting.account.read`, que es un scope **de lectura de cuentas, no exclusivo de Roadmap**. En el
> registro de la plataforma (`tpi-system-compose`, `registry/generated/clients.txt`) lo tienen
> `roadmap-service`, `market-service`, `backoffice-service` y `notifications-service`. Por eso la
> historia dice "solo Roadmap", pero el código deja pasar a cualquier servicio con ese scope. No es un
> error de la corrida: es lo que hay que registrar (caso 12).
>
> **Escenario:** Accounting corre **en la máquina de quien ejecuta** (instancia local, con su propio
> MySQL) y la parte B usa la plataforma oficial. Los resultados quedan en un archivo que Juli lee
> después.
>
> | Parte | Qué prueba | Contra qué |
> |---|---|---|
> | **A** | Quién puede leer el resumen: servicio con y sin scope, ADMIN, alumno propio y ajeno, sin identidad | La instancia **local**, con los headers que pondría el Gateway, puestos a mano |
> | **B** | Que Roadmap, con su **token técnico real**, recibe el resumen de Accounting | La mesh: Roadmap oficial → Gateway → Accounting oficial |
> | **C** (opcional) | El mismo resumen pidiendo como alumno **por el Gateway** | La instancia **oficial** de Accounting |
>
> Tu instancia local **no** recibe tráfico del Gateway: el Gateway rutea a la instancia registrada en
> Eureka, que es la oficial. Por eso en la parte A se simula el Gateway con headers. Lo único que
> prueba "el token de Roadmap" de verdad es la parte B.
>
> **No cambia código ni configuración del repo.**

---

## 0. Reglas antes de empezar

- Ejecutar las secciones en orden. Si falla un paso de preparación (sección 1), parar y anotarlo en el
  archivo de resultados, sin improvisar un arreglo.
- Las partes A y B no necesitan que vos hagas login. La parte B y la C necesitan la sesión de un
  alumno real, y esa sesión pasa por un 2FA cuyo código llega al correo del alumno (sección 4,
  paso 1).
- **Tu instancia local no se registra en Eureka.** Si se registra, el Gateway le empieza a mandar
  tráfico real de la plataforma, y tu base no es la oficial. Lo evita `EUREKA_CLIENT_ENABLED=false`
  (paso 1.2). Si te olvidaste y se registró, bajala enseguida y avisá en el grupo.
- **Tu instancia no consume del bus compartido.** `KAFKA_CONSUMERS_ENABLED` queda en `false`. Nunca
  apuntes `KAFKA_SERVERS` a la mesh.
- Solo vas a escribir en **tu MySQL local** de `.compose`, que es descartable (paso 1.3). En la
  plataforma todo es de solo lectura.
- Las credenciales de los usuarios y sus cookies son de prueba y pueden pasarse por el chat. Igual
  **no van al repo**: ni el archivo de resultados ni un commit llevan una cookie, un token, el
  `APP_CLIENT_SECRET` ni una contraseña.
- Los comandos son para **Git Bash** (en Windows) o una terminal bash, parado en `tpi-accounting/`.
- Si algo no sale como dice la columna "Esperado", **no lo arregles**: anotalo tal cual (status,
  cuerpo, log) y seguí con el próximo caso.

## 1. Preparación

### 1.1 Código y base local

```bash
git checkout develop && git pull
git rev-parse --short HEAD            # anotalo: va al archivo de resultados
cd .compose && docker compose up -d && cd ..
```

Eso levanta el MySQL (`accounting-mysql`, usuario y clave `accounting`, que son de desarrollo y no
son secretos) y el Kafka local.

### 1.2 Levantar la instancia local

Usá la misma configuración con la que ya llamás a la plataforma. Si ya tenés cargadas `GATEWAY_URL`,
`APP_CLIENT_ID` y `APP_CLIENT_SECRET` en tu terminal o en tu IDE, no las vuelvas a cargar. Si no:

```bash
export GATEWAY_URL=http://tpi-plataforma.tail767776.ts.net:8080   # el Gateway oficial
export APP_CLIENT_ID=accounting-service
export APP_CLIENT_SECRET=<el secret del cliente accounting-service>
```

Probá que tu máquina llega al Gateway (tiene que dar `200`):

```bash
curl -s -o /dev/null -w '%{http_code}\n' "$GATEWAY_URL/api/accounting/public/ping"
```

Ese ping lo responde la instancia **oficial**, no la tuya: solo confirma que llegás a la
plataforma. Si no llegás, frená y anotalo.

Si tu máquina no tiene Tailscale (por ejemplo, Windows sin el cliente instalado), este ping solo sirve
para confirmar que llegás a la plataforma: podés hacerlo por el edge de `front-local` (sidecar
`tailscale` + `nginx`, `http://localhost:3000`), que sale al mismo Gateway oficial, y anotarlo en el
archivo de resultados. La parte A pega directo a `localhost:8090` y no lo necesita.

Arrancá la instancia:

```bash
export EUREKA_CLIENT_ENABLED=false          # no registrarse en Eureka (regla 0)
export KAFKA_CONSUMERS_ENABLED=false        # no consumir del bus (regla 0)
# El perfil dev ya trae app.inventory.queries.enabled=true: es lo que deja leer equip-summary.

./mvnw spring-boot:run -Dspring-boot.run.profiles=dev 2>&1 | tee "$HOME/accounting-local-$(date +%F).log"
```

El log queda en `$HOME`, **fuera del repo**. En otra terminal, esperá a que el health responda:

```bash
curl -s http://localhost:8091/actuator/health        # {"status":"UP"...}
```

Confirmá que **no** te registraste en Eureka. La lista de instancias de `ACCOUNTING-SERVICE` no tiene
que mostrar el nombre de tu máquina (`hostname`), solo la instancia oficial:

```bash
hostname
curl -s http://tpi-plataforma.tail767776.ts.net:8761/eureka/apps/ACCOUNTING-SERVICE | grep -o '<instanceId>[^<]*'
```

Si aparece tu máquina, bajá la instancia ya mismo y revisá `EUREKA_CLIENT_ENABLED`.

### 1.3 Datos de prueba (solo en tu base local)

La consulta devuelve el resumen de una cuenta, así que hace falta una. **Esto es solo en tu MySQL de
`.compose`**: nunca en la base de la plataforma.

```bash
export COURSE=44444444-4444-4444-8444-444444444444
export ALUMNO_ID=22222222-2222-4222-8222-222222222222     # UUIDs inventados: solo existen en tu base
export OTRO_ID=66666666-6666-4666-8666-666666666666       # otro alumno, sin cuenta
export ADMIN_ID=11111111-1111-4111-8111-111111111111
export PROF_ID=33333333-3333-4333-8333-333333333333
export SIN_CUENTA=55555555-5555-4555-8555-555555555555
docker exec -i accounting-mysql mysql -uaccounting -paccounting accounting <<SQL
INSERT INTO student_accounts (id, student_id, course_cohort_id, enrollment_id, created_user, last_updated_user)
VALUES (UUID(), '$ALUMNO_ID', '$COURSE', UUID(),
        '00000000-0000-0000-0000-000000000000', '00000000-0000-0000-0000-000000000000');
SQL
```

Si el `INSERT` da un error de clave duplicada, la cuenta ya existe de una corrida anterior: seguí.

### 1.4 Atajo para los pedidos de la parte A

En la parte A se llama directo a `localhost:8090`, con los headers que pondría el Gateway. Los scopes
viajan en `X-Service-Scopes`, separados por coma. `MS` es el rol "es un servicio"; el resto son
scopes. `roadmap-service` es el client id de Roadmap en el registro de la plataforma.

```bash
export BASE=http://localhost:8090/api/accounting

# caso <n> <quién> <studentId>
caso() {
  # En bash, "local a=$1 b=$a" no ve a "a": por eso rid va en su propia línea.
  local n=$1 who=$2 sid=$3
  local rid="t03-caso-$n-$(date +%s)"
  local url="$BASE/courses/$COURSE/accounts/$sid/equip-summary"
  local h=(-H "X-Request-Id: $rid")
  case $who in
    SERVICIO_ROADMAP)    h+=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS,accounting.account.read") ;;
    SERVICIO_SIN_SCOPE)  h+=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS") ;;
    SERVICIO_OTRO_SCOPE) h+=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS,accounting.reservation.write") ;;
    SERVICIO_ROL_FALSO)  h+=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS,ROLE_ADMIN,accounting.account.read") ;;
    SERVICIO_Y_USUARIO)  h+=(-H "X-Principal-Type: service" -H "X-Service-Id: roadmap-service" -H "X-Service-Scopes: MS,accounting.account.read" -H "X-User-Id: $ADMIN_ID") ;;
    SERVICIO_MERCADO)    h+=(-H "X-Principal-Type: service" -H "X-Service-Id: market-service" -H "X-Service-Scopes: MS,accounting.account.read") ;;
    ADMIN)               h+=(-H "X-Principal-Type: user" -H "X-User-Id: $ADMIN_ID"  -H "X-User-Roles: ADMIN") ;;
    ALUMNO)              h+=(-H "X-Principal-Type: user" -H "X-User-Id: $ALUMNO_ID" -H "X-User-Roles: ALUMNO") ;;
    PROFESOR)            h+=(-H "X-Principal-Type: user" -H "X-User-Id: $PROF_ID"   -H "X-User-Roles: PROFESOR") ;;
    NADIE) ;;
  esac
  echo "X-Request-Id: $rid"
  curl -s -i "${h[@]}" "$url"; echo
}
```

## 2. Parte A — Quién puede leer el resumen (instancia local)

Después de cada caso, anotá lo que pide la sección 6 del archivo de resultados.

| # | Comando | Esperado |
|---|---|---|
| 1 | `caso 1 SERVICIO_ROADMAP "$ALUMNO_ID"` | `200`, cuerpo en snake_case con `current_lives`, `reserved_lives`, `available_balance` e `items`. `items` vacío (`[]`) es correcto: la cuenta de prueba no tiene ítems |
| 2 | `caso 2 SERVICIO_SIN_SCOPE "$ALUMNO_ID"` | `403`, `Content-Type: application/problem+json`, `request_id` = el `X-Request-Id` del caso. **Es el caso central de HU62b (CA2)**. Anotá `code` y `error` |
| 3 | `caso 3 SERVICIO_OTRO_SCOPE "$ALUMNO_ID"` | `403`, con el mismo cuerpo que el caso 2: tener *otro* scope no alcanza |
| 4 | `caso 4 SERVICIO_ROL_FALSO "$ALUMNO_ID"` | `401`: un scope escrito como rol (`ROLE_ADMIN`) hace que el filtro descarte la identidad. Anotá el cuerpo |
| 5 | `caso 5 SERVICIO_Y_USUARIO "$ALUMNO_ID"` | `401`: un servicio no puede traer headers de usuario. Anotá el cuerpo |
| 6 | `caso 6 NADIE "$ALUMNO_ID"` | `401`, `application/problem+json`, `code` = `UNAUTHENTICATED`, con `request_id` |
| 7 | `caso 7 ADMIN "$ALUMNO_ID"` | `200`, el mismo cuerpo que el caso 1 |
| 8 | `caso 8 ALUMNO "$ALUMNO_ID"` | `200`: el alumno lee **su propio** resumen |
| 9 | `caso 9 ALUMNO "$OTRO_ID"` | `403`, **no** `404`: la autorización se resuelve antes de buscar la cuenta, así que un alumno no puede ni saber si la de otro existe |
| 10 | `caso 10 PROFESOR "$ALUMNO_ID"` | `403` |
| 11 | `caso 11 SERVICIO_ROADMAP "$SIN_CUENTA"` | `404` con `error` = `ACCOUNT_NOT_FOUND` (exacto) y `code` = `ACCOUNTING_ACCOUNT_NOT_FOUND`. Roadmap reconoce "cuenta ausente" si **`error` o `code`** es exactamente `ACCOUNT_NOT_FOUND`, así que alcanza con que lo traiga `error` |
| 12 | `caso 12 SERVICIO_MERCADO "$ALUMNO_ID"` | `200` según el código de hoy (Mercado también tiene `accounting.account.read` en el registro). **No es una falla de la corrida**, pero no cumple el "solo Roadmap" de la historia: anotalo en "Observaciones" |

**En los casos 2, 3 y 6**, revisá que el cuerpo tenga **todos** estos campos: `type`, `title`,
`status`, `detail`, `instance`, `code`, `params`, `errors`, `timestamp`, `error`, `message`, `path`,
`request_id` y `validation_errors`. Anotá los que falten.

### 2.1 Qué buscar en el log

Los rechazos de identidad dejan una línea fija, sin el valor del header:

```bash
LOG="$HOME/accounting-local-$(date +%F).log"
grep "Gateway identity headers rejected" "$LOG" | tail -5
```

Esperado: una línea `service scope shaped like a role` (caso 4) y otra `service principal with user
headers` (caso 5). Los casos 2, 3, 9 y 10 se rechazan por permisos, no por identidad, y no tienen que
aparecer acá.

### 2.2 Si el endpoint da 404 en todos los casos

Probablemente está apagado. En el perfil base `app.inventory.queries.enabled` es `false`; en `dev` y
`prod` es `true`. Confirmá que arrancaste con `-Dspring-boot.run.profiles=dev`.

## 3. Parte B — Roadmap consulta el resumen con su token técnico

Esta es la prueba de verdad de la tarea. Roadmap oficial, cuando un alumno abre su inventario, pide
el resumen a Accounting **por el Gateway con un token técnico** (audience y scope vienen de su
configuración, `app.clients.inventory.token-audience` y `token-scope`, sin valor por defecto). Si
Accounting acepta ese token, Roadmap devuelve el inventario con `stale: false`.

**Necesitás:**
- La sesión de un **alumno real** (paso 1 de la sección 4), matriculado en un curso donde ya tenga
  cuenta de Accounting (se abre sola al matricularse).
- Que **Roadmap y Accounting oficiales** corran un `develop` igual o más nuevo que el del paso 1.1
  (preguntale a quien los tiene; si no, el resultado no dice nada de este código).
- Un `courseId` de ese alumno. Pedíselo a quien coordina la prueba, o sacalo de la URL del front
  (`?course=`).

```bash
export GATEWAY_URL=http://tpi-plataforma.tail767776.ts.net:8080
export COURSE_REAL=<courseId del alumno>
export FU_ALUMNO=<fu_at del alumno>      # ver sección 4, paso 1

rid="t03-roadmap-$(date +%s)"; echo "X-Request-Id: $rid"
curl -s -i -H "X-Request-Id: $rid" -b "fu_at=$FU_ALUMNO" "$GATEWAY_URL/api/roadmap/courses/$COURSE_REAL/inventory"
```

Esperá unos **4 segundos** después del 2FA antes del primer pedido: el Gateway cachea el estado de
la sesión 3 segundos y antes de eso responde un `401` que no es una falla.

**Cómo leer la respuesta.** Roadmap guarda el resumen 30 segundos: para una segunda muestra
esperá más de 35 s. Y distingue entre "Accounting no respondió" y "Accounting rechazó el pedido":

| Lo que ves | Qué significa | Resultado |
|---|---|---|
| `200` con `"stale": false` y `retrieved_at` de hace segundos | Accounting **aceptó** el token de Roadmap y devolvió el resumen | ✅ |
| `200` con `"stale": true` y un `notice` | Accounting no respondió y Roadmap muestra el último dato guardado. **No prueba nada** del token | ⚠️ repetir cuando Accounting responda |
| `502` | Accounting respondió un `4xx` a Roadmap (`401` o `403`): es el síntoma de que falta el scope o la audience del token | ❌ |
| `404` con `inventory.account-not-found` | Ese alumno no tiene cuenta en ese curso | ⚠️ elegir otro curso |
| `503` | Accounting no respondió y Roadmap no tenía dato guardado | ⚠️ repetir |
| `403` | El alumno no está matriculado en ese curso (lo dice Roadmap, antes de llamar a Accounting) | ⚠️ elegir otro curso |

El cuerpo del `200` tiene que traer `course_id`, `student_id`, `current_lives`, `reserved_lives`,
`free_lives`, `available_balance`, `items`, `stale`, `retrieved_at` y `notice`. Cada elemento de
`items` trae `item_instance_id`, `catalog_item_id`, `item_name`, `item_type`, `item_effect`,
`applicable_challenge_scope`, `status`, `max_charges` y `remaining_uses`.

Si dio `502`, pedile a quien tiene los logs de Roadmap que busque la línea `Accounting rechazó las
credenciales o permisos de Roadmap` (trae el `status`, el `error` y el `request_id` que respondió
Accounting) y pasale a quien tiene los de Accounting ese `request_id`. Eso dice qué scope le faltó.

**Lo que esta parte NO demuestra:** que un pedido de Roadmap *sin* scope reciba `403`. Eso solo se ve
en la parte A (caso 2), porque no se puede quitar el scope al token real sin tocar la configuración
de Roadmap.

## 4. Parte C (opcional) — El resumen pidiendo como alumno, por el Gateway

Solo si se cumplen las dos cosas:
- quien tiene la instancia oficial de Accounting está de acuerdo y confirma que corre un `develop`
  igual o más nuevo que el del paso 1.1;
- hay una sesión de alumno real (paso 1).

Es solo lectura. El `studentId` del alumno sale de la respuesta de la parte B (`student_id`).

1. **Conseguir la sesión del alumno.** El login pasa por un 2FA cuyo código llega al correo del
   usuario, así que no se puede completar sin quien recibe ese correo. Pedile por el chat a quien
   coordina la prueba el **valor de la cookie `fu_at`**. Para sacarlo, esa persona entra con el
   usuario al front de la plataforma, completa el 2FA y lo copia de DevTools → Application/Storage →
   Cookies, en una ventana de incógnito. Las cookies vencen: hacé las partes B y C apenas lleguen.

2. Los pedidos:

```bash
export STUDENT_REAL=<student_id que devolvió la parte B>
export OTRO_REAL=<cualquier otro UUID, ej. $OTRO_ID>
URL="$GATEWAY_URL/api/accounting/courses/$COURSE_REAL/accounts"
gcaso() { local rid="t03-gw-$1-$(date +%s)"; echo "X-Request-Id: $rid"
          if [ -z "$3" ]; then curl -s -i -H "X-Request-Id: $rid" "$2"
          else curl -s -i -H "X-Request-Id: $rid" -b "fu_at=$3" "$2"; fi; echo; }
```

| # | Comando | Esperado |
|---|---|---|
| G1 | `gcaso 1 "$URL/$STUDENT_REAL/equip-summary" "$FU_ALUMNO"` | `200` con el resumen (el alumno lee el suyo) |
| G2 | `gcaso 2 "$URL/$OTRO_REAL/equip-summary" "$FU_ALUMNO"` | `403` `application/problem+json`, `request_id` = el `X-Request-Id` mandado |
| G3 | `gcaso 3 "$URL/$STUDENT_REAL/equip-summary"` | `401`. Anotá **quién** respondió: el Gateway (su propio cuerpo) o Accounting (`problem+json` con `code` = `UNAUTHENTICATED`) |

Si el Gateway responde `404` en G1, anotá que esa ruta no está publicada hacia afuera y quién lo
dijo. Si la sesión vence (un `200` pasa a `401`), pedí una cookie nueva y anotalo como "sesión
vencida", no como falla. No reintentes en loop.

## 5. Cerrar

1. Bajá la instancia local (Ctrl+C en la terminal de `spring-boot:run`).
2. Si querés, bajá `.compose` (`cd .compose && docker compose down`). Sin `-v` se conserva la base;
   con `-v` se borra la cuenta de prueba del paso 1.3, que es lo mismo.
3. Cerrá la terminal o borrá las variables: `unset APP_CLIENT_SECRET FU_ALUMNO`.
4. El log de `$HOME` **no va al repo**. Copiá al archivo de resultados solo las líneas que pide la
   sección 6, sin tokens.

---

## 6. Cómo armar el archivo de resultados

Creá un archivo nuevo en esta ruta (si la carpeta `resultados/` no existe, creala):

```
docs/runbooks/resultados/equip-summary-scope-roadmap-mesh-<AAAA-MM-DD>.md
```

**Reglas del archivo:**
- Copiá la plantilla de abajo tal cual y completá cada `<...>`. No borres secciones: si algo no se
  pudo hacer, escribí `NO EJECUTADO` y el motivo.
- Los cuerpos de respuesta van completos, en un bloque ```` ```json ````. Los ids de la parte A son
  inventados y pueden ir tal cual. En las partes B y C, de los ids reales de alumno y curso dejá los
  primeros 8 caracteres y reemplazá el resto con `…` (ej. `7c9e6679-…`). `request_id` va completo.
- Nunca un token, una cookie, el client secret ni un header `Cookie:` / `Authorization:`. Si `curl -i`
  los mostró, borralos antes de pegar.
- La columna **Resultado** es solo `✅`, `❌` o `⚠️`. `⚠️` es "pasó, pero con algo raro": explicalo en
  "Observaciones".
- Escribí lo que viste, no lo que creés que pasó. Las hipótesis van aparte.

### Plantilla

````markdown
# Resultados: equip-summary con el scope de lectura y el token de Roadmap (HU62b T03)

| Dato | Valor |
|---|---|
| Fecha y hora (con zona) | <2026-10-25 10:30 -03:00> |
| Quién ejecutó | <nombre> |
| Commit de `develop` en la instancia local | <git rev-parse --short HEAD> |
| Ping al Gateway oficial (1.2) | <200 / otro> |
| ¿La instancia local se registró en Eureka? | <no / sí (y qué se hizo)> |
| Partes B y C: commit de Accounting y de Roadmap oficiales | <lo que informó quien los tiene / NO EJECUTADO> |

## Resumen

| # | Caso | Resultado | Una línea |
|---|---|---|---|
| 1 | Servicio con scope → 200 | <✅/❌/⚠️> | <...> |
| 2 | Servicio sin scope → 403 (CA2) | | |
| 3 | Servicio con otro scope → 403 | | |
| 4 | Scope escrito como rol → 401 | | |
| 5 | Servicio con headers de usuario → 401 | | |
| 6 | Sin identidad → 401 | | |
| 7 | ADMIN → 200 | | |
| 8 | Alumno, su resumen → 200 | | |
| 9 | Alumno, resumen ajeno → 403 (no 404) | | |
| 10 | Profesor → 403 | | |
| 11 | Cuenta inexistente → 404 (¿trae `ACCOUNT_NOT_FOUND`?) | | |
| 12 | Servicio de Mercado con el scope de lectura | | <200 / otro> |
| B | Roadmap real: `stale:false` o `502` | <✅/❌/⚠️/NO EJECUTADO> | <status y `stale`> |
| G1 | Gateway: alumno, el suyo → 200 | <✅/❌/NO EJECUTADO> | |
| G2 | Gateway: alumno, el ajeno → 403 | | |
| G3 | Gateway: sin sesión → 401 (¿Gateway o Accounting?) | | |

## Detalle por caso

### Caso <n>
- `X-Request-Id` enviado: `<...>`
- Status: `<...>`
- `Content-Type`: `<...>`
- `code` / `error`: `<...>` / `<...>`
- `request_id` recibido: `<...>` (¿coincide con el enviado? <sí/no>)
- Campos que faltan en el cuerpo (casos 2, 3, 6 y G2): <ninguno / lista>
- Cuerpo:
  ```json
  <cuerpo>
  ```

<!-- repetir para cada caso ejecutado -->

## Parte B — Roadmap real
- Status y `stale`: `<...>`
- `retrieved_at`: `<...>` (¿de hace segundos? <sí/no>)
- Si fue `502`: línea del log de Roadmap y `request_id`, si te las pasaron:
  ```
  <...>
  ```

## Log de identidad rechazada (2.1)
```
<líneas "Gateway identity headers rejected">
```

## Observaciones
<lo que fue distinto de la columna "Esperado", sesiones vencidas, demoras del Gateway. Acá va el
caso 12 si dio 200.>

## Hipótesis de quien ejecutó (opcional)
<qué creés que causa cada ❌ o ⚠️. Es solo una ayuda: no reemplaza los datos de arriba>

## Para Juli: qué revisar
<los casos con ❌ o ⚠️, en orden de gravedad. Primero el caso 2 y la parte B>
````

---

## 7. Para quien lee los resultados (Juli)

Con el archivo mergeado o en la rama del PR, en Claude Code:

> Leé `docs/runbooks/resultados/equip-summary-scope-roadmap-mesh-<fecha>.md` y, para cada caso con ❌ o
> ⚠️, decime la causa probable con referencias al código y proponé el cambio.

Dónde mirar según el síntoma:

| Síntoma | Dónde está |
|---|---|
| Caso 2 o 3 da `200` | `InventoryQueryController.equipSummary` (`@PreAuthorize`) y `ServiceScopes.SERVICE_WITH_ACCOUNT_READ` |
| Caso 2 da `403` pero sin el cuerpo completo o con otro `Content-Type` | `GlobalExceptionHandler`, `ProblemJsonContentTypeAdvice` |
| Caso 4 o 5 no da `401` | `GatewayIdentityFilter.authenticateService` |
| Caso 9 da `404` en vez de `403` | `InventoryQueryServiceImpl.getEquipSummary` (`requireEquipSummaryAccess` tiene que ir antes de `resolveAccount`) |
| Caso 11 sin `error` = `ACCOUNT_NOT_FOUND` | `AccountNotFoundException` y su handler. Roadmap lo necesita: `AccountingErrors.isAccountNotFound` compara `error` o `code` con la cadena exacta |
| Todo da `404` | `app.inventory.queries.enabled` (apagado en el perfil base) |
| Parte B da `502` | El scope o la audience del token de Roadmap: su `app.clients.inventory.token-scope` y `token-audience`, y `registry/generated/clients.txt` de `tpi-system-compose` (`roadmap-service` tiene que tener `accounting.account.read`) |
| Parte B da `stale:true` siempre | Accounting oficial no responde a Roadmap (red, timeout de 2 s, Gateway) |

**Decisión que queda abierta** (la toma el grupo, no esta corrida): HU62b dice que solo Roadmap lea el
equipamiento, pero el scope `accounting.account.read` también lo tienen Mercado, Backoffice y
Notificaciones. Para restringirlo a Roadmap haría falta un scope propio, o una regla por `X-Service-Id`
en el endpoint, y es un cambio de contrato con la plataforma.

Cuando los casos 1 a 11 den ✅ y la parte B dé ✅, HU62b T03 está verificada. Recién ahí se marca la
tarea en Taiga (#8833), con el enlace al archivo.
