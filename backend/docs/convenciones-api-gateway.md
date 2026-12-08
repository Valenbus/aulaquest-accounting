# Convenciones de integración con el API Gateway

Fuente: presentación "Convenciones de integración con el API Gateway", del equipo API Gateway / users-service (Identity & Users, Topic 01). UTN FRC · TUP.

Resume las properties, el discovery de Eureka y el contrato de rutas que cada microservicio tiene que respetar para conectarse al Gateway.

## 1. Límite de responsabilidad

**El Gateway autentica, rutea y propaga. No autoriza por rol.**

- **Autentica:** valida firma RS256 contra JWKS, `iss`, `aud` y `exp`. Es la única capa que hace esta verificación.
- **Rutea:** deriva `/api/{nombre}/**` desde Eureka. No hay rutas declaradas a mano.
- **Propaga identidad:** reinyecta headers validados (`X-User-Roles`, `X-Service-Scopes`, `traceparent`, etc.) hacia el microservicio.

Lo que el Gateway **no** hace:

- No decide si un rol puede acceder a un endpoint ni a un dato puntual. Eso vive en el microservicio con `@PreAuthorize` (sección 8).
- No expone automáticamente todo lo que se registra en Eureka: hace falta un opt-in explícito en una allowlist (sección 5).
- No inventa un mecanismo de auth propio para el servicio: se consume el token y los headers ya validados, tal cual llegan.

## 2. Contrato de nombres

Tres lugares, un mismo `{nombre}`. Si estos tres valores no coinciden, el path que genera el Gateway no va a ser el esperado.

| Repositorio | Eureka | Gateway externo |
| --- | --- | --- |
| `tpi-{nombre}` | `spring.application.name={nombre}-service` | `/api/{nombre}/**` |
| `tpi-users` | `users-service` | `/api/users/**` |

- **Repositorio:** convención organizativa, no participa del ruteo.
- **Eureka:** único valor del que parte `DiscoveryLocatorConfig`.
- **Gateway:** se deriva del `serviceId` (minúsculas, sin `-service`).

Ejemplo real: repo `tpi-users` · Eureka `users-service` · Gateway `/api/users/**`.

## 3. Config de Eureka client

`application.properties` que va en cada microservicio:

```properties
spring.application.name={nombre}-service

eureka.client.service-url.defaultZone=${EUREKA_URL:http://localhost:8761/eureka/}
eureka.client.register-with-eureka=true
eureka.client.fetch-registry=false
eureka.client.healthcheck.enabled=true
```

- **`fetch-registry=false`:** el microservicio no resuelve direcciones de otros servicios por su cuenta. Todo pasa siempre por el Gateway con URL fija. Solo el Gateway necesita `fetch-registry=true`, porque es el único que hace `lb://`.
- **`healthcheck.enabled=true`:** habilita que Eureka use el estado real de Actuator (no solo el heartbeat) para saber si la instancia está lista para recibir tráfico.

Regla simple: "yo resuelvo direcciones" (`lb://`) es un rol exclusivo del api-gateway. Todos los demás microservicios son "a mí me encuentran", nunca al revés.

## 4. Path base URL

Dos prefijos por servicio, uno público y uno privado:

| Property | Cuándo se usa | Valor |
| --- | --- | --- |
| `app.api.public-path` | Sin JWT. Login, registro, refresh, JWKS well-known, token de servicio. | `/api/{nombre}/public` |
| `app.api.private-path` | JWT obligatorio. Cubre requests de persona y de servicio (rol MS): lo que cambia es el rol del token, no el prefijo. | `/api/{nombre}` |

Ejemplo (`application.properties` y controller):

```properties
app.api.public-path=/api/users/public
app.api.private-path=/api/users
```

```java
@RestController
@RequestMapping("${app.api.public-path}/auth")
public class AuthController {
  // POST /api/users/public/auth/login
}
```

## 5. Descubrimiento no es exposición

Registrarse en Eureka no expone el servicio. El Gateway sigue sin declarar rutas a mano: las genera `DiscoveryLocatorConfig` a partir de Eureka. Pero un servicio registrado que no matchea la allowlist responde **404**: no queda expuesto por default.

Configuración del api-gateway (`application.yml`):

```properties
spring.cloud.gateway.discovery.locator.enabled=true
spring.cloud.gateway.discovery.locator.include-expression=
  "'USERS-SERVICE,MAILING-SERVICE,...'.contains(serviceId)"
```

Para sumar un microservicio a la plataforma:

