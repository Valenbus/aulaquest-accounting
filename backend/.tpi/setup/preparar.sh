#!/usr/bin/env bash
# Prepara esta maquina para levantar accounting-service contra la plataforma (mesh + Vault).
# Lo usa el skill /preparar-plataforma. Los valores secretos se guardan UNA vez por persona,
# fuera del repo, en $TPI_CONFIG_DIR (por defecto ~/.config/tpi-accounting), y se reusan en
# cualquier clon o worktree. Nunca se imprimen ni pasan por el chat.
#
#   ./preparar.sh check                 prerrequisitos y que falta
#   ./preparar.sh pedir [clave...]      abre una terminal nueva que pide los valores sin mostrarlos
#                                       y espera a que la persona termine (sin claves: los que falten)
#   ./preparar.sh ask [clave...]        lo que corre dentro de esa terminal (tambien sirve a mano)
#   ./preparar.sh save <clave>          guarda un valor leido de stdin
#   ./preparar.sh env                   arma .tpi/platform/.env
#   ./preparar.sh vault                 arma .tpi/platform/.vault/
#   ./preparar.sh sidecar               levanta SOLO el sidecar de Tailscale (sin registrar el micro)
#   ./preparar.sh unwrap                desenvuelve el secret_id (token por stdin) con el sidecar arriba
#   ./preparar.sh instances             instancias de ACCOUNTING-SERVICE en Eureka (correr ANTES de up.sh)
#   ./preparar.sh taiga-token           verifica el token de Taiga y lo renueva si vencio
#
# Claves: ts_authkey, role_id, db_password (del equipo); secret_id (se pide el wrapping token de
# Vault y se desenvuelve); skill_hub (key personal del Skill Hub, queda como variable de usuario);
# taiga (usuario y contrasena personales de Taiga: se hace el login y se guarda solo el token).
#
# Salida: una linea por item, "OK", "FALTA" o "WARN". Exit 0 si no falta nada, 3 si falta algo.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SELF="$ROOT/.tpi/setup/preparar.sh"
PLATFORM="$ROOT/.tpi/platform"
PUBLIC_VAULT="$ROOT/.tpi/vault"
STORE="${TPI_CONFIG_DIR:-$HOME/.config/tpi-accounting}"
SERVICE_ID=accounting-service
VAULT_ADDR_VALUE=https://tpi-vault:8200
EUREKA="http://tpi-plataforma.tail767776.ts.net:8761/eureka/apps/ACCOUNTING-SERVICE"
SIDECAR="$SERVICE_ID-mesh"
KEYS="ts_authkey role_id db_password"
ASKABLE="$KEYS secret_id skill_hub taiga"
TAIGA_API="${TAIGA_API:-https://api.taiga.io/api/v1}"
# Por debajo de los 10 minutos que Claude Code le da como maximo a un comando.
PEDIR_TIMEOUT="${PEDIR_TIMEOUT:-570}"
missing=0

ok()    { echo "OK    $*"; }
falta() { echo "FALTA $*"; missing=1; }
warn()  { echo "WARN  $*"; }
has()   { [ -s "$STORE/$1" ]; }
val()   { tr -d '\r\n' < "$STORE/$1"; }

is_windows() { case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) return 0 ;; *) return 1 ;; esac; }

# En Windows chmod no hace nada: la carpeta del perfil ya es privada del usuario.
store_init() { mkdir -p "$STORE"; chmod 700 "$STORE" 2>/dev/null || true; }

valid_key() {
  case " $ASKABLE " in *" ${1:-} "*) ;; *) echo "clave invalida: ${1:-} (usar: $ASKABLE)"; exit 2 ;; esac
}

cmd_save() {
  local key="${1:-}"
  valid_key "$key"
  [ "$key" != skill_hub ] || { save_skill_hub; return; }
  store_init
  local value
  value="$(cat | tr -d '\r\n')"
  [ -n "$value" ] || { echo "valor vacio: no se guardo $key"; exit 2; }
  if [ "$key" = ts_authkey ] && [ "${value#tskey-}" = "$value" ]; then
    echo "eso no parece una key de Tailscale (empieza con tskey-)"; exit 2
  fi
  printf '%s' "$value" > "$STORE/$key"
  chmod 600 "$STORE/$key" 2>/dev/null || true
  ok "$key guardada en $STORE (no se muestra)"
}

