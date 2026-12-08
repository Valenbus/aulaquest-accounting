---
name: controlador-rama-destino
description: Guardia de git para tpi-accounting que se corre antes de subir cambios al remoto. Bloquea el push directo a main y a develop, exige un nombre de rama que el CI acepte (feature/*, fix/*, release/*, hotfix/*) y corrige el destino de cada Pull Request (develop para feature/*, fix/* y hotfix/*, y main o develop solo para release/*). Usar SIEMPRE antes de correr git push, gh pr create o armar un link de PR, y cada vez que el usuario pregunte cómo subir, pushear, publicar o mandar sus cambios a GitHub, aunque no nombre ninguna rama. Responde OPERACIÓN AUTORIZADA u OPERACIÓN BLOQUEADA con la causa y el comando correctivo exacto. No revisa código ni reemplaza a probador-integracion ni al revisor.
---

# controlador-rama-destino

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (sección "Git"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- Para los nombres de rama válidos, la fuente de verdad es el CI: `.github/workflows/branching-name-check.yml`. Los destinos de PR, en cambio, los fija la tabla de abajo, que hoy no coincide con ese workflow.
- **Diferencia conocida con el CI (decisión del usuario del 2026-09-22):** el workflow exige que `release/*` y `hotfix/*` apunten a `main` y rechaza el PR si apuntan a `develop`. Las reglas del equipo son otras: `hotfix/*` va solo a `develop`, y `release/*` puede ir a `main` o a `develop`. Hasta que alguien actualice el workflow, dos combinaciones que este skill autoriza fallan igual en el check de nombres: `hotfix/*` hacia `develop` y `release/*` hacia `develop`. En esos casos el skill autoriza y lo avisa en la línea "Aviso CI" de la salida, para que el check en rojo no sorprenda a nadie.
- **Diferencia con el `CLAUDE.md`:** dice que todo cambio entra por PR hacia `develop` y no menciona `release/*` ni `hotfix/*`. Con estas reglas la única puerta a `main` es un `release/*`; el `CLAUDE.md` todavía no está actualizado.

## Por qué existe

- `main` es producción. Cada push a `main` dispara `build-and-push.yml`: compila con `-DskipTests`, publica la imagen en `ghcr.io` con las etiquetas de versión, SHA y `latest`, y lo anuncia en Discord. Un push directo saltea el PR, la revisión y los tests, y deja publicada una imagen sin probar.
- `develop` es la rama de integración del equipo. El `CLAUDE.md` prohíbe commitear o pushear ahí: todo entra por PR.
- Los PR hacia `develop` no corren tests en GitHub: desde el 2026-09-30 (`f592077`), `verify.yml` solo se dispara en PR hacia `main` y `release/**`. Por eso `./mvnw verify` local es el único control de tests antes de integrar (skill `verificar-antes-de-pr`).
- Un PR desde una rama con nombre no admitido lo rechaza `branching-name-check.yml`. Detectarlo antes de subir ahorra el viaje de ida y vuelta. Ese mismo check todavía valida los destinos con las reglas viejas, así que a veces hay que avisar que va a fallar aunque el PR esté bien armado.

## Tabla de reglas

| Rama origen | Push a su propia rama remota | Destino de PR permitido | Qué hace el CI de hoy |
|---|---|---|---|
| `feature/*`, `fix/*` | Sí | Solo `develop` | Lo acepta |
| `hotfix/*` | Sí | Solo `develop` | **Lo rechaza:** el workflow todavía exige `main` para `hotfix/*` |
| `release/*` | Sí | `main` o `develop`. Si el usuario no lo aclara, preguntarle | `main` lo acepta, `develop` lo rechaza |
| `main` | No: push directo prohibido | Solo `develop` | Lo acepta |
| `develop` | No: push directo prohibido | Ninguno: a `main` se llega con una rama `release/*` | Lo rechaza como origen |
| Cualquier otro nombre (personal como `Apellido-Nombre-Legajo`, `bugfix/*`, `backup`, etc.) | No, hasta renombrarla | Ninguno | Lo rechaza hacia cualquier destino |

A `main` se entra solo con un PR revisado y aprobado por otra persona, nunca con push directo ni con un merge propio.

## Pasos (en este orden)

1. **Correr `no-pisar-trabajo`.** Siempre, aunque el pedido sea solo una pregunta. Si ese skill frena (marcas de conflicto, cambios sin commitear de otra persona, ramas superpuestas sin resolver), el resultado es ❌ OPERACIÓN BLOQUEADA con esa causa y no se sigue.

2. **Rama actual, upstream y reglas vigentes del CI.** Parado en `tpi-accounting/`:
   ```bash
   git branch --show-current
   git rev-parse --abbrev-ref --symbolic-full-name @{u}
   git status -sb
   grep -nE "dev_regex=|main_regex=" .github/workflows/branching-name-check.yml
   ```
   - Si `git branch --show-current` no devuelve nada, es un detached HEAD: bloquear hasta pararse en una rama.
   - Si `@{u}` falla, la rama todavía no tiene upstream: el push va con `-u`.
   - Si el upstream es `origin/main` u `origin/develop` (pasa cuando la rama se creó con `git checkout -b feature/x origin/develop`), un `git push` a secas puede terminar en esa rama según `push.default`. Tratarlo como push a `main`/`develop`: bloquear, y el paso correctivo es `git push -u origin <rama-actual>`.
   - Si los regex del workflow no coinciden con la tabla, avisarlo y aplicar los del workflow.

3. **Destino real del push.** Leer el comando completo, no solo la rama actual. Se bloquea si apunta a `main` o `develop` por cualquier camino:
   - la rama actual es `main` o `develop`, con `git push` a secas o con `git push origin <rama>`;
   - nombra la rama remota: `git push origin main`, `git push origin develop`;
   - usa un refspec: `git push origin HEAD:main`, `git push origin feature/x:develop`, `git push origin +HEAD:main`;
   - empuja todo: `git push --all`, `git push --mirror`.

4. **Nombre de la rama.** Compararlo con la tabla. Si no es `feature/*`, `fix/*`, `release/*` ni `hotfix/*`, bloquear y dar el renombre como paso correctivo. `feature/` o `fix/` según lo que haga la rama; si no está claro, preguntarle al usuario. La descripción corta la propone el usuario o sale de los commits de la rama.

5. **Destino del PR.** Aplicar la tabla y corregir sin preguntar cuando el destino no corresponde:
   - `gh pr create` sin `--base` usa la rama por defecto del repo, que hoy es `main` (`origin/HEAD -> origin/main`). Poner siempre `--base` explícito.
   - `--base main` desde `feature/*`, `fix/*` o `hotfix/*` cambia a `--base develop`.
   - `release/*` es el único caso con dos destinos válidos, así que no se corrige solo: si el usuario pidió `main` o `develop`, se respeta; si no dijo nada, preguntarle antes de armar el PR. Elegir por él puede terminar publicando en producción algo que no pidió publicar.
   - Link de comparación: `https://github.com/2026-P4-BE/tpi-accounting/compare/main...feature/x` cambia a `.../compare/develop...feature/x`.
   - El link que imprime `git push` al final (`.../pull/new/<rama>`) abre el PR contra la rama por defecto, o sea `main`. No pasarlo tal cual: dar en su lugar el link `.../compare/<destino>...<rama>`.
   - PR ya abierto contra un destino que estas reglas no permiten: `gh pr edit <número> --base <destino correcto>`.

   Cada corrección se informa en "Correcciones aplicadas". Si la combinación autorizada es una de las que el workflow todavía rechaza (`hotfix/*` o `release/*` hacia `develop`), sumar además la línea "Aviso CI".

6. **`./mvnw verify` antes de subir.** Lo resuelve el skill `verificar-antes-de-pr`. Vale si `"$(git rev-parse --git-dir)/verified-head"` tiene el `HEAD` actual y `git status` está limpio: con `full` el build pasó, y con `docs` el cambio es solo documentación y quedó exento. Si no hay registro válido, correr ese skill antes de seguir. Si falla (tests, Checkstyle, PMD o cobertura), bloquear hasta que pase.

7. **Ejecutar o solo mostrar.**
   - AUTORIZADA y el usuario pidió subir o abrir el PR: correr los comandos mostrados, en ese orden.
   - AUTORIZADA y el usuario solo pidió orientación: mostrar los comandos y no correr nada.
   - BLOQUEADA: no correr nada del pedido original. Los pasos correctivos que mueven o borran ramas (`git branch -f`, `git push origin --delete`) se corren recién con confirmación explícita del usuario.

## Lo que este skill nunca hace

- Pushear a `main` o a `develop`, ni "por esta vez". Si el usuario insiste, recordarle que el `CLAUDE.md` lo prohíbe y que en ese caso lo hace él a mano, fuera de Claude Code.
- Mergear un PR hacia `main` (`gh pr merge`). La aprobación la da otra persona del equipo en GitHub; este skill no la reemplaza.
- Editar `branching-name-check.yml` ni otro workflow para que una rama pase. Si una regla del CI parece mal, se habla con el equipo.
- Saltear controles con `--no-verify` o atajos parecidos.

## Formato de salida

Usar siempre una de estas dos plantillas, completa y con los campos en este orden. Si hay más de una causa de bloqueo, listarlas todas: arreglar una y chocar después con la siguiente es peor que verlas juntas.

```
✅ OPERACIÓN AUTORIZADA
Rama origen:            <rama actual>
Operación:              <push a origin/<rama>> y/o <PR hacia <destino>>
Destino del PR:         <develop | main | no aplica>
Chequeos:               no-pisar-trabajo OK | nombre de rama OK | ./mvnw verify OK (<registro de verificar-antes-de-pr sobre el mismo HEAD>) o exento (solo documentación)
Correcciones aplicadas: <cada corrección, o "ninguna">
Comandos:
  <comando exacto>
  <comando exacto>
Aviso CI:               <solo si el check de nombres va a fallar igual: qué combinación y por qué>
Nota:                   <solo si el destino es main: el merge lo hace otra persona después de aprobar el PR>
```

```
❌ OPERACIÓN BLOQUEADA
Rama origen:      <rama actual>
Operación pedida: <el comando o pedido tal cual llegó>
Causa:            <regla que rompe y por qué, en una o dos frases>
Paso correctivo:
  <comando exacto>
  <comando exacto>
Después:          <qué hacer una vez corregido; casi siempre, volver a correr este skill>
```

## Ejemplos

**1. Push directo a `main` con commits hechos ahí.** Pedido: "subí esto", parado en `main` con dos commits locales.
```
❌ OPERACIÓN BLOQUEADA
Rama origen:      main
Operación pedida: git push origin main
Causa:            push directo a main. main es producción: cada push publica la imagen en ghcr.io como latest, sin PR, sin revisión y sin tests.
Paso correctivo:
  git switch -c feature/<descripcion-corta>
  git branch -f main origin/main    (con confirmación: devuelve main local a como está en GitHub; los commits quedan en la rama nueva)
Después:          volver a correr este skill parado en feature/<descripcion-corta>.
```

**2. Rama personal.** Pedido: "abrí el PR", parado en `Apellido-Nombre-Legajo`.
```
❌ OPERACIÓN BLOQUEADA
Rama origen:      Apellido-Nombre-Legajo
Operación pedida: gh pr create
Causa:            1) el nombre no es feature/*, fix/*, release/* ni hotfix/*, así que branching-name-check.yml rechaza el PR. 2) gh pr create sin --base lo abriría contra main.
Paso correctivo:
  git branch -m Apellido-Nombre-Legajo feature/<descripcion-corta>
  git push origin --delete Apellido-Nombre-Legajo    (solo si ya estaba en el remoto, y con confirmación)
Después:          volver a correr este skill parado en feature/<descripcion-corta>; el PR va con --base develop.
```

**3. PR hacia `main` desde una feature (corrección automática).** Pedido: `gh pr create --base main --title "feat: coin holds"`, parado en `feature/coin-holds`, con el registro de `verificar-antes-de-pr` sobre el mismo `HEAD`.
```
✅ OPERACIÓN AUTORIZADA
Rama origen:            feature/coin-holds
Operación:              push a origin/feature/coin-holds y PR hacia develop
Destino del PR:         develop
Chequeos:               no-pisar-trabajo OK | nombre de rama OK | ./mvnw verify OK (registro de verificar-antes-de-pr, mismo HEAD)
Correcciones aplicadas: --base main cambiado por --base develop (feature/* solo entra a develop)
Comandos:
  git push -u origin feature/coin-holds
  gh pr create --base develop --head feature/coin-holds --title "feat: coin holds"
```

**4. Hotfix que pide ir a `main`.** Pedido: `gh pr create --base main`, parado en `hotfix/reserved-balance-check`, con `./mvnw verify` corrido recién y exitoso.
```
✅ OPERACIÓN AUTORIZADA
Rama origen:            hotfix/reserved-balance-check
Operación:              push a origin/hotfix/reserved-balance-check y PR hacia develop
Destino del PR:         develop
Chequeos:               no-pisar-trabajo OK | nombre de rama OK | ./mvnw verify OK (registro de verificar-antes-de-pr, mismo HEAD)
Correcciones aplicadas: --base main cambiado por --base develop (hotfix/* solo entra a develop)
Comandos:
  git push -u origin hotfix/reserved-balance-check
  gh pr create --base develop --head hotfix/reserved-balance-check --title "fix: reserved balance check"
Aviso CI:               branching-name-check.yml todavía exige main para hotfix/*, así que el check va a fallar aunque el PR esté bien armado. Queda así hasta que se actualice el workflow.
```

**5. Release sin destino aclarado.** Pedido: "subí el release", parado en `release/1.2.0`.

La rama es válida y puede ir a los dos lados, así que el skill no elige por su cuenta: primero le pregunta al usuario si el PR va a `main` o a `develop`, y recién con esa respuesta arma la salida. Si contesta `develop`, la salida lleva "Aviso CI", porque el check todavía exige `main` para `release/*`. Si contesta `main`, lleva la "Nota" sobre el merge aprobado por otra persona.
