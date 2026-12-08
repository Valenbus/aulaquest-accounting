---
name: preparar-plataforma
description: Deja lista esta máquina para levantar accounting-service contra la plataforma (mesh de Tailscale, Eureka, gateway y Vault) con el menor esfuerzo posible. Chequea prerrequisitos, pide solo lo que falta (TS_AUTHKEY, role_id, wrapping token de Vault, key del Skill Hub, gh, Docker) en una ventana de terminal que se abre sola, nunca por el chat, lo guarda una sola vez por persona fuera del repo y lo reusa en cualquier clon o worktree. Frena si ya hay otra instancia en Eureka. Usar cuando alguien del equipo quiere levantar el micro en la plataforma, o pregunta cómo hacerlo, aunque no nombre el skill. No sirve para desarrollar localmente (para eso alcanza con .compose y ./mvnw verify).
---

# preparar-plataforma

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto. Las reglas de la plataforma (`tpi-system-compose`: `docs/mesh.md`, `docs/vault.md`) mandan sobre este skill en todo lo que sea red, Vault y onboarding.
- Lo mecánico lo hace `.tpi/setup/preparar.sh`. Este skill decide qué pedir, en qué orden, y cómo explicar cada FALTA. No reimplementar a mano lo que el script ya hace.

## Reglas de secretos (no negociables)

- `TS_AUTHKEY`, `role_id`, `secret_id`, `DB_PASSWORD`, el wrapping token, la key del Skill Hub y la contraseña y el token de Taiga **nunca** se imprimen, ni se escriben en archivos versionados, ni en commits, PRs, issues o chats de grupo.
- **Nunca se escriben en este chat.** Claude no pide que se peguen acá: el chat viaja y queda guardado fuera de la máquina. Para cargarlos, Claude corre `preparar.sh pedir <claves...>` (con timeout de 600000 ms), que abre sola una ventana de terminal "Preparar plataforma", la pide sin eco y espera. Claude solo ve `OK`/`FALTA` por clave, nunca el valor. Si `pedir` no puede abrir la ventana, imprime el comando que el usuario tiene que correr en una terminal propia: pasárselo tal cual.
- El script los deja en `~/.config/tpi-accounting/` (en macOS/Linux con permisos 600; en Windows `chmod` no hace nada, y lo que los protege es que la carpeta del perfil es privada del usuario). La key del Skill Hub va aparte: en Windows queda como variable de usuario `SKILL_HUB_API_KEY`.
- `.tpi/platform/.env` y `.tpi/platform/.vault/` se regeneran desde ese almacén y están en el `.gitignore` de la plantilla. Nunca agregarlos a git.
- `.tpi/vault/ca.pem` (CA pública) y `.tpi/vault/agent.hcl` (configuración, sin secretos) sí están versionados.

## Una sola instancia oficial

Cada máquina que levanta el micro en la mesh recibe tráfico real del gateway, y cada una tiene **su propia base**. Por eso en la mesh corre una sola instancia a la vez. Dos defensas:

- **Prevenir:** `preparar.sh instances` se corre con **solo el sidecar arriba** (`preparar.sh sidecar`), antes de que el micro se registre. Si devuelve exit 4, no seguir.
- **Detectar:** `preparar.sh env` pone un `APP_INSTANCE_ID` propio de la máquina (`accounting-service:<hostname>:8090`). Si igual se levantan dos, Eureka muestra dos instancias en vez de pisar una con la otra, y `instances` y `verify.sh` lo ven.

La solución definitiva es la imagen corriendo en el servidor (campo `image:` del registro, vía issue de onboarding).

## Pasos (en este orden)

### 0. Confirmar el objetivo

Preguntar si quiere **(a)** desarrollar y testear (no necesita la plataforma: `cd .compose && docker compose up -d` y `./mvnw verify`; terminar acá) o **(b)** levantar la instancia oficial en la mesh. Seguir solo con (b).

### 1. Diagnóstico

```bash
.tpi/setup/preparar.sh check
```

Para cada línea `FALTA`, resolverla en este orden y volver a correr `check` hasta que devuelva exit 0. Los `WARN` no bloquean (el de `secret_id` se resuelve en el paso 3):

