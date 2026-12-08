---
name: nuevo-endpoint
description: Crea un endpoint REST de Accounting (controller en api, DTOs Request/Response y caso de uso en application) bajo ${app.api.private-path}. Lleva @PreAuthorize (capa 1), la regla de negocio en el caso de uso (capa 2), la validación del PROFESOR contra Cursos (capa 3), studentId desde X-User-Id en los endpoints /me, historiales paginados en orden fijo, errores resueltos por @ControllerAdvice y su test. Es solo para HTTP entrante desde el API Gateway. No usar para mensajes Kafka (para eso están nuevo-evento-kafka y nuevo-consumer-idempotente).
---

# nuevo-endpoint

## Jerarquía de reglas

- Manda el `CLAUDE.md` del proyecto (secciones "Integración con el API Gateway" y "Normas de la cátedra — Backend"). Si algo de este skill choca con él, gana el `CLAUDE.md`.
- **Única excepción explícita:** el `studentId` en el DTO del ranking (ver "DTOs de salida"). La regla de este skill es una decisión del usuario del 2026-09-21 y coincide con el modelo; el `CLAUDE.md` todavía no está actualizado.
- Los detalles salen del modelo de Accounting y de `convenciones-api-gateway.md`, buscando con grep. No se leen enteros. El `CLAUDE.md` los ubica en `tpi-accounting/docs/`; confirmar dónde están realmente, porque figura en sus pendientes.
- Si un documento contradice al `CLAUDE.md`, se sigue el `CLAUDE.md` y se le avisa la diferencia al usuario.
- Si la regla no está clara, preguntar. No inventar reglas de negocio.

## Antes de escribir código

1. Correr `no-pisar-trabajo`.
2. Explorar y proponer un plan. No escribir código hasta que el plan esté aprobado.

## Estado del repo (incluirlo en el plan)

- `app.api.private-path=/api/accounting` todavía no está en `src/main/resources/application.properties`. Si falta, se agrega. **[TODO: Verificar vigencia con el repo real]**
- El `pom.xml` no tiene `spring-boot-starter-security`, y sin esa dependencia `@PreAuthorize` no funciona. Agregarla es parte del plan: confirmarlo con el usuario y no inventar versiones. **[TODO: Verificar vigencia con el repo real]**

## Ruta

- Siempre con la propiedad, nunca con el literal:
  ```java
  @RestController
  @RequestMapping("${app.api.private-path}/accounts")
  public class StudentAccountController { ... }
  ```
- Solo existe `private-path`. No hay `public-path` ni endpoints públicos: el API Gateway es la única puerta de entrada HTTP.
- No existe `POST /accounts` ni ningún endpoint de alta de cuenta. La cuenta siempre nace de un evento de matriculación.
- Para que el Gateway exponga el servicio, `ACCOUNTING-SERVICE` tiene que estar en su allowlist; si no, responde 404. Eso se le pide al equipo del Gateway, no se toca desde este repo.
- OpenAPI/Swagger prendido en la base y apagado solo en `prod`. `springdoc.packages-to-scan` apunta a `ar.edu.utn.frc.tup.p4.controllers` (`application.properties`): si el controller va en otro paquete, ajustarlo.

## DTOs

- Siempre un DTO de entrada (`XxxRequest`) y uno de salida (`XxxResponse`). Nunca recibir ni devolver entidades.
- Bean Validation en el Request (`@NotNull`, `@Positive`, `@Valid` en el parámetro).
- Fechas con `LocalDate`, `LocalDateTime` o `ZonedDateTime`, nunca `String`.
- Derivados calculados al armar el Response, por ejemplo `availableBalance = totalBalance - reservedBalance` (no se persiste).
- Contratos en JSON/OpenAPI. No acoplarse a nombres de clases de otro servicio.
- **JSON en snake_case** (`CLAUDE.md`, "Normas de la cátedra — Backend"): cada campo de varias palabras del Request y del Response declara `@JsonProperty("snake_case")` (`@JsonProperty("total_balance") BigDecimal totalBalance`). Los de una sola palabra no llevan nada. Nunca `@JsonNaming` ni una estrategia global. El record nuevo se suma a la lista de `SnakeCaseContractTest`, y el test del controller verifica la clave nueva y que la camelCase no exista.

### DTOs de salida: ranking y detalle público

Son dos endpoints distintos con reglas opuestas sobre el `studentId`:

| Endpoint | DTO (modelo) | `studentId` en la respuesta |
|---|---|---|
| `GET /courses/{courseId}/accounts` (ranking masivo) | `RankingAccountSummaryResponseDto` (en Java, `RankingAccountSummary`): una fila por alumno con `student_id`, `total_lives_lost` y `never_lost_a_life` (en el JSON) | **SÍ, en cada fila.** Es el insumo que necesita el algoritmo de ranking. |
| `GET /courses/{courseId}/accounts/{studentId}/public-detail` (fila ajena del ranking) | `StudentPublicDetailResponseDTO`: `total_balance`, `current_lives`, `total_lives_lost` y `never_lost_a_life` (en el JSON; en Java, `AccountPublicDetail`) | **NO.** El `studentId` llega por path para saber a quién consultar, pero la respuesta no lo repite: el propósito del endpoint es el anonimato. |

- Prohibido "corregir" el DTO del ranking sacándole el `studentId`.
- Prohibido agregar el `studentId` al cuerpo de `public-detail`.
- Accounting no arma el ranking: solo expone `totalLivesLost` como insumo para desempatar.

**[TODO: el `CLAUDE.md` dice hoy "Las respuestas de detalle público (ranking, etc.) no devuelven el `studentId` de nadie". Hay que actualizarlo para que distinga el ranking masivo del detalle público.]**

### Listados de historial: paginación y orden fijo

