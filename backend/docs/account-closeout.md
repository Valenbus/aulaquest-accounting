# Cierre documental de fase 0 de cuentas (M0.7)

Estado de `develop` al 2026-10-09, después de integrar las PR #156 y #187. La implementación de
fase 0 documentada aquí está integrada, con excepción de **M0.6**, que sigue abierta por
conflictos pendientes de resolver. Las pruebas de extremo a extremo en la mesh todavía están
pendientes y se enumeran abajo.

## Permisos de consulta

La [matriz de permisos](account-security.md) registra las rutas, el rol o scope HTTP (capa 1) y
la regla de negocio (capa 2). Las consultas se cargan con
`app.accounts.queries-enabled=true`: la [PR #187](https://github.com/2026-P4-BE/tpi-accounting/pull/187)
lo habilitó en `prod` (M0.5). `dev` lo deja apagado por defecto y permite habilitarlo con
`DEV_COURSE_AUTHORIZATION=true`, sin bypass de permisos.

La [PR #156](https://github.com/2026-P4-BE/tpi-accounting/pull/156) integró la autorización
real contra Cursos por el Gateway (M0.1) y habilitó a `GESTOR` para la consulta de staff cuando
Cursos confirma `TEACHING`. El [contrato del adaptador](account-authorization-courses.md)
describe `PARTICIPANT_READ`, `TEACHING` y `RANKING_READ`, los rechazos y la lectura histórica.
Cursos ya acepta `MS` con `course.enrollment.read` para la lectura de cohorte mediante
[tpi-course#94](https://github.com/2026-P4-BE/tpi-course/pull/94). Accounting exige una cohorte
activa para el ranking y falla cerrado con 503 si Cursos no está disponible. La prueba de esas
rutas en la mesh sigue pendiente.

La [PR #143](https://github.com/2026-P4-BE/tpi-accounting/pull/143) se cerró sin integrar:
su implementación separada de `/me` quedó reemplazada por el controlador existente y las PR
#156 y #187. El issue #80 se cerró como completado el 2026-10-16.

La población del resumen de ranking ya se acotó a cuentas activas en la
[PR #141](https://github.com/2026-P4-BE/tpi-accounting/pull/141). La ruta `public-detail` se
eliminó en la [PR #132](https://github.com/2026-P4-BE/tpi-accounting/pull/132) y se repuso el
2026-10-10, con los cuatro campos del acta, cuando Roadmap la pidió para el detalle de la fila
de otro alumno (ver el modelo, "Endpoints para Roadmap").

## Política de PAR-12

> **Cambió el 2026-10-20:** PAR-12 sale de Cursos por cohorte. El camino de Backoffice está apagado por flags y se resume al final de esta sección.

La [sección del modelo](accounting-modelo.md) ("PAR-12 por cohorte, desde Cursos") tiene el
detalle. La política implementada desde el 2026-10-20 es:

1. PAR-12 es **por cohorte** y lo resuelve Cursos (override de la cohorte o valor global de
   Backoffice). Accounting lo pide con `GET /api/course/course-cohorts/{id}/parameters/PAR-12`
   (scope `course.parameters.read`) y lee `value.initial_lives` y `value.max_lives`. La ruta
   depende de tpi-course#178: hasta que se mergee, Cursos responde 404.
2. Se acepta `0 <= initial_lives <= max_lives`, como valida Backoffice. `initial_lives` solo
   afecta altas nuevas y se pide fresco: como mucho `app.lives.course-parameters.fresh-window`
   (10 s) de antigüedad para esa cohorte, con una llamada en vuelo por cohorte (#510). `max_lives` se reutiliza hasta
   `app.lives.course-parameters.cache-ttl` por cohorte; si baja, las cuentas conservan sus
   vidas y los créditos siguientes quedan limitados por el nuevo máximo.
3. La llamada a Cursos nunca va con una transacción abierta: el alta la hace antes de abrir la
   suya, y la compra y la recuperación la piden antes (`prefetch`) y adentro leen solo lo pedido
   (`prefetched`). La consulta de estado corre sin transacción.
4. Sin respuesta de Cursos no hay valor: no se abre la cuenta ni se acredita ninguna vida (el
   evento se reintenta y va al DLT; en HTTP, 503). No hay default ni se usa un valor vencido.

**Camino anterior, apagado desde el 2026-10-20 y borrado el 2026-10-30** (PR #418: el código, los flags
y las tablas `life_parameters` y `life_parameters_audit` ya no existen). PAR-12 era
global, se pedía a Backoffice al arrancar (traza `par12-startup-load`) y ante cada
`GLOBAL_CONFIGURATION_CHANGED` de `administration.events`, pasaba por
`LifeParametersService.apply` con control de versiones y, mientras `life_parameters` estaba
vacía, se usaba el default 3/3.
(tpi-accounting#229). Lo que queda abierto de ese tópico está abajo.

## Integraciones y decisiones pendientes

| Pendiente | Responsable | Estado / siguiente paso |
| --- | --- | --- |
| Validar `/me`, staff y ranking de extremo a extremo en la mesh | Meli + Cursos + Aylen (Gateway) | #156 y #187 están integradas y las rutas están habilitadas en `prod`. Comprobar identidad, scopes y respuestas 200/403/503 con Cursos real; cerrar #80 solo después de verificar `/me`. |
| Canal de cambios posteriores de PAR-12 en la plataforma | Backoffice (Tema 12), Notifications y Plataforma; Meli adapta el consumer si cambia el tópico | **Sin efecto desde el 2026-10-20** (PAR-12 sale de Cursos y el listener está apagado). Antes: **Tópico confirmado:** `administration.events` volvió al bus el 09/10 (`tpi-system-compose` `c1333c64`), después de que lo sacaran el 05/10, y `AdministrationEventsListener` vuelve a recibir los cambios de PAR-12 en la mesh (ver el [handoff de mensajería](app_doc/persona-8-handoff.md)). Queda abierta la divergencia con el `init-topics.sh` de Tema 11, que todavía no lo lista; `ADMINISTRATION_EVENTS_TOPIC` hace configurable el nombre, así que un cambio de tópico no toca código. |
| Verificar el contrato final de PAR-12 en la mesh | Cursos (Tema 02) y Plataforma; Meli valida Accounting | **Desde el 2026-10-20:** que se mergee tpi-course#178 y que `tpi-system-compose` sume `course.parameters.read` a los `needs` de `accounting-service`; después, ver un alta real contra Cursos. Antes, con Backoffice: Backoffice publica `GLOBAL_CONFIGURATION_CHANGED` en snake_case según la §4.10 de `contratos-kafka` v9 ([tpi-backoffice#163](https://github.com/2026-P4-BE/tpi-backoffice/pull/163) y [#178](https://github.com/2026-P4-BE/tpi-backoffice/pull/178)), verificado en el código de su `develop`. Del evento Accounting solo lee `param_key` y el valor sale del GET (tpi-accounting#229), así que el payload ya no bloquea. Falta ver un cambio de PAR-12 real contra el broker de punta a punta. |
| Resolver M0.6: identificador de auditoría para trabajos sin persona | Equipo; Meli registra la decisión | Excluido del cierre de fase 0 por conflictos aún sin resolver. Se conserva `SystemActor.SYSTEM_USER_ID` provisorio y la decisión abierta en `CLAUDE.md`. |
| Usar `enrollmentId` como key de los eventos de matrícula y baja (M1.3) | Cursos; Meli valida el recorrido | Acordado. Cursos documenta `STUDENT_ENROLLED` con key `enrollmentId` y la [PR #89](https://github.com/2026-P4-BE/tpi-course/pull/89) publica `STUDENT_UNENROLLED` con esa misma key. Las matrículas distintas de una cuenta pueden llegar fuera de orden: si llega el alta nueva antes que la baja anterior, el alta puede agotar los reintentos y terminar en DLT; tras la baja, la cuenta quedaría inactiva hasta reprocesar el alta. Vigilar `accounting_messaging_dlt_total{topic="courses.events"}` y acordar la recuperación; comprobar el recorrido en la mesh durante M1.1. |