| Ítem | Qué hacer |
|---|---|
| Docker no corre | Abrir Docker Desktop (en Windows: `Start-Process "C:\Program Files\Docker\Docker\Docker Desktop.exe"`) y esperar a que `docker info` responda. |
| gh sin acceso al org | Pedirle al usuario que corra `! gh auth login` con su cuenta del org. `tpi-system-compose` es privado pero lo lee todo el org. |
| docker compose viejo | El modo `--vault` necesita Compose 2.24 o más nuevo (`!reset`): actualizar Docker Desktop. |
| `SKILL_HUB_API_KEY` no configurada | No bloquea. Cada uno genera **su propia** key en el Skill Hub; se carga con `pedir skill_hub` y queda como variable de usuario (ver `docs/skillhub-mcp.md`). |
| `SKILL_HUB_API_KEY` guardada pero no cargada | Ya está bien guardada: falta cerrar **todas** las ventanas de VS Code y reabrirlo. |
| Taiga no configurado | No bloquea. Es personal: `pedir taiga` pide usuario y contraseña de la web, hace el login y guarda solo el token (la contraseña nunca). Si la persona entra a Taiga con GitHub o Google, primero tiene que definir una contraseña con "olvidé mi contraseña". Antes de usar el token, `preparar.sh taiga-token` lo verifica y lo renueva si venció. |
| plantilla ausente | Correr el paso 1 del skill `levantar-micro`. |
| `ts_authkey` | Es **la misma para todo el equipo** (key `tag:microservicio`). El usuario la consigue por privado de quien ya la tenga o de Identity. |
| `role_id` | También es **la misma para todo el equipo** (AppRole compartido de `accounting`). Se consigue por privado. |
| `db_password` | **También es del equipo**: en modo `--vault` el micro toma `DB_PASSWORD` del Vault (`secret/tpi/accounting/env`, una sola clave del equipo) y la base local se crea con la del `.env`, así que tienen que coincidir. Se consigue por privado junto con las otras dos. Si la base local ya se creó con otra clave, borrar su volumen (`docker volume rm accounting-service_accounting-db-data`) para que se recree. |
| `secret_id` (WARN) | Es **propio de cada máquina** y necesita el sidecar arriba. Se resuelve en el paso 3, no ahora. |
| no hay jar | `./mvnw -DskipTests package` (el `Dockerfile` copia `target/*.jar`). |

Cuando el usuario ya tiene a mano los valores del equipo que faltan (y, si corresponde, su key del Skill Hub), cargarlos **todos en una sola ventana**:

```bash
.tpi/setup/preparar.sh pedir            # sin claves: pide las del equipo que falten
.tpi/setup/preparar.sh pedir skill_hub taiga  # o las que se nombren
```

Si alguna vuelve `FALTA` (la salteó o la escribió mal tres veces), volver a correr `pedir` solo con esa.

### 2. Sidecar solo y chequeo de instancia única

```bash
.tpi/setup/preparar.sh env
.tpi/setup/preparar.sh sidecar
.tpi/setup/preparar.sh instances
```

`sidecar` levanta solo Tailscale: el micro todavía no se registra en Eureka, así que `instances` ve quién está sin pisarlo.

- exit 0: seguir.
- exit 4: hay otra máquina registrada. Bajar el sidecar (`docker compose -p accounting-service down`, sin `-v`), avisar quién está y **frenar**. No seguir aunque el usuario insista, salvo que confirme que la otra instancia ya no corre (Eureka la saca unos 90 s después de que se apaga).

### 3. secret_id (solo si falta)

Si ya hay `secret_id`, ir directo al paso 4. Si no, hace falta antes de levantar el micro: con `--vault` lo necesita.

Pedirle al usuario que le solicite a Identity un **wrapping token** para el AppRole de `accounting` (por privado o en el issue de onboarding, sin pegar el token en el issue). Vence a los **10 minutos** y es de un solo uso. Apenas el usuario avise que lo tiene, con el sidecar del paso 2 todavía arriba, correr:

```bash
.tpi/setup/preparar.sh pedir secret_id
```

La ventana pide el token, lo desenvuelve y guarda el `secret_id`; si falla, deja reintentar ahí mismo hasta tres veces. Si dice que el token "vencio o ya se uso", hace falta otro de Identity. Si falla "por otra causa" (red, CA, imagen), el token puede seguir válido: corregir la causa que muestra y volver a correr `pedir secret_id` con el mismo antes de que pasen los 10 minutos.

### 4. Vault y verificación

```bash
.tpi/setup/preparar.sh vault
.tpi/platform/up.sh mesh --vault
.tpi/platform/verify.sh mesh
```

- `503: gateway cannot reach the micro` justo después de reiniciar es normal: el gateway tarda en refrescar Eureka. Esperar unos 45 s y volver a correr `verify.sh mesh`.
- `template is behind main`: repetir el paso 1 de `levantar-micro` y volver a correr los pasos 2 y 4 (el `.env` y el `.vault` se regeneran solos desde el almacén).
- `vault-agent unhealthy` con "no secret exists at secret/data/tpi/accounting/env": el secreto del equipo no existe. Lo crea el equipo, no Identity (ver `docs/vault.md` de `tpi-system-compose`).
- Cualquier otro `FAIL`: seguir la acción que indica `verify.sh` y la tabla síntoma → causa de `tpi-system-compose/docs/mesh.md`.

### 5. Reporte

Tabla corta con ✅/❌: Docker, gh, Skill Hub, almacén de secretos completo, instancia única, registrado en Eureka (IP), gateway rutea `/api/accounting/public/ping`, Vault Agent sano y `app.env` en el micro. Cerrar con cómo apagarlo: `docker compose -p accounting-service down` (sin `-v`, para no borrar la base local).

## Lo que este skill nunca hace

- Mostrar o commitear un secreto, ni pegarlo en un issue o en un chat de grupo.
- Pedir que un secreto se escriba en este chat, ni pasarlo como argumento de un comando: siempre `pedir`.
- Levantar una segunda instancia en la mesh.
- Publicar `ports:` en el compose ni tocar la plantilla a mano (se actualiza con `levantar-micro`).
- Escribir en Vault fuera de `secret/tpi/accounting/`.
