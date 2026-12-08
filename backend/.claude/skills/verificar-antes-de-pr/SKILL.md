---
name: verificar-antes-de-pr
description: Regla y flujo para verificar una rama de tpi-accounting antes de pedir revisión de un Pull Request a develop, que la CI ya no prueba. Decide si hace falta el ./mvnw verify completo (un cambio que es solo documentación queda exento), trae develop si la rama está atrasada, le pide la corrida al subagente probador-integracion, deja registrado el commit verificado y arma el resumen para la sección "How Has This Been Tested?" del PR. Usar SIEMPRE antes de abrir un PR o de pedir revisión, y cuando el usuario pregunte si su rama está lista o si "ya puede subir". No corre el build por su cuenta (lo hace probador-integracion), no revisa reglas de código (revisor) ni controla ramas o destinos de PR (controlador-rama-destino).
---

# verificar-antes-de-pr

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (secciones "Cómo trabajar" y "Comandos"). Si algo de acá choca con él, gana el `CLAUDE.md`.
- La corrida y su informe son del subagente `probador-integracion`. Este skill decide cuándo hace falta, con qué alcance y qué se hace con el resultado.

## Por qué existe

- Desde el 2026-09-30 (`f592077`), la CI corre `verify` solo en los PR a `main` y `release/**`, por la cuota de GitHub Actions. Un PR a `develop` no lo prueba nadie más: el `./mvnw verify` local es el único control antes de integrar.
- `verify` corre los tests (unitarios y de integración con Testcontainers contra MySQL y Kafka), Checkstyle, PMD y el mínimo de cobertura de JaCoCo (80 % de líneas en `services/impl/accounts` y `controllers/accounts`). Cualquiera de los cuatro puede cortar el build.

## Pasos (en este orden)

1. **Alcance del cambio.** Mirá qué toca la rama: `git fetch origin develop`, `git diff --name-only origin/develop...HEAD` y `git status --short`.
   - Si **todo** lo que cambia está bajo `docs/` o son archivos `*.md`, no hace falta el `verify`: ningún test ni control del build lee esos archivos (decisión del equipo, 2026-10-03). Seguí en el paso 6.
   - Cualquier otro archivo exige el `verify` completo: código, tests, `pom.xml`, `src/main/resources`, migraciones, scripts y configuración.
2. **Rama al día con `develop`.** `git merge-base --is-ancestor origin/develop HEAD`. Si falla, `develop` tiene commits que la rama no tiene: traelos antes de verificar, con `git merge origin/develop` como hace el equipo. Lo que va a quedar en `develop` es la combinación, no la rama sola.
   - Si hay conflictos, frená y resolvelos con el usuario (skill `no-pisar-trabajo`).
3. **Mientras se trabaja (opcional).** Para iterar rápido vale una corrida parcial: `./mvnw test -Dtest=NombreClase` (o `-Dtest='ClaseA,ClaseB'`). Nunca reemplaza al paso 4.
4. **Corrida completa (obligatoria antes del PR).** Pedile a `probador-integracion` la suite completa. Él revisa que no haya otro build ni contenedores de Testcontainers corriendo, que Docker esté arriba, y corre `./mvnw verify`.
   - Tarda entre 8 y 10 minutos en las máquinas del equipo. Va en segundo plano y con un límite de tiempo de al menos 20 minutos: un límite de 10 la corta.
   - Si no hay forma de correrla entera, se puede partir en `./mvnw -DskipTests verify` (Checkstyle y PMD) y `./mvnw test` (tests). Así **no** corre el chequeo de JaCoCo: decilo en el resumen.
5. **Resultado.**
   - **Falla de infraestructura** (por ejemplo, el MySQL de Testcontainers no arranca a tiempo): reintentá una sola vez, sin cambiar nada. Si vuelve a fallar, va como "no se pudo ejecutar", no como verde.
   - **Cualquier otra falla:** no se abre el PR ni se pide revisión hasta arreglarla y volver al paso 4.
   - **Contrato OpenAPI:** si `docs/api_doc/swagger.json` quedó modificado, cambió un endpoint o un esquema: no se descarta, se commitea en el mismo PR (`CLAUDE.md`, "Comandos").
6. **Registro.** Con el build en verde, o con un cambio exento, guardá el commit verificado dentro de `.git/` (nunca se commitea):

   ```bash
   echo "$(git rev-parse HEAD) full" > "$(git rev-parse --git-dir)/verified-head"   # build en verde
   echo "$(git rev-parse HEAD) docs" > "$(git rev-parse --git-dir)/verified-head"   # exento, solo documentación
   ```

   Vale mientras `HEAD` sea el mismo y `git status` esté limpio. `controlador-rama-destino` lo usa para no volver a correr el `verify` antes del push.
7. **Resumen para el PR.** Armalo con el formato de abajo, para la sección "How Has This Been Tested?".

## Lo que este skill nunca hace

- Pushear, abrir el PR ni elegir su destino: eso es de `controlador-rama-destino`.
- Arreglar o deshabilitar tests, ni bajar las reglas de Checkstyle, PMD o JaCoCo para que el build pase.
- Dar por verificada una rama con una corrida parcial o con un build que no terminó.
- Matar procesos o contenedores que no lanzó esta sesión. Si hay otro build corriendo, se espera: dos builds con Testcontainers a la vez saturan Docker y los dos fallan o tardan.
- Saltear hooks con `--no-verify`.

## Formato de salida

Build completo:

```
- `./mvnw verify` local sobre <sha corto>, con develop al día (<sha corto de origin/develop>): OK.
  - Tests: <N> corridos, 0 fallas, 0 errores, <M> omitidos.
  - Checkstyle, PMD y cobertura de JaCoCo: OK.
- Pruebas manuales: <qué se probó a mano, o "ninguna">.
```

Corrida partida: lo mismo, con la línea `- Cobertura de JaCoCo: no se chequeó (corrida partida).`

Cambio exento:

```
- Solo cambia documentación (`docs/`, `*.md`): no se corrió `./mvnw verify`, porque ningún test ni control del build lee esos archivos.
```

## Al terminar

Decí en una línea si la rama está lista para pedir revisión y, si no lo está, qué falta.
