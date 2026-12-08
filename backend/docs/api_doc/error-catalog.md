# Catálogo de códigos de error HTTP

Accounting sigue el **contrato común de errores** de los 13 servicios ([tpi-accounting#247](https://github.com/2026-P4-BE/tpi-accounting/issues/247)). Todo error HTTP responde un `ErrorApi` con `Content-Type: application/problem+json` (RFC 9457):

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Invalid value for parameter 'size'",
  "instance": "/api/accounting/courses/c-1/accounts/me/coins-movements",
  "code": "VALIDATION_ERROR",
  "params": {},
  "errors": [
    { "field": "size", "code": "VALIDATION_INVALID_FORMAT", "params": {} }
  ],
  "timestamp": "2026-10-15T14:03:11.204Z",
  "error": "INVALID_PARAMETER",
  "message": "Invalid value for parameter 'size'",
  "path": "/api/accounting/courses/c-1/accounts/me/coins-movements",
  "request_id": "6f1c...",
  "validation_errors": {}
}
```

| Campo | Qué es |
|---|---|
| `type` | Siempre `about:blank`: la causa la dice `code`. Nunca un URI que termine en un slug del Gateway (`not-authenticated`, `service-unavailable`): el `authInterceptor` del front cerraría la sesión o reintentaría solo. |
| `title` | La frase estándar del estado HTTP (`Not Found`, `Conflict`). |
| `detail` | El mismo texto que `message`. |
| `instance` | La misma ruta que `path`. |
| `code` | **El identificador que el front traduce.** Estable, en `SCREAMING_SNAKE_CASE`. Los códigos de negocio llevan el prefijo `ACCOUNTING_`; lo que no es de negocio usa los genéricos del contrato común, que significan lo mismo en todos los servicios. Un código nunca se renombra ni se reutiliza. |
| `params` | Datos variables del mensaje, con claves en camelCase como pide el contrato común (`retryAfterSeconds`, `dependency`). Nunca un detalle interno. `{}` si no hay. |
| `errors` | Un elemento `{field, code, params}` por campo inválido, con los códigos de la tabla de campos. `[]` si no es un error de validación. Nunca trae el valor que mandó el cliente. |
| `message` | Texto en inglés para depurar, sin detalle interno; en un 500 es siempre el mismo. El front solo lo muestra si no conoce el `code`. |
| `request_id` | El `X-Request-Id` del pedido: con ese valor se encuentra el caso en los logs (`docs/observability/logs.md`). |
| `error` | **El campo que el front lee hoy** (`accounting-error.ts`). No cambia de valor hasta que el front confirme que lee `code`; ver la equivalencia más abajo. |
| `validation_errors` | Campo de hoy: nombre del campo Java → mensaje. Lo reemplaza `errors`. |

**`type`, `title`, `detail`, `instance` y `application/problem+json`** son el PR 2 del issue, después de que el front pasó a leer `code` (2026-P4-FE/2026-PIV-TPI-FE#679). Los fija un solo lugar: `ErrorApi.of` los arma (`detail` e `instance` repiten `message` y `path`, así que nunca difieren) y `ProblemJsonContentTypeAdvice` pone el `Content-Type` en toda respuesta cuyo cuerpo es un `ErrorApi`, la responda el advice global, uno acotado a un controller o la cadena de seguridad (401 y 403). Los campos de antes (`error`, `message`, `path`, `request_id`, `validation_errors`) siguen saliendo con los mismos valores hasta que el front deje de leerlos. `POST .../challenge-reservations` no cambia: responde `{reason, code, message}` por contrato con Motor.

**En el OpenAPI** (`/v3/api-docs`, solo en dev; regla 8 del contrato común): `ErrorResponseOpenApiCustomizer` publica `ErrorApi` en `components.schemas`, con `code` como el esquema `AccountingErrorCode` y cada elemento de `errors` como `FieldErrorDetail` con `FieldErrorCode`, y le suma a cada operación una respuesta `default` con `application/problem+json` → `ErrorApi`. Los dos `enum` salen de los tipos Java, así que un código no se puede emitir sin quedar documentado (`ErrorResponseOpenApiTest`). Una operación que declara su propio `default` lo conserva: es el caso de `POST .../challenge-reservations`, que publica `ChallengeReservationRejection`.

## Códigos (`code`)

| `code` | HTTP | Qué pasó | Qué puede hacer el usuario | `params` |
|---|---|---|---|---|
| `ACCOUNTING_ACCOUNT_NOT_FOUND` | 404 | No existe cuenta para ese alumno en ese curso: no está matriculado | Verificar que está inscripto en el curso | — |
| `ACCOUNTING_ACCOUNT_PROVISIONING` | 404 | El alumno ya está matriculado, pero la cuenta todavía se está creando (se crea al recibir el evento de Cursos) | Esperar unos segundos y reintentar | — |
| `ACCOUNTING_ACCOUNT_INACTIVE` | 409 | La cuenta existe pero está dada de baja: el alumno conserva lo que tenía, pero no puede operar | Nada mientras no se vuelva a matricular | — |
| `ACCOUNTING_COIN_HOLD_NOT_FOUND` | 404 | No existe un hold de monedas con ese id. El endpoint es solo para servicios | No aplica | — |
| `ACCOUNTING_INSUFFICIENT_BALANCE` | 409 | El saldo disponible no alcanza para cubrir el monto del hold. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_HOLD_ALREADY_EXISTS` | 409 | La orden ya tiene un hold registrado en cualquier estado. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_INVALID_HOLD_STATE` | 409 | El hold ya no está en estado PENDING o ya venció. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_INVALID_AMOUNT` | 422 | El monto del hold no es positivo. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_INVALID_ORDER_TYPE` | 422 | Solo se acepta DIRECT_PURCHASE por HTTP. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_INVALID_TTL` | 422 | El TTL del hold es inválido. Solo sale de los endpoints de holds | No aplica: lo resuelve Mercado | — |
| `ACCOUNTING_REQUEST_ID_CONFLICT` | 409 | El request_id ya fue utilizado para otra operación diferente | Usar un nuevo request_id | — |
| `ACCOUNTING_LIFE_HOLD_NOT_FOUND` | 404 | No existe un hold de vida con ese id. El endpoint es solo para servicios | No aplica | — |
| `ACCOUNTING_ACCOUNT_BUSY` | 503 | Otra operación tenía la misma cuenta tomada. No se escribió nada. Viene con `Retry-After: 1` | Reintentar en un momento | `retryAfterSeconds` |
| `ACCOUNTING_INSUFFICIENT_LIVES` | 409 | La reserva de un desafío no encontró una vida para reservar. Solo sale de `POST .../challenge-reservations`, que llama Motor | No aplica: lo resuelve Motor | — |
| `ACCOUNTING_CHALLENGE_ALREADY_RESOLVED` | 409 | El intento ya tiene un cierre registrado, o un hold que ya no está pendiente: no se puede volver a reservar. Solo sale de `POST .../challenge-reservations` | No aplica: lo resuelve Motor | — |
| `ACCOUNTING_CHEST_ATTEMPT_CONFLICT` | 409 | El `attempt_id` del cofre ya se usó con otro alumno, curso o monto, también en otra organización. No se escribió nada. Solo sale de `POST .../chest-rewards`, que es solo para servicios | No aplica | — |
| `ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE` | 400 | El premio del cofre supera el tope de un premio (`app.coins.chest-reward.max-amount`, 100.000 por defecto). No se escribió nada. Es 400 a propósito: el backend del cofre toma un 400 como rechazo definitivo y no lo reintenta. Solo sale de `POST .../chest-rewards` | No aplica | — |
| `ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW` | 422 | El saldo del alumno superaría 9.999.999.999,99. No se escribió nada; un reintento entra si el saldo bajó. Solo sale de `POST .../chest-rewards` | No aplica | — |
| `ACCOUNTING_COIN_GRANT_ID_CONFLICT` | 409 | El `grant_id` ya se usó con otro monto, motivo, operación o destinatarios, o coincide con el `event_id` de un mensaje de Kafka. No se escribió nada. Solo sale de `POST .../coin-grants` | Es un error del front: generar un `grant_id` nuevo y volver a confirmar | — |
| `ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED` | 409 | La cohorte está archivada: no se mueven monedas a mano. No se escribió nada | Avisar que el curso está archivado | — |
| `ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS` | 422 | Ningún alumno pedido puede recibir el movimiento: sin cuenta, inactivo o, en un débito, sin saldo disponible. No se escribió nada y el `grant_id` no quedó usado | Revisar la selección | — |
| `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW` | 422 | El saldo de algún alumno superaría 9.999.999.999,99. No se acreditó a nadie | Corregir el monto, con un `grant_id` nuevo | — |
| `ACCOUNTING_COIN_GRANT_DEBIT_DISABLED` | 422 | Quitar monedas está apagado por configuración (`app.coins.grant.debit-enabled`) | Ocultar la opción: la dice `GET .../coin-grants/policy` | — |
| `ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED` | 422 | Esa forma de elegir destinatarios está apagada por configuración (`app.coins.grant.allowed-targets`) | Ocultar la opción: la dice `GET .../coin-grants/policy` | — |
| `ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED` | 422 | El monto supera el tope por alumno que definió el admin (`t08.coin_grants.max_amount`) | Bajar el monto; el tope lo dice `GET .../coin-grants/policy` | — |
| `ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS` | 422 | La operación supera el tope de alumnos (`app.coins.grant.max-students`) | Elegir menos alumnos; el tope lo dice `GET .../coin-grants/policy` | — |
| `ACCOUNTING_COIN_GRANT_ENTRY_NOT_FOUND` | 404 | El ajuste a anular no existe en esa cohorte, es de otra organización o no es un ajuste manual | Recargar el listado de ajustes | — |
| `ACCOUNTING_COIN_GRANT_ALREADY_VOIDED` | 409 | El ajuste ya estaba anulado | Recargar el listado: ya figura anulado | — |
| `ACCOUNTING_COIN_GRANT_VOID_ID_CONFLICT` | 409 | El `void_id` ya se usó con otro ajuste o con otro motivo | Generar un `void_id` nuevo | — |
| `ACCOUNTING_COIN_GRANT_VOID_INSUFFICIENT_BALANCE` | 422 | Anular una acreditación quitaría monedas que el alumno ya gastó o tiene reservadas. No se escribe nada | Explicar que el alumno ya no tiene esas monedas disponibles | — |
| `ACCOUNTING_COIN_GRANT_VOID_BALANCE_OVERFLOW` | 422 | Anular un descuento dejaría el saldo por encima de 9.999.999.999,99. No se escribe nada | No reintentar | — |
| `ACCOUNTING_COIN_GRANT_VOID_NOT_AUTHOR` | 403 | Un profesor intentó anular un ajuste que hizo otra persona: solo puede anular los suyos. No se escribe nada | No reintentar; lo anula quien lo hizo o un ADMIN | — |
| `ACCOUNTING_RESERVATION_IN_PROGRESS` | 503 | La cuenta está tomada por otra operación (timeout de lock o deadlock) o hay otra reserva del mismo intento en curso. Con `Retry-After`. No es un rechazo: hay que reintentar. Solo sale de `POST .../challenge-reservations` | No aplica: lo reintenta Motor | — |
| `ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE` | 503 | No se pudo obtener de Cursos la configuración de vidas (PAR-12) de la cohorte: Cursos no responde, rechaza la consulta o devuelve un valor inutilizable | Reintentar más tarde. Si persiste, es un 403 de Cursos (falta `course.parameters.read` o la cohorte está inactiva): no se resuelve reintentando | — |
| `VALIDATION_ERROR` | 400 | Uno o más campos o parámetros inválidos, o uno obligatorio que falta; el detalle está en `errors` | Corregir los campos indicados | — |
| `BAD_REQUEST` | 400 | El cuerpo no es JSON válido o no tiene la forma esperada, o la URL no está permitida (`error` = `REQUEST_REJECTED`: doble barra, punto y coma o un punto codificado, que el firewall de Spring Security rechaza antes de llegar a una ruta) | Nada: es un error del cliente | — |
| `UNAUTHENTICATED` | 401 | El pedido llegó sin una identidad válida del Gateway, o la sesión de la persona venció | Volver a iniciar sesión | — |
| `FORBIDDEN` | 403 | El rol no habilita el pedido, o un PROFESOR o GESTOR no está asignado a esa cohorte, o un ALUMNO pidió una cuenta que no es la suya | Nada: no tiene permiso | — |
| `ROUTE_NOT_FOUND` | 404 | La ruta no existe | Nada: es un error del cliente | — |
| `METHOD_NOT_ALLOWED` | 405 | La ruta existe, pero no con ese método HTTP | Nada: es un error del cliente | `method`, `allowed` |
| `UNSUPPORTED_MEDIA_TYPE` | 415 | La ruta no acepta ese `Content-Type` | Nada: es un error del cliente | `allowed` |
| `NOT_ACCEPTABLE` | 406 | La ruta no puede responder en ningún tipo que permita el `Accept` del pedido (por ejemplo `text/html` en una ruta JSON). El cuerpo sale igual en `application/problem+json` | Nada: es un error del cliente; mandar `Accept: application/json` o no mandarlo | `allowed` |
| `SERVICE_UNAVAILABLE` | 503 | Otro servicio no responde o falta su configuración, o Accounting no consiguió a tiempo una conexión a su base (`error` = `SERVICE_BUSY`: pool agotado por carga, MySQL sin responder, o credenciales o base que cambiaron con el servicio arriba, porque Hikari informa igual toda conexión que no pudo entregar; no se escribió nada y viene siempre con `Retry-After: 2`, el doble que `ACCOUNTING_ACCOUNT_BUSY`, porque una saturación del pool dura más que un lock y reintentar al segundo la alimenta). También `SERVICE_BUSY`, con el mismo `Retry-After: 2`, en una lectura de docentes o ADMIN de una cohorte u organización entera (economía, movimientos, ajustes manuales de la organización, reportes de conciliación; #528): no consiguió lugar entre las `app.analytics.max-concurrent` que corren a la vez, o una de sus consultas pasó su tope de tiempo (`app.analytics.query-timeout`). Achicar la ventana de fechas ayuda en el segundo caso. Puede venir con `Retry-After` | Reintentar en unos minutos; con `SERVICE_BUSY`, después del `Retry-After` | `dependency` (`courses`, `backoffice`, `identity`), `retryAfterSeconds` |
| `BAD_GATEWAY` | 502 | Otro servicio respondió algo que Accounting no pudo usar | Reintentar; si sigue, reportarlo con el `request_id` | `dependency` |
| `INTERNAL_ERROR` | 500 | Un error que nadie previó. El detalle queda solo en el log | Reportarlo con el `request_id` | — |

## Códigos por campo (`errors[].code`)

| `code` | Cuándo | `params` |
|---|---|---|
| `VALIDATION_REQUIRED` | El campo, parámetro o header falta o está vacío | — |
| `VALIDATION_OUT_OF_RANGE` | Número o largo fuera de rango | `min`, `max` cuando la regla los tiene |
| `VALIDATION_INVALID_FORMAT` | El valor no tiene el formato esperado (una fecha, un UUID, un número) | — |
| `VALIDATION_INVALID_VALUE` | Cualquier otra regla del campo | — |
| `ACCOUNTING_TIME_WINDOW_INVALID` | La ventana de un historial está invertida o vacía: `from` no es anterior a `to`. Va sobre el campo `from` | — |

Las validaciones que se hacen a mano también llenan `errors`, con el nombre del parámetro de la URL tal como viaja (`page`, `size`, `from`, `batchSize`, `studentId`, `courseId`):

| Endpoint | Qué se valida | `errors[]` |
|---|---|---|
| Historiales de monedas y de vidas | `page` negativa | `page`, `VALIDATION_OUT_OF_RANGE`, `min: 0` |
| Historiales de monedas y de vidas | `size` fuera de 1 a 100 | `size`, `VALIDATION_OUT_OF_RANGE`, `min: 1`, `max: 100` |
| Historial de vidas | `page` tan alta que el primer registro no entra en un entero | `page`, `VALIDATION_OUT_OF_RANGE`, `min: 0`, `max` (la última página posible para ese `size`) |
| Historiales de monedas y de vidas | `from` no es anterior a `to` | `from`, `ACCOUNTING_TIME_WINDOW_INVALID` |
| Historial de ítems (ADMIN) | `page` negativa o `size` fuera de 1 a 100 | igual que los historiales |
| Inventario e historial de ítems (ADMIN) | `studentId` o `courseId` vacío | un `VALIDATION_REQUIRED` por cada uno que falta |
| Conciliaciones de monedas y de vidas | `batchSize` fuera de 1 a 500 | `batchSize`, `VALIDATION_OUT_OF_RANGE`, `min: 1`, `max: 500` |

## Códigos de resultado (respuestas exitosas)

Una respuesta 200 que cuenta un resultado que varía lo manda como `code`, igual que un error, y el front lo traduce con la misma tabla de textos. Viven en el enum `AccountingResultCode`, separado de `AccountingErrorCode` porque su HTTP no lo fija el código: van en un 200, y `ACCOUNTING_ITEM_NOT_AVAILABLE` también sale en el 409 de `challenge-reservations`, con el mismo significado. Ningún nombre se repite entre los dos. El campo de hoy (`reason`, `detail`) sigue saliendo igual.

| `code` | Dónde | Qué pasó |
|---|---|---|
| `ACCOUNTING_ITEM_NOT_AVAILABLE` | `rejected[].code` de `PUT .../accounts/me/items/equipped`; también el `code` del 409 de `POST .../challenge-reservations` | El ítem no está en un estado que se pueda equipar o desequipar (reservado para un desafío o consumido). En la reserva, un ítem equipado dejó de estar disponible antes de reservarlo |
| `ACCOUNTING_ITEM_NOT_OWNED` | `rejected[].code` de `PUT .../accounts/me/items/equipped` | El ítem es de otra cuenta |
| `ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED` | `rejected[].code` de `PUT .../accounts/me/items/equipped` | La compra que acreditó el ítem todavía no se confirmó |
| `ACCOUNTING_ITEM_ROW_NOT_ALLOWED` | `rejected[].code` de `PUT .../accounts/me/items/equipped` | La fila elegida no admite el alcance del ítem (por ejemplo, uno de solo prácticos en Teóricos). Si el ítem ya estaba equipado, queda en la fila que tenía |
| `ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW` | `rejected[].code` de `PUT .../accounts/me/items/equipped` | Ya hay otra instancia equipada con el mismo `item_effect` en esa fila. La instancia rechazada queda sin equipar; el mismo efecto en otra fila sí se admite |
| `ACCOUNTING_ITEM_EXPIRED` | `rejected[].code` de `PUT .../accounts/me/items/equipped` | Un boost por tiempo que ya terminó no se equipa. Desequiparlo no se bloquea |
| `ACCOUNTING_RECONCILIATION_FAILED` | `failures[].code` de `GET .../coins-reconciliation`; `results[].code` de `GET .../lives-reconciliation` | Una cuenta no se pudo leer durante la conciliación; el resto del lote siguió. `reason` (monedas) y `detail` (vidas) quedan como detalle técnico. En vidas, `code` es `null` en cualquier otro resultado |

## Equivalencia con `reason` de `rejected[]` (equipar)

| `reason` | `code` |
|---|---|
| `ITEM_NOT_AVAILABLE` | `ACCOUNTING_ITEM_NOT_AVAILABLE` |
| `ITEM_NOT_OWNED_BY_STUDENT` | `ACCOUNTING_ITEM_NOT_OWNED` |
| `PURCHASE_NOT_CONFIRMED` | `ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED` |
| `ROW_NOT_ALLOWED` | `ACCOUNTING_ITEM_ROW_NOT_ALLOWED` |
| `DUPLICATE_EFFECT_IN_ROW` | `ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW` |
| `ITEM_EXPIRED` | `ACCOUNTING_ITEM_EXPIRED` |

## Equivalencia con `reason` de `challenge-reservations`

`POST .../challenge-reservations` responde `{reason, code, message}` por contrato con Motor, no un `ErrorApi`. Motor decide por `reason`, que no cambia; `code` es el del contrato común. `INVALID_REQUEST` tiene dos códigos: `VALIDATION_ERROR` si un campo no pasa la validación y `BAD_REQUEST` si el cuerpo no se puede leer. Los motivos, sus códigos y el HTTP viven en `ChallengeReservationRejectionCause`.

| `reason` | `code` |
|---|---|
| `ACCOUNT_NOT_FOUND` | `ACCOUNTING_ACCOUNT_NOT_FOUND` |
| `ACCOUNT_INACTIVE` | `ACCOUNTING_ACCOUNT_INACTIVE` |
| `INSUFFICIENT_LIVES` | `ACCOUNTING_INSUFFICIENT_LIVES` |
| `CHALLENGE_ALREADY_RESOLVED` | `ACCOUNTING_CHALLENGE_ALREADY_RESOLVED` |
| `RESERVATION_IN_PROGRESS` | `ACCOUNTING_RESERVATION_IN_PROGRESS` |
| `ITEM_NOT_AVAILABLE` | `ACCOUNTING_ITEM_NOT_AVAILABLE` |
| `INVALID_REQUEST` | `VALIDATION_ERROR` o `BAD_REQUEST` |

## Equivalencia con `error` (lo que el front lee hoy)

Varias causas de hoy comparten `code`. El HTTP es siempre el del `code`.

| `error` | `code` |
|---|---|
| `UNAUTHENTICATED` | `UNAUTHENTICATED` |
| `ACCESS_FORBIDDEN` | `FORBIDDEN` |
| `ORGANIZATION_MISMATCH` | `FORBIDDEN` |
| `ORGANIZATION_REQUIRED` | `FORBIDDEN` |
| `ACCOUNT_NOT_FOUND` | `ACCOUNTING_ACCOUNT_NOT_FOUND` |
| `ACCOUNT_NOT_YET_PROVISIONED` | `ACCOUNTING_ACCOUNT_PROVISIONING` |
| `ACCOUNT_INACTIVE` | `ACCOUNTING_ACCOUNT_INACTIVE` |
| `CHEST_ATTEMPT_CONFLICT` | `ACCOUNTING_CHEST_ATTEMPT_CONFLICT` |
| `CHEST_REWARD_AMOUNT_TOO_LARGE` | `ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE` |
| `CHEST_REWARD_BALANCE_OVERFLOW` | `ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW` |
| `COIN_GRANT_ID_CONFLICT` | `ACCOUNTING_COIN_GRANT_ID_CONFLICT` |
| `COIN_GRANT_COHORT_ARCHIVED` | `ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED` |
| `COIN_GRANT_NO_ELIGIBLE_STUDENTS` | `ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS` |
| `COIN_GRANT_BALANCE_OVERFLOW` | `ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW` |
| `COIN_GRANT_DEBIT_DISABLED` | `ACCOUNTING_COIN_GRANT_DEBIT_DISABLED` |
| `COIN_GRANT_TARGET_NOT_ALLOWED` | `ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED` |
| `COIN_GRANT_AMOUNT_LIMIT_EXCEEDED` | `ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED` |
| `COIN_GRANT_TOO_MANY_STUDENTS` | `ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS` |
| `COIN_GRANT_ENTRY_NOT_FOUND` | `ACCOUNTING_COIN_GRANT_ENTRY_NOT_FOUND` |
| `COIN_GRANT_ALREADY_VOIDED` | `ACCOUNTING_COIN_GRANT_ALREADY_VOIDED` |
| `COIN_GRANT_VOID_ID_CONFLICT` | `ACCOUNTING_COIN_GRANT_VOID_ID_CONFLICT` |
| `COIN_GRANT_VOID_INSUFFICIENT_BALANCE` | `ACCOUNTING_COIN_GRANT_VOID_INSUFFICIENT_BALANCE` |
| `COIN_GRANT_VOID_BALANCE_OVERFLOW` | `ACCOUNTING_COIN_GRANT_VOID_BALANCE_OVERFLOW` |
| `COIN_GRANT_VOID_NOT_AUTHOR` | `ACCOUNTING_COIN_GRANT_VOID_NOT_AUTHOR` |
| `HOLD_NOT_FOUND` | `ACCOUNTING_COIN_HOLD_NOT_FOUND` |
| `INSUFFICIENT_BALANCE` | `ACCOUNTING_INSUFFICIENT_BALANCE` |
| `HOLD_ALREADY_EXISTS` | `ACCOUNTING_HOLD_ALREADY_EXISTS` |
| `INVALID_HOLD_STATE` | `ACCOUNTING_INVALID_HOLD_STATE` |
| `INVALID_AMOUNT` | `ACCOUNTING_INVALID_AMOUNT` |
| `INVALID_ORDER_TYPE` | `ACCOUNTING_INVALID_ORDER_TYPE` |
| `INVALID_TTL` | `ACCOUNTING_INVALID_TTL` |
| `REQUEST_ID_CONFLICT` | `ACCOUNTING_REQUEST_ID_CONFLICT` |
| `MALFORMED_COMMAND` | `BAD_REQUEST` |
| `LIFE_HOLD_NOT_FOUND` | `ACCOUNTING_LIFE_HOLD_NOT_FOUND` |
| `RESOURCE_NOT_FOUND` | `ROUTE_NOT_FOUND` |
| `METHOD_NOT_ALLOWED` | `METHOD_NOT_ALLOWED` |
| `UNSUPPORTED_MEDIA_TYPE` | `UNSUPPORTED_MEDIA_TYPE` |
| `NOT_ACCEPTABLE` | `NOT_ACCEPTABLE` |
| `INVALID_PARAMETER` | `VALIDATION_ERROR` |
| `INVALID_QUERY` | `VALIDATION_ERROR` |
| `INVALID_REQUEST_BODY` | `BAD_REQUEST` |
| `REQUEST_REJECTED` | `BAD_REQUEST` |
| `VALIDATION_ERROR` | `VALIDATION_ERROR` |
| `RESOURCE_BUSY` | `ACCOUNTING_ACCOUNT_BUSY` |
| `SERVICE_BUSY` | `SERVICE_UNAVAILABLE` |
| `DEPENDENCY_UNAVAILABLE` | `SERVICE_UNAVAILABLE` |
| `DEPENDENCY_ERROR` | `BAD_GATEWAY` |
| `POLICY_UNAVAILABLE` | `SERVICE_UNAVAILABLE` |
| `LIFE_PARAMETERS_UNAVAILABLE` | `ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE` |
| `INTERNAL_ERROR` | `INTERNAL_ERROR` |

`POLICY_UNAVAILABLE` está mapeado pero hoy ningún flujo lo produce: por eso no tiene un `code` propio (el contrato común no admite códigos que el servicio nunca emite).

## Qué no está en este catálogo todavía

- **Los motivos de los rechazos por Kafka** (`LIQUIDATION_REJECTED`, `HOLD_REJECTED`, `COLLECTIVE_PURCHASE_REJECTED`, `LIFE_PURCHASE_REJECTED`) son contratos de mensajería: están en `docs/contracts/accounting-service.asyncapi.yaml`.

## Cómo se agrega un código

Los `code` viven en el enum `AccountingErrorCode`, que fija su HTTP; las causas (el `error` de hoy) en `ApiErrorCode`, cada una con su `code`; los de campo en `FieldErrorCode`; los de las respuestas exitosas en `AccountingResultCode`; los rechazos de `challenge-reservations` en `ChallengeReservationRejectionCause`. `ErrorApi.of` y `BusinessException` solo aceptan `ApiErrorCode`, así que un código escrito a mano no compila. Un código nuevo entra en el enum y en la tabla que corresponde de este archivo **en el mismo PR**: si falta la fila, sobra una o el HTTP no coincide, `ErrorCodeCatalogTest` hace fallar el build. Avisarle al front.