# El MCP del Skill Hub lee SKILL_HUB_API_KEY del entorno con el que arranca VS Code. Como
# variable de usuario llega siempre, aunque VS Code se abra desde el icono.
save_skill_hub() {
  local value
  value="$(cat | tr -d '\r\n ')"
  [ -n "$value" ] || { echo "valor vacio: no se guardo la key del Skill Hub"; exit 2; }
  if is_windows; then
    # Por stdin, no como argumento: no queda en la linea de comandos.
    printf '%s' "$value" | powershell.exe -NoProfile -Command \
      '$k = [Console]::In.ReadToEnd().Trim(); [Environment]::SetEnvironmentVariable("SKILL_HUB_API_KEY", $k, "User")' >/dev/null
    ok "key del Skill Hub guardada como variable de tu usuario de Windows (no se muestra)"
    echo "      Cerra TODAS las ventanas de VS Code y volve a abrirlo para que el MCP la tome."
  else
    mkdir -p "$HOME/.config/skillhub"
    printf '%s' "$value" > "$HOME/.config/skillhub/api-key"
    chmod 600 "$HOME/.config/skillhub/api-key"
    ok "key del Skill Hub guardada en ~/.config/skillhub/api-key (no se muestra)"
    echo "      Falta exportarla al abrir el editor: ver docs/skillhub-mcp.md (macOS / Linux)."
  fi
}

skill_hub_user_var() {
  is_windows || return 1
  [ "$(powershell.exe -NoProfile -Command \
      '[bool][Environment]::GetEnvironmentVariable("SKILL_HUB_API_KEY", "User")' 2>/dev/null | tr -d '\r\n')" = True ]
}

cmd_check() {
  command -v docker >/dev/null && docker info >/dev/null 2>&1 && ok "Docker corriendo" \
    || falta "Docker Desktop no esta corriendo (abrilo y reintenta)"
  # docker-compose.vault.yml usa !reset, que existe desde Compose 2.24.
  local compose
  compose="$(docker compose version --short 2>/dev/null | tr -d 'v\r' || true)"
  if [ -z "$compose" ]; then
    falta "docker compose no disponible"
  elif [ "$(printf '2.24.0\n%s\n' "$compose" | sort -V | head -1)" = 2.24.0 ]; then
    ok "docker compose $compose"
  else
    falta "docker compose $compose es viejo: el modo --vault necesita 2.24 o mas nuevo (actualizar Docker Desktop)"
  fi
  command -v gh >/dev/null && gh api repos/2026-P4-BE/tpi-system-compose -q .name >/dev/null 2>&1 \
    && ok "gh con acceso a 2026-P4-BE/tpi-system-compose" \
    || falta "gh sin acceso al org: corre 'gh auth login' con tu cuenta del org"
  if [ -n "${SKILL_HUB_API_KEY:-}" ]; then
    ok "SKILL_HUB_API_KEY cargada (MCP del Skill Hub)"
  elif skill_hub_user_var; then
    warn "SKILL_HUB_API_KEY guardada, pero este VS Code se abrio antes: cerrar todas sus ventanas y reabrirlo"
  else
    warn "SKILL_HUB_API_KEY no configurada: el MCP del Skill Hub no conecta (pedir skill_hub). No bloquea levantar el micro"
  fi
  has taiga_token && ok "token de Taiga guardado (taiga-token lo verifica y renueva)" \
    || warn "Taiga no configurado: Claude no puede leer el backlog (pedir taiga). No bloquea levantar el micro"
  [ -f "$PLATFORM/up.sh" ] && ok "plantilla .tpi/platform presente" || falta "falta .tpi/platform (skill levantar-micro, paso 1)"
  compgen -G "$ROOT/target/*.jar" >/dev/null && ok "jar compilado en target/" \
    || warn "no hay jar en target/: correr ./mvnw -DskipTests package antes de up.sh"
  for k in $KEYS; do
    has "$k" && ok "$k guardada" \
      || falta "$k (valor del equipo: pedirlo por privado a quien lo tenga y cargarlo con: pedir $k)"
  done
  has secret_id && ok "secret_id guardado" \
    || warn "secret_id pendiente: se resuelve despues, con el sidecar arriba (pedir secret_id). No bloquea este paso"
}