- Todo listado de historial (movimientos de monedas, de vidas, historial de ítems) es **paginado obligatoriamente** (`Pageable` / `Page<>`).
- El orden es fijo: **`createdDatetime DESC`**. El cliente no lo puede cambiar. Cualquier `sort` que llegue en el pedido se ignora, y el `PageRequest` se arma en el caso de uso con el orden fijo:
  ```java
  PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdDatetime"))
  ```
- El índice que soporta ese orden (cuenta + fecha de creación) va en la migración.

## Autorización (capa 1, capa 2 y capa 3, todas obligatorias)

El Gateway autentica y propaga la identidad, pero no autoriza. Accounting no valida el JWT ni inventa auth propia: arma el `Authentication` de Spring Security a partir de los headers. Esos headers solo son confiables dentro de la red privada del Gateway:
`X-Principal-Type` (`user` o `service`), `X-User-Id` (UUID), `X-User-Roles` (`ALUMNO`, `PROFESOR`, `ADMIN`), `X-Service-Id`, `X-Service-Scopes` (`MS` + scope), `traceparent`, `X-Request-Id`.

- **Capa 1, rol y endpoint:** `@PreAuthorize` en cada método, por ejemplo `@PreAuthorize("hasRole('MS') or hasRole('ADMIN')")`. El rol llega como `PROFESOR`; el modelo a veces escribe `PROFESSOR`, pero el valor real es el del header.
- **Capa 2, regla de negocio:** va en el caso de uso, no en la anotación. Un `ALUMNO` solo consulta su propia cuenta (se compara `X-User-Id` con el `studentId`).
- **Capa 3, validación del PROFESOR contra Cursos:** si el rol es `PROFESOR`, no alcanza con el rol. El caso de uso tiene que validar contra el servicio de Cursos que ese profesor efectivamente dicta el curso sobre el que opera. Si no lo dicta, se rechaza.
  - El `CLAUDE.md` la describe dentro de la regla de negocio (capa 2). Acá se separa para que no se omita, pero igual vive en el caso de uso, no en la anotación.
  - La llamada es sincrónica por la URL fija del Gateway, reenviando el token de la persona tal cual (ver "Si el caso de uso necesita a otro servicio").
  - Si el endpoint de Cursos que confirma esto no está definido, o no está claro qué hacer si Cursos no responde, preguntar.
- El rol `MS` es exclusivo de la comunicación entre microservicios, nunca de una persona.
- Log de auditoría en las acciones críticas.

### Endpoints `/me` (regla inquebrantable)

En cualquier endpoint `/me` (por ejemplo `GET /courses/{courseId}/accounts/me` o `/accounts/me/coins-movements`), el `studentId` sale **exclusivamente** del header `X-User-Id`. Nunca de un parámetro del path, del query ni del body que mande el cliente. Si el pedido trae un `studentId`, se ignora. Así un alumno solo puede operar sobre su propia cuenta.

### Alcance por curso

- Toda consulta que devuelve datos de un alumno puntual se acota por alumno + curso, y ninguna suma ni mezcla montos de distintos cursos para un mismo alumno.
- No es un filtro ciego: hay operaciones legítimas que no filtran por alumno y no son un error. Por ejemplo, el ranking de un curso, la búsqueda de un hold por `holdId`, liberar los holds de una orden o el archivado de un curso completo.

Si no está claro qué rol corresponde a un endpoint, preguntar.

## Si el caso de uso necesita a otro servicio

- Si necesito la respuesta para seguir, es sincrónico por la URL fija del Gateway (configurable). Nunca resolver direcciones por Eureka ni llamar directo al otro servicio.
- Si hay una persona detrás del pedido, su token se reenvía tal cual.
- Si solo aviso que algo pasó, es un evento (`nuevo-evento-kafka`).
- Nunca leer la base de otro servicio.

## Manejo de errores

- Sin `try-catch` genéricos en el controller.
- El caso de uso lanza excepciones de negocio específicas, y el `@ControllerAdvice` global las traduce a códigos HTTP consistentes. El repo ya tiene `dtos/common/ErrorApi` como formato de error. **[TODO: Verificar vigencia con el repo real]**
- Si la excepción es nueva, su handler se agrega en la misma tarea.

## Logs

Cada línea de log incluye `traceId`, `spanId` y `requestId`.

## Tests obligatorios

- Test del endpoint siguiendo el estilo de `src/test/java/ar/edu/utn/frc/tup/p4/controllers/PingControllerTest.java` (`@SpringBootTest` + `MockMvc`). **[TODO: Verificar vigencia con el repo real]** Tiene que cubrir:
  - la respuesta feliz (status y cuerpo del Response),
  - la validación de entrada (400),
  - el rol no permitido (403),
  - la regla de capa 2 (un ALUMNO pidiendo la cuenta de otro: 403),
  - un error de negocio traducido por el `@ControllerAdvice`.
- Test unitario del caso de uso con la regla de negocio.
- Según el endpoint, además:
  - **Capa 3:** un PROFESOR que no dicta el curso recibe 403 (con Cursos simulado).
  - **`/me`:** se usa el `X-User-Id` aunque el cliente mande otro `studentId`.
  - **Ranking y detalle público:** el ranking trae `studentId` en cada fila; `public-detail` no lo trae en el cuerpo.
  - **Historial:** la respuesta viene paginada y ordenada por `createdDatetime DESC`, aunque el cliente pida otro orden.

Correr los tests con `./mvnw verify`, con el wrapper y parado en `tpi-accounting/` (sección "Comandos" del `CLAUDE.md`). La tarea termina con los tests pasando.

## Al terminar

Explicar en lenguaje simple la ruta, el rol requerido, la regla de negocio y los errores posibles.