1. **Nombre válido:** acordar `{nombre}` con el equipo de Identity & Users (coincide en repo, Eureka y path).
2. **Opt-in en la allowlist:** pedir la inclusión de tu `{NOMBRE}-SERVICE` en el `include-expression` del Gateway.
3. **Contrato acordado:** rutas public/private definidas y headers de identidad consumidos correctamente.
4. **Pruebas:** confirmar el 404 si no estás admitido, y el path final esperado una vez admitido.

## 6. Identidad propagada: headers que recibe el microservicio

Ya vienen validados por el Gateway. `IdentityPropagationFilter` borra primero cualquier header entrante con estos nombres (anti-spoofing) y después inyecta el set real.

| Header | Cuándo viene | Valor |
| --- | --- | --- |
| `X-Principal-Type` | Siempre | `user` o `service` |
| `X-User-Id` | Principal-Type: user | UUID de la persona (`sub`) |
| `X-Service-Id` | Principal-Type: service | `sub` del servicio llamador |
| `X-User-Roles` | Principal-Type: user | `ALUMNO`, `PROFESOR`, `ADMIN` |
| `X-Service-Scopes` | Principal-Type: service | `MS` + el scope del token |
| `traceparent` | Siempre | W3C Trace Context |
| `X-Request-Id` | Siempre | Id de request, para correlacionar logs |

Son confiables **solo dentro de la red privada del Gateway**: sin esa frontera de red, ningún header es confiable.

## 7. Contrato de token: persona vs. servicio (rol MS)

**Token de persona** (`type: "user"`):

- Se reenvía tal cual entre microservicios cuando hay una persona detrás del pedido.
- Lleva el rol real de la persona: `ALUMNO`, `PROFESOR` o `ADMIN`.
- No se cambia por un token de servicio en medio de la cadena de llamadas.

**Token de servicio** (rol `MS`):

- Sirve para jobs, tareas programadas o cualquier proceso que actúa como sistema.
- El rol `MS` es exclusivo de la comunicación entre micros. Nunca se asigna a una persona.
- `aud` valida el destino real. `scope` acota qué puede hacer ese servicio puntual.
- `on_behalf_of` (opcional): sirve para trazabilidad, no otorga permisos de esa persona.

La regla en una frase: el Gateway rechaza un token de servicio cuyo `aud` no coincide con el destino real. Un token emitido para hablar con Cursos no se puede reusar contra Usuarios.

## 8. Responsabilidad del microservicio: la autorización

El Gateway no autoriza por rol, ni de persona ni de servicio. El microservicio recibe el rol ya verificado en `X-User-Roles` / `X-Service-Scopes` y decide con `@PreAuthorize`. La autorización vive entera en el microservicio, en dos capas:

- **Capa 1, rol ↔ endpoint:** ¿este rol puede llamar esta ruta? Se valida con la anotación, leyendo el rol ya propagado por el Gateway.
- **Capa 2, regla de negocio:** ¿puede hacer esto con estos datos puntuales? Se valida en la lógica del caso de uso, no en la anotación.

Ejemplo de endpoint compartido entre servicio y persona ADMIN:

```java
@PreAuthorize("hasRole('MS') or hasRole('ADMIN')")
@GetMapping("/profile/{id}")
public UserProfile getProfile(@PathVariable UUID id) { ... }
```

Se prefiere `@PreAuthorize` sobre `@RolesAllowed`: soporta SpEL para combinar rol + condición de negocio en una sola anotación, y se integra de forma nativa con el `Authentication` que se arma desde los headers propagados.

## 9. Checklist para sumar un microservicio a la plataforma

1. **Acordar `{nombre}`:** mismo valor en el repo (`tpi-{nombre}`), en Eureka (`spring.application.name`) y en el path externo.
2. **Config de Eureka:** `register-with-eureka=true`, `fetch-registry=false`, `healthcheck.enabled=true`.
3. **Rutas public/private:** `app.api.public-path` y `app.api.private-path` definidos y usados en los `@RequestMapping`.
4. **Pedir la allowlist:** solicitar la inclusión de `{NOMBRE}-SERVICE` en el `include-expression` del Gateway.
5. **Consumir headers, no reinventar:** armar el `Authentication` desde `X-User-Roles` / `X-Service-Scopes` y autorizar con `@PreAuthorize`.
6. **Loguear el trace id:** incluir `traceparent` / `X-Request-Id` en cada línea de log, para trazabilidad de punta a punta.

Dudas o pedidos de allowlist: equipo Identity & Users (api-gateway / users-service).