key_label() {
  case "$1" in
    ts_authkey)  echo "TS_AUTHKEY de Tailscale (tskey-..., la del equipo)" ;;
    role_id)     echo "role_id del AppRole de accounting (el del equipo)" ;;
    db_password) echo "DB_PASSWORD (la del equipo)" ;;
    secret_id)   echo "Wrapping token de Vault (hvs..., vence a los 10 minutos)" ;;
    skill_hub)   echo "API key personal del Skill Hub" ;;
    taiga)       echo "Contrasena de Taiga (la misma de la web)" ;;
  esac
}

# Pide una clave sin eco, hasta tres intentos. Enter vacio la saltea.
ask_one() {
  local key="$1" value attempt user=""
  if [ "$key" = taiga ]; then
    echo
    read -r -p "Usuario o email de Taiga: " user </dev/tty || return 1
    [ -n "$user" ] || { echo "  salteada"; return 1; }
  fi
  for attempt in 1 2 3; do
    echo
    read -r -s -p "$(key_label "$key"): " value </dev/tty || return 1
    echo
    [ -n "$value" ] || { echo "  salteada"; return 1; }
    case "$key" in
      secret_id) (printf '%s' "$value" | cmd_unwrap) && return 0 ;;
      taiga)     (printf '%s\n%s\n' "$user" "$value" | taiga_login) && return 0 ;;
      *)         (printf '%s' "$value" | cmd_save "$key") && return 0 ;;
    esac
    [ "$attempt" -eq 3 ] || echo "  proba de nuevo"
  done
  return 1
}

pending_keys() {
  local k
  for k in $KEYS; do has "$k" || printf '%s ' "$k"; done
}

cmd_ask() {
  local marker=""
  if [ "${1:-}" = --marker ]; then marker="$2"; shift 2; fi
  local keys="$*" k result=""
  [ -n "$keys" ] || keys="$(pending_keys)"
  for k in $keys; do valid_key "$k"; done
  { : </dev/tty; } 2>/dev/null || { echo "ask necesita una terminal interactiva: usar pedir"; exit 2; }
  echo "== Preparar plataforma: accounting-service =="
  echo "Lo que escribas no se muestra y solo se guarda en esta maquina."
  echo "Enter vacio saltea esa clave."
  for k in $keys; do
    if ask_one "$k"; then result="${result}OK    $k"$'\n'; else result="${result}FALTA $k"$'\n'; fi
  done
  [ -n "$result" ] || result="OK    no faltaba ningun valor"$'\n'
  if [ -n "$marker" ]; then
    printf '%s' "$result" > "$marker.tmp" && mv "$marker.tmp" "$marker"
  fi
  echo
  printf '%s' "$result"
  echo
  read -r -p "Listo. Enter para cerrar esta ventana. " _ </dev/tty || true
}

