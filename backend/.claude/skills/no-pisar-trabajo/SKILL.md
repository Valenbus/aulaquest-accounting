---
name: no-pisar-trabajo
description: Revisa el estado de git en tpi-accounting antes de tocar código. Mira si hay cambios sin commitear, quién tocó por última vez cada archivo, si hay ramas sin mergear de compañeros sobre el mismo dominio y si quedaron marcas de conflicto. Usar ANTES de editar archivos existentes, refactorizar o empezar una feature. No escribe código. Si encuentra conflictos, frena todo.
---

# no-pisar-trabajo

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (sección "Git"). Este skill solo lo detalla: si algo de acá choca con el `CLAUDE.md`, gana el `CLAUDE.md`.

`tpi-accounting` es su propio repositorio de Git. Los repos de otros equipos pueden estar clonados al lado, como carpetas hermanas. Antes de correr cualquier comando de git, entrar con `cd tpi-accounting`. No filtrar con `-- tpi-accounting`: es su propio repo, no un path dentro de uno más grande.

## Pasos (en este orden)

1. **Estado local.** Pedirle al usuario que corra estos comandos, o correrlos si hay permiso:
   ```bash
   git status
   git log --oneline -15
   ```
   Si hay cambios sin commitear que no son de esta tarea, preguntar de quién son antes de seguir.

2. **Quién tocó los archivos afectados.** Para cada archivo o paquete que se va a modificar:
   ```bash
   git log --oneline -10 -- <ruta>
   git log -1 --format="%an %ar" -- <ruta>
   ```
   Si el último cambio es de otra persona y es reciente, avisar y preguntar si hay que coordinar.

3. **Ramas de compañeros sobre el mismo dominio.**
   ```bash
   git fetch --all --prune
   git for-each-ref --no-merged=origin/develop --format='%(refname:short)' refs/remotes/origin | grep -vE '^origin(/HEAD|/main)?$'
   ```
   No filtrar solo `feature/*` y `fix/*`: una rama con otro nombre (por ejemplo `backup`) también puede tener trabajo sin mergear. Para cada rama de la lista, ver qué archivos cambia (el nombre de la rama no alcanza para saber si toca el dominio: `coins`, `lives`, `hold`, `inventory`, `account`, `ledger`, etc.):
   ```bash
   git diff --stat origin/develop...origin/<rama>
   ```
   Si se superpone con la tarea, detenerse y preguntar. `ledger` es la zona más compartida y la más propensa a conflictos: cualquier superposición ahí se consulta siempre.

4. **Marcas de conflicto sin resolver.**
   ```bash
   git diff --check
   grep -rnE "^(<<<<<<<|=======|>>>>>>>)( |$)" src/ pom.xml
   ```
   Si aparece alguna marca, **DETENERSE**: avisar qué archivos tienen conflicto y no hacer ningún cambio hasta que el usuario los resuelva. No resolverlos por cuenta propia.

5. **Rama de trabajo** (reglas del `CLAUDE.md`):
   - Nunca commitear ni hacer push a `main` ni a `develop`.
   - Trabajar en `feature/*` (funcionalidades) o `fix/*` (correcciones), siempre creadas desde `develop`:
     ```bash
     git checkout develop && git pull
     git checkout -b feature/<descripcion-corta>
     ```
   - Todo cambio entra por Pull Request hacia `develop`. Para los destinos completos (incluidas `release/*` y `hotfix/*`) y para el push, usar el skill `controlador-rama-destino`.
   - `.github/workflows/branching-name-check.yml` existe en el repo y rechaza los PR desde ramas con otro nombre: valida el origen con `dev_regex="^(feature|fix)/[A-Za-z0-9]+.*$|^(main)$"` (destino obligatorio `develop`) y `main_regex="^(release|hotfix)/[A-Za-z0-9]+.*$"` (destino obligatorio `main`), y corta con `exit 1` si no coincide.

## Qué reportar antes de tocar código

- Rama actual y si está limpia.
- Archivos a modificar y el último autor de cada uno.
- Ramas remotas que se superponen, o "ninguna".
- Conflictos encontrados, o "ninguno".

Recién con eso, y sin conflictos, se sigue con la tarea.

## Otras reglas del `CLAUDE.md` que aplican

- No modificar código de otros grupos ni archivos fuera de `tpi-accounting/`, aunque estén clonados al lado.
- Una tarea chica por vez. Un commit por tarea terminada, con mensaje claro.
- Cada tarea termina con tests que pasan. Antes de pushear, el comando oficial es estrictamente `./mvnw verify`, con el wrapper y no `mvn` a secas, parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La CI corre además PMD y Checkstyle.
