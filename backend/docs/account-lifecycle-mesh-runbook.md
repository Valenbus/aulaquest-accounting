# Recorrido de cuenta en la mesh (G12-HU53)

Esta guía indica cómo registrar la prueba con Cursos, Backoffice, Gateway, Kafka y MySQL reales.
Los tests locales no sustituyen la evidencia de este recorrido. Guardar por cada paso el
`eventId`, el `enrollmentId`, el `traceId`, el estado HTTP y la hora; conservar los identificadores
en el registro privado de la prueba, sin copiar tokens ni datos personales a tickets o logs.

## Preparación

1. Confirmar que Accounting consume `courses.events`, que la consulta de cuentas está habilitada
   en el perfil efectivo de la mesh y que el Gateway reenvía la sesión del alumno. En `dev`, el
   flag de consultas debe habilitarse explícitamente; la configuración de `prod` se sigue en
   [M0.5](account-closeout.md). Verificar además la credencial de servicio de
   Accounting para consultar Cursos y Backoffice.
2. **Desde el 2026-10-20 PAR-12 sale de Cursos por cohorte:** pedir el valor con
   `GET /api/course/course-cohorts/{id}/parameters/PAR-12` y verificar que `current_lives` de la cuenta
   nueva sea `value.initial_lives`. Para distinguirlo del valor de plataforma, usar una cohorte
   con un override de `initial_lives` distinto. Si Cursos no responde, la matrícula no abre la
   cuenta: el evento se reintenta y va a `courses.events.DLT`. El camino anterior (PAR-12 global
   de Backoffice, la tabla `life_parameters` y la traza `par12-startup-load`) se borró el
   2026-10-30 (PR #418).
3. Registrar la key Kafka de matrícula y baja. El acuerdo final con Cursos es `enrollmentId`
   ([Cursos #89](https://github.com/2026-P4-BE/tpi-course/pull/89)); la historia de Taiga aún
   dice `courseCohortId`. Una rematrícula crea otro `enrollmentId`, por lo que esta key por sí
   sola no demuestra orden entre la baja anterior y el alta nueva. Registrar partición, offset
   y resultado final del caso seguido, sin asumir esa garantía.

## Pasos y evidencia

| Paso | Disparador | Resultado a comprobar |
| --- | --- | --- |
| Alta | Matricular al alumno en Cursos; `STUDENT_ENROLLED` en `courses.events` | El listener informa `CREATED`; existe una cuenta activa y un único `INITIAL_CREDIT` con `source_reference_id=enrollmentId`, cantidad igual al `value.initial_lives` que devuelve Cursos para la cohorte. |
| Consulta propia | `GET /api/accounting/courses/{courseId}/accounts/me` por el Gateway, con la sesión del alumno | `200` con `current_lives` igual a la cantidad del `INITIAL_CREDIT`, `is_active=true` y `max_lives` igual al valor vigente de PAR-12. La cohorte sale de la URL y el alumno de `X-User-Id`, no del cuerpo. Cursos confirma la membresía real. Un alumno que no participa en la cohorte o un token de staff recibe `403`; si Cursos no responde, `503`; si la cuenta todavía no existe, `404`. Probar también la consulta de staff y ranking con sus identidades correspondientes. |
| Baja | Dar de baja la matrícula en Cursos; `STUDENT_UNENROLLED` | El listener informa `DEACTIVATED`; la misma cuenta queda `is_active=0`, `deletion_reason=STUDENT_UNENROLLED`. Verificar liberación de holds e ítems aplicables. |
| Rematrícula | Matricular otra vez al mismo alumno en la misma cohorte abierta | El listener informa `REACTIVATED`; se conserva el `id` de cuenta, se actualiza `enrollment_id`, vuelve `is_active=1` y `deletion_reason=NULL`. No se crea otro `INITIAL_CREDIT`. Si la cohorte está cerrada, el evento reintenta y termina en el DLT. |

Repetir baja y rematrícula consecutivas y anotar el orden observado de publicación, partición,
offset y procesamiento. Si el resultado no es la misma cuenta activa, guardar ambos `eventId`
y revisar `courses.events.DLT` y el orden de entrega antes de cerrar la historia.

## Consultas de base

Usar solo identificadores del caso de prueba en MySQL de la mesh. `courseId` del endpoint
representa el `course_cohort_id` de la cuenta.

```sql
SELECT id, enrollment_id, is_active, deletion_reason, current_lives,
       reserved_lives, total_balance, created_datetime, last_updated_datetime
FROM student_accounts
WHERE student_id = :student_id AND course_cohort_id = :course_cohort_id;

SELECT id, movement_type, quantity, lives_after, source_reference_id,
       created_datetime
FROM lives_ledgers
WHERE account_id = :account_id
ORDER BY created_datetime, id;

SELECT organization_id, event_id, event_type, source_service, processed_at
FROM processed_events
WHERE event_id IN (:enrolled_event_id, :unenrolled_event_id,
                   :reenrolled_event_id);
-- La clave es (organization_id, event_id): con mas de una organizacion, filtrar tambien
-- por organization_id.
```

No modificar ledgers para preparar el caso: son append-only por diseño de la aplicación y, desde `V20261117184244__ledgers_db_immutability.sql`, también en la base (rechaza `UPDATE` y `DELETE`). Antes de desplegar esa migración, ver `docs/runbooks/ledgers-precheck-inmutabilidad.md`.

## Encontrar el caso por traza

El listener de Cursos registra `eventType`, `eventId`, `enrollmentId` y el resultado de cada
evento. Hoy Cursos no manda `traceparent` en Kafka: para los pasos de alta, baja y rematrícula,
buscar por `eventId` y `enrollmentId`. Los pedidos HTTP continúan el `traceparent` del Gateway
y la llamada a Cursos usa esa traza; guardar su `traceId` por pedido. Si Cursos agrega ese
header en el futuro, Kafka podrá continuar la traza del productor.

El GET inicial de PAR-12 usa su traza `par12-startup-load`. Para el evento posterior de PAR-12,
buscar `PAR-12 event <eventId> ... processed: <resultado>` y comprobar la versión en la base.
Consultar [tracing.md](observability/tracing.md) para la propagación y
[logs.md](observability/logs.md) para el formato. Si un evento falta, revisar también el tópico
DLT y el estado de los listeners; no interpretar el silencio del log como éxito.

## Registro de ejecución

La evidencia de la ejecución real debe enlazarse desde la tarea de Taiga o la issue de
integración. Para cada paso anotar fecha, entorno y perfil, versión de PAR-12, key/partición/
offset de Kafka, `eventId`, `enrollmentId`, `traceId` de los pedidos HTTP, respuesta HTTP y
resultado de las consultas anteriores.
El recorrido queda pendiente hasta que esos datos existan para una corrida en la mesh.