# Abre una ventana de terminal que corre el launcher. Devuelve 1 si no hay forma de abrirla.
open_terminal() {
  local launcher="$1"
  if is_windows; then
    command -v mintty >/dev/null || return 1
    # Rutas por el entorno, no dentro del comando: nada de comillas anidadas entre bash y PowerShell.
    MT="$(cygpath -w "$(command -v mintty)")" LA="$(cygpath -m "$launcher")" powershell.exe -NoProfile -Command \
      'Start-Process -FilePath $env:MT -ArgumentList @("-t", "`"Preparar plataforma`"", "-e", "/usr/bin/bash", "-l", "`"$env:LA`"")' \
      >/dev/null 2>&1
  elif [ "$(uname -s)" = Darwin ]; then
    osascript -e "tell application \"Terminal\" to do script \"bash '$launcher'\"" \
      -e 'tell application "Terminal" to activate' >/dev/null
  else
    [ -n "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ] || return 1
    local t
    for t in x-terminal-emulator gnome-terminal konsole xterm; do
      command -v "$t" >/dev/null || continue
      if [ "$t" = gnome-terminal ]; then
        nohup "$t" -- bash "$launcher" >/dev/null 2>&1 &
      else
        nohup "$t" -e bash "$launcher" >/dev/null 2>&1 &
      fi
      return 0
    done
    return 1
  fi
}

# Lo usa Claude: los valores se escriben en otra ventana y nunca pasan por el chat. Espera a
# que la persona termine y devuelve solo OK/FALTA por clave.
cmd_pedir() {
  local keys="$*" k
  [ -n "$keys" ] || keys="$(pending_keys)"
  [ -n "$keys" ] || { ok "no falta ningun valor"; return; }
  for k in $keys; do valid_key "$k"; done
  case " $keys " in *" secret_id "*) sidecar_up ;; esac
  store_init
  local nonce="$$-$RANDOM"
  local marker="$STORE/.pedir-$nonce" launcher="$STORE/.pedir-$nonce.sh"
  {
    echo '#!/usr/bin/env bash'
    printf 'export TPI_CONFIG_DIR=%q\n' "$STORE"
    printf 'cd %q\n' "$ROOT"
    printf 'bash %q ask --marker %q' "$SELF" "$marker"
    for k in $keys; do printf ' %q' "$k"; done
    echo
  } > "$launcher"
  if open_terminal "$launcher"; then
    echo "Se abrio la ventana \"Preparar plataforma\": completa ahi $keys (no se muestra nada)."
  else
    echo "No se pudo abrir una terminal automaticamente. Abri una y corre:"
    echo "  bash $(printf '%q' "$launcher")"
  fi
  local waited=0
  while [ ! -f "$marker" ] && [ "$waited" -lt "$PEDIR_TIMEOUT" ]; do
    sleep 2; waited=$((waited + 2))
  done
  rm -f "$launcher" 2>/dev/null || true
  if [ ! -f "$marker" ]; then
    falta "la ventana no termino en $PEDIR_TIMEOUT s: si sigue abierta, completala y despues correr check"
    return
  fi
  cat "$marker"
  grep -q '^FALTA' "$marker" && missing=1
  rm -f "$marker"
}

cmd_env() {
  for k in ts_authkey db_password; do has "$k" || falta "$k"; done
  [ "$missing" -eq 0 ] || exit 3
  local out="$PLATFORM/.env"
  umask 077
  {
    echo "# Generado por .tpi/setup/preparar.sh. Nunca va a git (.tpi/platform/.gitignore)."
    echo "SERVICE_ID=$SERVICE_ID"
    echo "SEGMENT=accounting"
    echo "PORT=8090"
    echo "DATABASE=mysql"
    echo "BUILD_CONTEXT=../.."
    echo "TS_AUTHKEY=$(val ts_authkey)"
    echo "DB_PASSWORD=$(val db_password)"
    echo "APP_CLIENT_SECRET="
    echo "VAULT_ADDR=$VAULT_ADDR_VALUE"
    # Propio de cada maquina: si dos levantan el micro, Eureka muestra dos instancias en vez de
    # pisar una con la otra, y el choque se ve en instances y en verify.sh.
    echo "APP_INSTANCE_ID=$SERVICE_ID:$(machine_name):8090"
  } > "$out"
  ok ".env armado en .tpi/platform/.env"
}

cmd_vault() {
  for k in role_id secret_id; do has "$k" || falta "$k"; done
  [ "$missing" -eq 0 ] || exit 3
  local dir="$PLATFORM/.vault"
  mkdir -p "$dir"
  cp "$PUBLIC_VAULT/ca.pem" "$PUBLIC_VAULT/agent.hcl" "$dir/"
  printf '%s' "$(val role_id)" > "$dir/role_id"
  printf '%s' "$(val secret_id)" > "$dir/secret_id"
  ok ".vault armado (ca.pem, agent.hcl, role_id, secret_id)"
}

machine_name() {
  hostname 2>/dev/null | tr '[:upper:]' '[:lower:]' | tr -c 'a-z0-9-\n' '-' | tr -d '\n'
}

cmd_sidecar() {
  [ -f "$PLATFORM/.env" ] || { falta ".env (correr: env)"; exit 3; }
  # Mismas variables que up.sh mesh, pero levantando solo el servicio mesh: el micro todavia
  # no se registra en Eureka, asi instances puede ver quien esta antes de pisarlo.
  (
    cd "$PLATFORM"
    set -a; . ./.env; set +a
    export MGMT_PORT=$((PORT + 1))
    export COMPOSE_FILE="docker-compose.yml:docker-compose.mesh.yml" COMPOSE_PATH_SEPARATOR=:
    docker compose up -d mesh >/dev/null
  )
  local i
  for i in $(seq 1 30); do
    [ "$(docker inspect -f '{{.State.Health.Status}}' "$SIDECAR" 2>/dev/null)" = healthy ] \
      && { ok "sidecar $SIDECAR arriba"; return 0; }
    sleep 5
  done
  falta "el sidecar no quedo sano: ver docker logs $SIDECAR"; exit 3
}

sidecar_up() {
  [ "$(docker inspect -f '{{.State.Health.Status}}' "$SIDECAR" 2>/dev/null)" = healthy ] \
    || { echo "el sidecar $SIDECAR no esta arriba: correr primero: sidecar"; exit 3; }
}

cmd_unwrap() {
  has role_id || { falta "role_id"; exit 3; }
  sidecar_up
  local token
  token="$(cat | tr -d '\r\n ')"
  [ "${token#hvs.}" != "$token" ] || { echo "eso no parece un wrapping token de Vault (empieza con hvs.)"; exit 2; }
  store_init
  local ca
  ca="$(cd "$PUBLIC_VAULT" && pwd -W 2>/dev/null || pwd)/ca.pem"
  local secret err
  err="$(mktemp)"
  # El token va por el entorno (-e WT sin valor): no queda en la linea de comandos del host.
  if ! secret="$(WT="$token" MSYS_NO_PATHCONV=1 docker run --rm -i --network "container:$SIDECAR" \
        -v "$ca:/ca.pem:ro" -e VAULT_ADDR="$VAULT_ADDR_VALUE" -e VAULT_CACERT=/ca.pem -e WT \
        --entrypoint sh hashicorp/vault:2.1.1 -c 'vault unwrap -field=secret_id "$WT"' 2>"$err")"; then
    if grep -q -i -E "wrapping token is not valid|does not exist|permission denied" "$err"; then
      echo "el token vencio (10 min) o ya se uso: pedir otro a Identity"
    else
      echo "el unwrap fallo por otra causa (el token puede seguir valido, no pedir otro todavia):"
      # Filtra el token leyendolo del entorno, no como argumento de grep.
      WT="$token" awk 'index($0, ENVIRON["WT"]) == 0' "$err" | tail -5
    fi
    rm -f "$err"; exit 3
  fi
  rm -f "$err"
  [ -n "$secret" ] || { echo "el unwrap no devolvio secret_id"; exit 3; }
  printf '%s' "$secret" > "$STORE/secret_id"
  chmod 600 "$STORE/secret_id" 2>/dev/null || true
  ok "secret_id desenvuelto y guardado en $STORE (no se muestra)"
}

# Escapa un valor para meterlo entre comillas en un JSON.
json_str() { printf '%s' "$1" | sed 's/\\/\\\\/g; s/"/\\"/g'; }
json_field() { sed -n "s/.*\"$1\": *\"\([^\"]*\)\".*/\1/p"; }

# Lee usuario y contrasena de stdin (una linea cada uno) y hace el login. La contrasena va por
# stdin a curl, no como argumento, y nunca se guarda: solo quedan el token y el refresh.
taiga_login() {
  local user pass resp token
  IFS= read -r user; IFS= read -r pass || true
  [ -n "$user" ] && [ -n "$pass" ] || { echo "usuario o contrasena vacios"; exit 2; }
  resp="$(printf '{"type":"normal","username":"%s","password":"%s"}' "$(json_str "$user")" "$(json_str "$pass")" \
    | curl -s -H 'Content-Type: application/json' --data-binary @- "$TAIGA_API/auth")"
  token="$(printf '%s' "$resp" | json_field auth_token)"
  if [ -z "$token" ]; then
    echo "Taiga rechazo el login: $(printf '%s' "$resp" | json_field detail)"
    echo "  (si entras a Taiga con GitHub o Google no tenes contrasena propia: definila con 'olvide mi contrasena')"
    exit 3
  fi
  store_init
  printf '%s' "$token" > "$STORE/taiga_token"
  printf '%s' "$resp" | json_field refresh > "$STORE/taiga_refresh"
  chmod 600 "$STORE/taiga_token" "$STORE/taiga_refresh" 2>/dev/null || true
  ok "login a Taiga correcto: token guardado en $STORE (la contrasena no se guarda)"
}

taiga_status() {
  curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $(val taiga_token)" "$TAIGA_API/users/me"
}

# El token de Taiga vence; con el refresh se pide uno nuevo sin volver a pedir la contrasena.
cmd_taiga_token() {
  has taiga_token || { falta "Taiga no configurado (pedir taiga)"; return; }
  [ "$(taiga_status)" = 200 ] && { ok "token de Taiga vigente"; return; }
  local resp token
  if has taiga_refresh; then
    resp="$(printf '{"refresh":"%s"}' "$(val taiga_refresh)" \
      | curl -s -H 'Content-Type: application/json' --data-binary @- "$TAIGA_API/auth/refresh")"
    token="$(printf '%s' "$resp" | json_field auth_token)"
    if [ -n "$token" ]; then
      printf '%s' "$token" > "$STORE/taiga_token"
      local refresh; refresh="$(printf '%s' "$resp" | json_field refresh)"
      [ -z "$refresh" ] || printf '%s' "$refresh" > "$STORE/taiga_refresh"
      ok "token de Taiga renovado"; return
    fi
  fi
  falta "el token de Taiga vencio y no se pudo renovar: volver a correr pedir taiga"
}

cmd_instances() {
  sidecar_up
  local mine raw others
  mine="$(docker exec "$SIDECAR" tailscale ip -4 2>/dev/null | head -1)"
  # Sin la IP propia no se puede separar esta maquina de las demas.
  [ -n "$mine" ] || { warn "el sidecar todavia no tiene IP de tailnet: esperar unos segundos y reintentar instances"; exit 3; }
  # Eureka responde 404 si el servicio no tiene ninguna instancia: eso es "nadie registrado", no un error.
  if ! raw="$(MSYS_NO_PATHCONV=1 docker run --rm --network "container:$SIDECAR" busybox:1.37-musl \
      wget -q -O - --header 'Accept: application/json' "$EUREKA" 2>&1)"; then
    case "$raw" in
      *404*) ok "no hay ninguna instancia de ACCOUNTING-SERVICE en Eureka"; return 0 ;;
      *) warn "no se pudo consultar Eureka ($raw): correr verify.sh mesh"; exit 3 ;;
    esac
  fi
  others="$(printf '%s' "$raw" | grep -o '"ipAddr":"[^"]*"' | cut -d'"' -f4 | sort -u | grep -v -x "$mine" || true)"
  echo "esta maquina: $mine"
  if [ -n "$others" ]; then
    warn "hay otra instancia de ACCOUNTING-SERVICE en Eureka: $(echo "$others" | tr '\n' ' ')"
    warn "el gateway repartiria trafico entre maquinas con bases distintas: no levantar el micro aca"
    exit 4
  fi
  ok "no hay otra instancia de ACCOUNTING-SERVICE en Eureka"
}

case "${1:-}" in
  check)     cmd_check ;;
  pedir)     shift; cmd_pedir "$@" ;;
  ask)       shift; cmd_ask "$@" ;;
  save)      shift; cmd_save "${1:-}" ;;
  env)       cmd_env ;;
  vault)     cmd_vault ;;
  sidecar)   cmd_sidecar ;;
  unwrap)    cmd_unwrap ;;
  instances) cmd_instances ;;
  taiga-token) cmd_taiga_token ;;
  *) sed -n '2,20p' "$0"; exit 2 ;;
esac
[ "$missing" -eq 0 ] || exit 3
