---
slug: contratos-kafka
title: Contratos de Eventos Apache Kafka
description: Especificación técnica oficial de arquitectura DDD, 1 dominio = 1 tópico general, envelope
  de 6 campos con event_version y organization_id obligatorio en eventos de tenant, y catálogo de payloads.
when_to_use: Usar al publicar o consumir eventos en Kafka, definir payloads de eventos, configurar productores
  o consumidores.
stack: shared
type: contract
owning_team: Social y Notificaciones
version: 13
tags:
- contratos
- event-envelope
- eventos
- kafka
- notificaciones
- spring-kafka
- topics
---

## Rule

Todos los microservicios del sistema se comunican de forma asíncrona mediante el bus de Apache Kafka respetando estrictamente la arquitectura por Dominios (DDD): cada dominio de negocio es dueño de un único tópico canónico general `<dominio>.events` y la naturaleza del hecho se define mediante el campo `event_type`. Todo mensaje debe publicarse en texto JSON plano en wire **snake_case**, respetando el sobre canónico de 6 campos obligatorios más `organization_id` (§2: obligatorio en eventos de tenant, `null` solo en los tipos globales explícitos) con `event_version: 1` estrictamente obligatorio, y su clave de partición es **el ID del agregado de negocio del mensaje**, no una clave fija por tópico. Este documento fija el sobre, los tópicos, las claves y los DLT; los `event_type` y los payloads de cada dominio los fija su dueño en su propia skill de contrato (§4). Queda terminantemente prohibido crear tópicos nuevos sin autorización del equipo de Social y Notificaciones (Tema 11).

# Contratos de Eventos — Apache Kafka

> **Documento Oficial de Referencia Técnica y Arquitectura de Integración Orientada a Eventos para el TPI.**  
> **Autoridad de Infraestructura y Gobierno del Broker:** Tema 11 — Social y Notificaciones.

---

## 1. Arquitectura del Bus y Definición de Dominios (DDD)

El bus de Apache Kafka funciona como el sistema nervioso central del sistema distribuido, permitiendo que los 12 microservicios interactúen de manera asíncrona, tolerante a fallos y altamente desacoplada.

### ¿Cómo se establece un Dominio en este sistema?

La arquitectura sigue los principios de **Domain-Driven Design (DDD)** y eventos de dominio (*Domain Events*):

1. **Un Dominio es un Bounded Context (Contexto Delimitado):**
   Un dominio representa una capacidad de negocio autónoma y cohesiva (por ejemplo: *Cursos*, *Desafíos*, *Evaluación LLM*, *Notificaciones*, *Mercado*, *Usuarios*). No se modela la mensajería en función de la topología física de microservicios ni de acciones puntuales.

2. **Regla de Plataforma: 1 Dominio = 1 Tópico General (`<dominio>.events`):**
   Cada dominio de negocio es dueño de un único tópico canónico general en el broker, con el formato `<dominio>.events` (por ejemplo `chat.events` o `users.events`).
   Toda interacción asíncrona emitida por o dirigida a ese Bounded Context fluye a través de este único canal. La única excepción son los carriles internos de reintento y el buzón fatal del canal de correo de Notificaciones (`mail.events.retry.*`, `mail.events.dlt`), que no forman parte del contrato entre equipos (ver §3, «Infraestructura Interna de Correo»).

3. **Ruteo y Discriminación por `event_type`:**
   En lugar de crear un tópico nuevo por cada acción (lo que generaría una explosión inmanejable de tópicos y particiones en el cluster), **la naturaleza del hecho ocurrido se define en el campo `event_type`** dentro del sobre canónico (`EventEnvelope`).
   - Por ejemplo, en **`llm.events`**, el consumidor discrimina el flujo mirando el `event_type`:
     - `SCORE_CALCULATED`: puntaje y feedback de práctica evaluada.
     - `SCORE_DEFERRED`: evaluación postergada por indisponibilidad de modelo o timeout.
     - `MESSAGE_UNBLOCKED`: mensaje de chat desbloqueado por un docente.
     - `CALIBRATION_SUSPENDED`: alerta de suspensión de calibración del evaluador.
   - En **`notifications.events`**:
     - `ACADEMIC_DATA_EXPIRING`: alerta académica in-app.
     - `STUDENT_AT_HIGH_RISK`: alerta de estudiante en riesgo.
     - `EXPORT_READY`: archivo de reporte listo para descargar.
     - `EMAIL_2FA`, `EMAIL_ACCOUNT_ACTIVATION`: solicitudes de despacho de correo transaccional.

4. **Clave de Partición (`Kafka Key`) y Orden Causal Relativo:**
   Apache Kafka garantiza orden secuencial de entrega **únicamente dentro de una misma partición**. Para garantizar que los eventos sobre una misma entidad de negocio se procesen en estricto orden cronológico sin condiciones de carrera, **el emisor debe utilizar como Key el ID del Agregado de Negocio del mensaje**.

   **La clave la fija el agregado del mensaje, no el tópico ni el productor.** Un dominio con más de un agregado tiene más de una forma de clave, y la correspondencia la fija la sección de ese dominio en §4. La regla alcanza por igual a lo que publica el dueño del dominio y a los comandos que otros equipos publican en su tópico.

   **No hay orden garantizado entre claves distintas.** Dos mensajes con claves distintas pueden caer en particiones distintas, aunque describan el mismo hecho de negocio. Si un consumidor necesita los dos, los correlaciona por el ID del agregado, nunca por orden de llegada.

   **Respuesta a un comando que no se pudo leer entero:** va con la clave de su agregado si se pudo leer; si no, con el id que sí se leyó (por ejemplo `order_id`, `hold_id`, `ledger_entry_id`); y si no se leyó ninguno, con el `event_id` del comando. Así un rechazo sale igual aunque no haya con qué armar la clave del agregado, y ningún `event_type` necesita una regla propia.

   La forma exacta de cada dominio está en §4. La clave es la única parte del catálogo de un dominio que este documento fija: los payloads los fija su dueño.

5. **Gobierno Centralizado del Broker:**
   El equipo de **Social y Notificaciones (Tema 11)** es la autoridad de infraestructura que aprovisiona y gobierna el cluster de Kafka (`event-bus/init-topics.sh`). La creación automática de tópicos está deshabilitada en el broker (`auto.create.topics.enable=false`). Ningún equipo puede crear tópicos de forma unilateral.

### Diagrama de Arquitectura de Eventos por Dominio

```mermaid
flowchart TD
    subgraph DominioDesafios["Dominio Desafíos (Tema 03)"]
        D1[Challenges Service]
    end

    subgraph DominioLLM["Dominio Evaluación LLM (Tema 07)"]
        L1[LLM Service]
    end

    subgraph DominioUsuarios["Dominio Usuarios (Tema 01)"]
        U1[Users Service]
    end

    subgraph DominioNotificaciones["Dominio Notificaciones y Social (Tema 11)"]
        N1[Notifications Service]
        C1[Chat Service]
    end

    subgraph DominioOtros["Otros Dominios (Cursos, Mercado, Identidad, etc.)"]
        O1[Courses / Market / Identity Services]
    end

    subgraph BrokerKafka["Broker Apache Kafka (Tópicos por Dominio DDD)"]
        T_CHAL["challenges.events\n(Key: student_id)"]
        T_LLM["llm.events\n(Key: student_id / submission_id)"]
        T_USERS["users.events\n(Key: user_id / student_id)"]
        T_NOTIF["notifications.events\n(Key: student_id / user_id)"]
        T_CHAT["chat.events\n(Key: room_id / author_id)"]
    end

    D1 -->|"CHALLENGE_COMPLETED"| T_CHAL
    L1 -->|"SCORE_CALCULATED\nMESSAGE_UNBLOCKED"| T_LLM
    U1 -->|"STUDENT_REGISTERED\nPASSWORD_CHANGED"| T_USERS
    O1 -->|"EMAIL_2FA\nACADEMIC_DATA_EXPIRING"| T_NOTIF
    C1 -->|"CHAT_MESSAGE_SENT"| T_CHAT

    T_CHAL -->|"Consumer Group: social-notifications-group"| N1
    T_LLM -->|"Consumer Group: social-notifications-group"| N1
    T_USERS -->|"Consumer Group: social-notifications-group"| N1
    T_NOTIF -->|"Consumer Group: social-notifications-group"| N1
```

### Justificación Arquitectónica: ¿Por qué Tópicos por Dominio y no por Microservicio o por Acción?

| Enfoque | Formato Tópico | Desventajas que Evitamos |
|---|---|---|
| **Por Microservicio** *(Anti-patrón)* | `tema-07-llm.events`, `tema-11-notifications.events` | Acopla la infraestructura a la topología física de despliegue. Si un servicio se divide en dos o se refactoriza, rompe los tópicos de los consumidores. |
| **Por Acción / EventType** *(Anti-patrón)* | `score.calculated`, `practice.evaluated`, `user.registered` | Explosión de cientos de tópicos en el cluster. Mayor consumo de descriptores de archivos, memoria en zookeeper/kraft, conexiones TCP abiertas y pérdida del orden causal entre eventos de una misma entidad. |
| **Por Dominio DDD** *(Modelo Oficial)* | `<dominio>.events` (`llm.events`, `notifications.events`) | **Alta cohesión, bajo acoplamiento.** Permite orden causal mediante particionado por agregado, gobierno centralizado, escalabilidad predecible y simplicidad operativa. |

### Guía de Alineación para LLM-Service (Tema 07)

El broker no crea `practice.events`, `llm.evaluation.results` ni `llm.moderation.events`. Tema 07 publica todo en `llm.events`:
1. **Salida única en `llm.events`.**
2. **Sobre canónico de 6 campos obligatorios en snake_case:** `event_id`, `event_type`, `event_version: 1`, `timestamp`, `producer` y `payload`, **y `organization_id` obligatorio para eventos de tenant** (ver §2).
3. **Casos mediante `event_type`:** `SCORE_CALCULATED`, `SCORE_DEFERRED`, `MESSAGE_UNBLOCKED`, `CALIBRATION_SUSPENDED`, `AI_GOVERNANCE_ALERT`.
4. **Key de partición:** `student_id` o `submission_id`.

---

## 2. Contrato del Evento (Envelope Canónico)

Todo mensaje publicado en cualquier tópico del broker debe respetar obligatoriamente el sobre estándar de **6 campos obligatorios**, más un séptimo campo `organization_id`, obligatorio en eventos de tenant y `null` solo en los tipos globales explícitos (ver más abajo), en wire **snake_case**:

```json
{
  "event_id": "123e4567-e89b-12d3-a456-426614174000",
  "event_type": "CHALLENGE_COMPLETED",
  "event_version": 1,
  "timestamp": "2026-09-19T23:53:00Z",
  "producer": "tema-03-challenges-service",
  "payload": {},
  "organization_id": "3f1c2a9e-7b4d-4c1a-9e2f-0a1b2c3d4e5f"
}
```

| Campo | Obligatorio | Tipo | Función |
|---|:---:|:---:|---|
| `event_id` | **Sí** | `UUID` | Identificador único del evento para **idempotencia**. Si un consumidor recibe un `event_id` ya procesado, confirma el offset y descarta el duplicado. |
| `event_type` | **Sí** | `String` | Nombre del hecho ocurrido en inglés y formato `SCREAMING_SNAKE_CASE` (`CHALLENGE_COMPLETED`, `SCORE_CALCULATED`, `EMAIL_2FA`). |
| `event_version` | **Sí** | `Integer` | Versión del contrato del payload. **Estrictamente obligatorio (debe ser `1`)**. Cualquier mensaje recibido sin `event_version` o con versión distinta de 1 es rechazado y descartado. |
| `timestamp` | **Sí** | `Instant` | Marca de tiempo UTC en formato ISO-8601 (`YYYY-MM-DDTHH:MM:SSZ`). |
| `producer` | **Sí** | `String` | Identificador del microservicio emisor (`tema-XX-service-name`). |
| `payload` | **Sí** | `Object` / `T` | Cuerpo de datos del evento, tipado según el `event_type`. En snake_case. |
| `organization_id` | **Sí (tenant)** / `null` (global) | `UUID` | Organización a la que pertenece el evento, en UUID canónico, después de `payload`. `null` solo en los tipos globales explícitos. |

> **`organization_id` (v12, corregido 2026-10-28):** es el séptimo campo del sobre y va después de `payload`. En todo evento de tenant es **obligatorio** y debe ser un UUID canónico; solo los tipos globales explícitos (`PARAMETER_CATALOG_DECLARED`, `GLOBAL_CONFIGURATION_CHANGED`, auditoría de sistema) viajan con `null`. El productor envía el mismo valor en el header Kafka `organization_id`; si el header y el sobre difieren, faltan en un evento de tenant o el valor no es un UUID, el mensaje es malformado y se reintenta y va al DLT. Un consumidor **no** asume TUP ni ninguna organización por defecto y **no** ignora el campo: un evento de tenant sin organización se rechaza. Los volúmenes arrancan vacíos y Users es el único que siembra TUP. `event_version` sigue siendo `1`.

> **Principio de Interoperabilidad y Desacoplamiento:**  
> Los mensajes viajan como **texto JSON plano** con wire en **snake_case** (tanto el sobre como el payload). No se permite el uso de dependencias JAR compartidas entre equipos ni serializadores propietarios (`JsonSerializer`/`JsonDeserializer` con `spring.json.trusted.packages`) que inyecten nombres de clases privadas del emisor en los headers del mensaje.
>
> **Advertencia sobre `property-naming-strategy` global:** Si un servicio usa `spring.jackson.property-naming-strategy: SNAKE_CASE`, el `ObjectMapper` de Kafka hereda esa estrategia y el sobre se lee en snake_case correctamente. Si no se usa esa estrategia global, el `EventEnvelope` debe declarar `@JsonProperty` explícito en cada campo del sobre (ver §5).
>
> **Trazabilidad distribuida opcional:** Los productores pueden enviar el header Kafka `traceparent` como texto plano en formato W3C Trace Context. No forma parte del payload y no reemplaza al `event_id`: solo permite continuar la traza entre servicios. Los consumidores que no instrumenten tracing pueden ignorarlo, y un valor que no sea W3C válido se ignora sin mandar el mensaje al DLT. Sigue prohibido inyectar clases Java o metadatos propietarios de serialización en headers.

---

## 3. Tópicos Oficiales por Dominio en el Broker

Todos los tópicos son aprovisionados con **3 particiones** y factor de replicación 1 (o según el entorno). Cada dominio tiene su tópico principal y su respectivo Dead Letter Topic (`.DLT`):

| Dominio DDD | Tópico General | Dead Letter Topic (DLT) | ¿Qué eventos viajan acá? (ruteo por `event_type`) |
|---|---|---|---|
| **Notificaciones** *(Tema 11)* | `notifications.events` | `notifications.events.DLT` | **Todo lo dirigido a notificaciones:**<br>• Alertas in-app (`ACADEMIC_DATA_EXPIRING`, `STUDENT_AT_HIGH_RISK`, `EXPORT_READY`)<br>• Solicitudes de correo (`EMAIL_2FA`, `EMAIL_ACCOUNT_ACTIVATION`, etc.) |
| **Evaluación LLM / IA** *(Tema 07)* | `llm.events` | `llm.events.DLT` | **Todo lo producido por el LLM:**<br>• Puntajes y rúbricas (`SCORE_CALCULATED`, `SCORE_DEFERRED`)<br>• Moderación pedagógica (`MESSAGE_UNBLOCKED`)<br>• Incidentes del modelo (`CALIBRATION_SUSPENDED`, `AI_GOVERNANCE_ALERT`) |
| **Chat** *(Tema 11)* | `chat.events` | `chat.events.DLT` | Mensajes entre usuarios, actividad de canales y salas de chat. |
| **Comunidad** *(Tema 11)* | `community.events` | `community.events.DLT` | Avisos de actividad en los hilos de preguntas y respuestas de una cohorte (`COMMUNITY_ANSWER_RECEIVED`, `COMMUNITY_COMMENT_RECEIVED`, `COMMUNITY_ANSWER_ACCEPTED`, `COMMUNITY_CONTENT_MODERATED`). Clave de partición: `recipient_user_id`. Ver §4.11. |
| **Cursos** *(Tema 02)* | `courses.events` | `courses.events.DLT` | Ciclo de vida de cursos (altas, bajas, archivo, comisiones). |
| **Desafíos** *(Tema 03)* | `challenges.events` | `challenges.events.DLT` | Resultados de resolución de desafíos (`CHALLENGE_COMPLETED`, `CHALLENGE_ABORTED`). |
| **Mercado** *(Tema 09)* | `market.events` | `market.events.DLT` | Transacciones, compras, ventas, canjes de ítems y el ciclo de vida de las metas colectivas (`COLLECTIVE_GOAL_*`). Clave de partición: `course_id`. Ver §4.12. |
| **Sandbox** *(Tema 06)* | `sandbox.events` | `sandbox.events.DLT` | Estados de compilación y ejecución en entornos aislados. |
| **Usuarios** *(Tema 01)* | `users.events` | `users.events.DLT` | Ciclo de vida y perfil de usuarios (`STUDENT_REGISTERED`, `PASSWORD_CHANGED`, `PROFILE_COMPLETED`, `TOUR_COMPLETED`, `ACCOUNT_DEACTIVATED`). |
| **Identidad y Auditoría** *(Tema 01)* | `identity.audit.events` | `identity.audit.events.DLT` | Auditoría de login, sesiones y elevación de permisos. |
| **Roadmap / XP** *(Tema 10)* | `roadmap.events` | `roadmap.events.DLT` | Progreso de roadmap académico y ciclo de vida de niveles de XP. |
| **Contabilidad** *(Tema 08)* | `accounting.events` | `accounting.events.DLT` | Saldos, vidas, holds, ítems y liquidaciones, y los comandos que Mercado y Roadmap le dirigen. Clave de partición: ver §4.5, que tiene más de un agregado. Catálogo de payloads: skill `accounting-service-kafka-contract`. |
| **Auditoría** *(Tema 12)* | `audit.events` | `audit.events.DLT` | Auditoría de configuraciones y operaciones administrativas. Event_types pendientes de definición por T12. |
| **Administración / Configuración** *(Tema 12)* | `administration.events` | `administration.events.DLT` | Parámetros globales de la plataforma (`GLOBAL_CONFIGURATION_CHANGED`). Clave de partición: `param_key`. |

### Infraestructura Interna de Correo (Tema 11)
Para el procesamiento resiliente y tolerancia a fallos del canal de email, el microservicio de notificaciones mantiene internamente carriles de reintento dedicados:
- Carriles de reintento: `mail.events.retry.short`, `mail.events.retry.standard`, `mail.events.retry.quota`.
- Buzón fatal de error: **`mail.events.dlt`** *(en minúscula)*.

El broker no crea `mail.events` ni `system.events`. Las solicitudes de correo entran por `notifications.events`.

---

## 4. Catálogo de Eventos por Dominio

Este documento fija, para cada dominio: su tópico, su Dead Letter Topic y **su clave de partición**. Los `event_type` y los payloads los fija el dueño del dominio, en su propia skill de contrato del Skill Hub. Todos los campos del payload viajan en **snake_case**, igual que el sobre.

**Por qué esta sección no copia los payloads.** Cada payload copiado acá es una segunda fuente que se atrasa sola, y ya pasó: para un mismo evento, la skill del equipo, el AsyncAPI de su repo y esta sección llegaron a decir tres cosas distintas, con los nombres de campo en dos convenciones. Un documento de plataforma que se contradice con el dueño del dominio no sirve de árbitro. La regla es: **para los payloads manda el dueño del dominio**, y para el sobre, el tópico, la clave y los DLT manda este documento.

| Dominio | Tópico | Clave de partición | Catálogo de payloads |
|---|---|---|---|
| Desafíos *(T03/T04/T05)* | `challenges.events` | §4.1 | skill `challenge-engine-kafka-events` |
| Evaluación LLM *(T07)* | `llm.events` | §4.2 | skill `llm-service-kafka-contract` |
| **Notificaciones** *(T11)* | `notifications.events` | §4.3 | **§4.3, en este documento** |
| **Chat** *(T11)* | `chat.events` | §4.4 | **§4.4, en este documento** |
| Contabilidad *(T08)* | `accounting.events` | §4.5 | skill `accounting-service-kafka-contract` |
| Usuarios *(T01)* | `users.events` | §4.6 | `docs/KAFKA-EVENT-CONTRACTS.md` en `tpi-users` |
| Identidad y auditoría *(T01)* | `identity.audit.events` | §4.6 | `docs/KAFKA-EVENT-CONTRACTS.md` en `tpi-users` |
| Cursos *(T02)* | `courses.events` | §4.7 | `docs/KAFKA-EVENT-CONTRACTS.md` en `tpi-course` |
| Roadmap / XP *(T10)* | `roadmap.events` | §4.8 | sin contrato publicado |
| Sandbox *(T06)* | `sandbox.events` | §4.9 | sin contrato publicado |
| Administración *(T12)* | `administration.events` | §4.10 | skill `backoffice-global-parameters-contract` |
| **Comunidad** *(T11)* | `community.events` | §4.11 | **§4.11, en este documento** |
| Mercado *(T09)* | `market.events` | §4.12 | `docs/async_doc/market-asyncapi.yaml` en `tpi-market` |

Un dominio sin contrato publicado no es un dominio sin reglas: el sobre, la clave y el DLT de este documento le aplican igual. Si tu dominio no tiene skill de contrato, publicala.

> **Espejo, no fuente.** Donde un dominio todavía no publicó su contrato, abajo queda la última copia conocida de sus payloads, marcada como espejo. Puede estar atrasada y la fuente sigue siendo su equipo. Cuando publiquen, esa sección se reduce a su clave de partición y a su puntero.

---

### 4.1. Dominio Desafíos (`challenges.events`)

> Producers: `tema-03-challenges-service` (Motor), más T04 (Teóricos) y T05 (Prácticos), que también publican en este tópico. Los consumidores filtran por `producer` y `event_type`.  
> Delivery: at-least-once; deduplicar por `event_id`.  
> Catálogo de payloads: skill `challenge-engine-kafka-events` para el cierre de intentos, y `docs/contracts/eventos-bus.md` en `tpi-engine-challenge` para el resto.

**Clave de partición.** La fija el agregado del mensaje:

| Agregado del mensaje | Clave | Qué entra acá |
|---|---|---|
| El intento | `attempt_id` | Cierre y corrección de un intento |
| El desafío | `challenge_id` | Ciclo de vida del desafío y persistencia de su contenido |
| El alumno | `student_id` | Lo que es sobre el alumno y no sobre un intento concreto |

> ⚠ v10 fijaba `id_user` (`student_id`) para todo el dominio. Pendiente de confirmar con T03, T04 y T05 que la tabla de arriba describe lo que publican hoy.

---

### 4.2. Dominio Evaluación LLM / IA (`llm.events`)

> Producer: `tema-07-llm-service`.  
> Catálogo de payloads: skill `llm-service-kafka-contract` del Skill Hub, y el AsyncAPI `docs/contracts/llm-service.asyncapi.yaml` en `tpi-llm`.

**Clave de partición.** Este dominio no tiene una clave única: la fija el agregado de cada evento.

| Agregado del mensaje | Clave | Qué entra acá |
|---|---|---|
| El intento | `attempt_id` | Los `SCORE_*` y `ATTEMPT_CLOSED_REJECTED` |
| El incidente del evaluador | `incident_id` | `EVALUATOR_UNAVAILABLE`, `EVALUATOR_RECOVERED` |
| El mensaje moderado | `message_id` | `MODERATION_DECISION_RESOLVED`, `MODERATION_DECISION_EXPIRED` |
| El curso | `course_id` | Los `CALIBRATION_*` de una corrida con curso |
| La versión de rúbrica | `rubric_version_id` | El resto de los `CALIBRATION_*` |
| La cohorte | `course_cohort_id` | Fallas de ingesta de material de curso |
| El presupuesto | la constante `llm-budget` | `LLM_BUDGET_ALERT` |

En `ATTEMPT_CLOSED_REJECTED`, si no se pudo leer el `attempt_id` aplica la regla de fallback de §1 punto 4: el `original_event_id` y, si tampoco, un UUID nuevo. La clave recibida nunca se reusa.

`llm-service` **no publica en `llm.events.DLT`**: sus rechazos quedan en su tabla `event_dead_letter` y se anuncian con `ATTEMPT_CLOSED_REJECTED`. La excepción de privacidad de ese DLT está en §8.1.

> ⚠ La skill `llm-service-kafka-contract` y el AsyncAPI de `tpi-llm` no coinciden en la clave de `CALIBRATION_APPROVED` (`rubric_version_id` en la skill, `course_id` en el AsyncAPI). La tabla de arriba sigue al AsyncAPI, que es más nuevo. Pendiente de confirmar con T07.

---

### 4.3. Dominio Notificaciones (`notifications.events`)

#### A. Notificaciones In-App
Para cualquier notificación in-app, el payload **debe incluir obligatoriamente el campo `student_id` con formato `UUID`**, que identifica al usuario receptor de la notificación en el sistema:

* **`ACADEMIC_DATA_EXPIRING`:**
  ```json
  {
    "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "course_id": "cs-algo-2026",
    "expiration_date": "2026-10-15T23:59:59Z",
    "details": "Tu acceso al entorno de prácticas vence en 7 días."
  }
  ```

* **`STUDENT_AT_HIGH_RISK`:**
  ```json
  {
    "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "course_id": "cs-algo-2026",
    "risk_score": 0.87,
    "risk_level": "HIGH",
    "risk_factors": ["low_activity", "missed_deadlines"],
    "recommended_action": "Contactar al tutor académico de la comisión."
  }
  ```

* **`EXPORT_READY`:**
  ```json
  {
    "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "course_id": "cs-algo-2026",
    "export_id": "exp-20261008-001",
    "requester_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "file_url": "https://storage.tup.local/exports/report-20261008.csv",
    "export_type": "CSV",
    "expires_at": "2026-10-09T14:00:00Z"
  }
  ```

#### A2. Alertas de Gobernanza IA / Calibración

Las siguientes notificaciones tienen **política de receptor no-student** definida en el `RecipientPolicy` del servicio de notificaciones. El campo `student_id` sigue siendo obligatorio en el payload como referencia al contexto del evento, aunque el destinatario final varíe.

| `event_type` | Política de Receptor | Emisor |
|---|---|---|
| `AI_GOVERNANCE_ALERT` | DOCENTE_AND_ADMINS | T07 (LLM Service) via `llm.events` *(ver §4.2)* |
| `DRAFT_COURSE_CALIBRATION_MISSING` | DOCENTE_AND_ADMINS | Motor IA / Cursos |
| `RANKING_PERCENTILE_REACHED` | STUDENT_AND_DOCENTE | Motor IA / Rankings |
| `DATA_RETENTION_EXPIRING` | ADMINS | Backoffice / Retención |
| `PREAVISO_90D_CONSERVACION` | ADMINS | Gestión de datos |
| `VENCIMIENTO_5A_CONSERVACION` | ADMINS | Gestión de datos |

> ⚠ Los payloads completos de `DRAFT_COURSE_CALIBRATION_MISSING`, `RANKING_PERCENTILE_REACHED`, `DATA_RETENTION_EXPIRING`, `PREAVISO_90D_CONSERVACION` y `VENCIMIENTO_5A_CONSERVACION` deben ser coordinados con los equipos emisores. Se requiere al menos `student_id` o el identificador del recurso afectado.

#### B. Solicitudes de Email Transaccional

El `payload` de una solicitud de correo lleva la dirección de destino (`to`) y el mapa de sustitución de variables de la plantilla HTML (`variables`). `correlation_id` es opcional y opaco: si viene, se guarda en `mail_log` y se usa como clave Kafka del resultado de entrega. Un mail sin ese campo se despacha igual.

```json
{
  "to": "estudiante@alumnos.frc.utn.edu.ar",
  "correlation_id": "6d70d204-d33d-47ea-9751-f12ab7f718a2",
  "variables": {}
}
```

> **Excepción a snake_case:** las claves de `payload.variables` (`firstNames`, `accountStatus`, `emailSolicitado`, `correo`, `enlace`, `vence_en_horas`, etc.) son los marcadores de cada plantilla HTML y se escriben tal como los define la plantilla. No siguen la regla snake_case del resto del payload. Renombrar una variable es un cambio de contrato que rompe al emisor, al catálogo `app.mailing.templates` y al HTML a la vez, y debe coordinarse con Notificaciones.

Variables obligatorias según el `event_type`. Si falta alguna (o es `null`), el mail se rechaza como `INVALID_REQUEST`:

| `event_type` | Plantilla | Variables requeridas en `payload.variables` | Política Retry |
|---|---|---|:---:|
| `EMAIL_2FA` | `code-2fa.html` | `firstNames` (String), `code` (String, ej. `"481920"`) | `SHORT` |
| `EMAIL_ACCOUNT_ACTIVATION` | `account-activation.html` | `firstNames` (String), `enlace` (URL de activación) | `STANDARD` |
| `EMAIL_RESET_PASSWORD` | `reset-password.html` | `firstNames` (String), `enlace` (URL de reseteo) | `STANDARD` |
| `EMAIL_SECONDARY_EMAIL_CHANGE_CODE` | `secondary-email-change-code.html` | `firstNames` (String), `code` (String), `correo` (String, el correo de respaldo a guardar) | `SHORT` |
| `EMAIL_GOOGLE_LINK_CODE` | `google-link-code.html` | `firstNames` (String), `code` (String), `correo` (String, la cuenta de Google informada) | `SHORT` |
| `EMAIL_SECONDARY_EMAIL_VERIFICATION` | `secondary-email-verification.html` | `firstNames` (String), `enlace` (URL `/secondary-email?token=...`) | `STANDARD` |
| `EMAIL_WHITELIST_REQUEST_PENDING` | `whitelist-request-pending.html` | `firstNames` (String), `accountStatus` (String) | `STANDARD` |
| `EMAIL_WHITELIST_REQUEST_RESOLVED` | `whitelist-request-resolved.html` | `firstNames` (String) | `STANDARD` |
| `EMAIL_BREAKGLASS_ALERT` | `breakglass-alert.html` | `adminId` (String, UUID del administrador recuperado) | `STANDARD` |
| `EMAIL_WHITELIST_SUBMISSION` | `whitelist-submission.html` | `emailSolicitado` (String, email), `reason` (String) | `STANDARD` |
| `EMAIL_WHITELIST_DECISION` | `whitelist-decision.html` | `firstNames` (String), `emailSolicitado` (String, email), `resultado` (`APPROVED` o `REJECTED`) | `STANDARD` |
| `EMAIL_WHITELIST_REGISTRATION_INVITATION` | `whitelist-registration-invitation.html` | `enlace` (URL de `/register`) | `STANDARD` |
| `EMAIL_COURSE_INVITATION_EXISTING` | `course-invitation-existing.html` | `materia` (String), `enlace` (URL), `vence_en_horas` (número) | `STANDARD` |
| `EMAIL_COURSE_INVITATION_NEW` | `course-invitation-new.html` | `materia` (String), `enlace` (URL), `vence_en_horas` (número) | `STANDARD` |
| `EMAIL_COHORT_INVITATION_ALERT` | `cohort-invitation-alert.html` | `materia` (String), `cantidad` (número), `enlace_panel` (URL del panel) | `STANDARD` |
| `EMAIL_LOGIN_NOTICE` | `login-notice.html` | `firstNames` (String), `fecha` (String) | `SHORT` |

Notas por tipo:

- **Correo de respaldo y vinculación de Google (`EMAIL_SECONDARY_EMAIL_CHANGE_CODE`, `EMAIL_GOOGLE_LINK_CODE`, `EMAIL_SECONDARY_EMAIL_VERIFICATION`):** `correo` es la dirección que se quiere guardar (el respaldo nuevo, o la que informó Google) y **no** es el destinatario. En los dos mails de código, `payload.to` es el correo institucional y el código se envía antes de guardar nada. `EMAIL_SECONDARY_EMAIL_VERIFICATION` se envía a la dirección nueva para comprobar que puede recibir correo. Los tres los publica `tema-01-users-service`, con clave Kafka igual al `user_id` del destinatario y `event_version: 1`, sin `correlation_id`. Notificaciones debe estar desplegado antes de que Users empiece a publicar estos tipos: un `event_type` no registrado termina como `FAILED` (`UNKNOWN_TEMPLATE`) y se envía a `mail.events.dlt`.
- **`EMAIL_WHITELIST_DECISION`:** además de las variables requeridas, la plantilla muestra `reason` (String; vacío si no hay motivo). Users lo envía siempre.
- **`EMAIL_WHITELIST_REGISTRATION_INVITATION`:** Users también envía `role` (`PROFESSOR` o `GESTOR`); la plantilla no lo usa. Su clave Kafka es el id de la entrada de la lista blanca (`whitelist_entry_id`).
- **`EMAIL_LOGIN_NOTICE`:** es genérico: avisa que la cuenta inició sesión y no habla de invitaciones. Users lo publica cada vez que un enlace de invitación de un solo uso abre una sesión.
- **`EMAIL_NEW_DEVICE_LOGIN` todavía no tiene plantilla acá.** Tema 01 lo documenta como implementado en su contrato, con las variables `firstNames`, `fecha`, `dispositivo` y `ubicacion`, y Notificaciones todavía no tiene una plantilla para ese `event_type`: si lo publican hoy, el mail se rechaza como `UNKNOWN_TEMPLATE`. Pendiente de Tema 11 crear la plantilla y agregar su fila a la tabla de arriba.
- **Invitaciones de cohorte:** la clave Kafka es el id de la fila del padrón. El productor `tema-01-users-service` tiene un cupo propio de 500 mails por minuto (`app.mailing.ratelimit.producers`) para que un padrón de 350 no entre en la cola `QUOTA`. El cupo vive en memoria por instancia: con más de una réplica el límite efectivo se multiplica.

Ejemplo (`EMAIL_SECONDARY_EMAIL_CHANGE_CODE`):

```json
{
  "event_id": "6d70d204-d33d-47ea-9751-f12ab7f718a2",
  "event_type": "EMAIL_SECONDARY_EMAIL_CHANGE_CODE",
  "event_version": 1,
  "timestamp": "2026-10-09T03:00:00Z",
  "producer": "tema-01-users-service",
  "payload": {
    "to": "student@frc.utn.edu.ar",
    "variables": {
      "firstNames": "Ana",
      "code": "481920",
      "correo": "ana.backup@gmail.com"
    }
  }
}
```

Ejemplo (`EMAIL_SECONDARY_EMAIL_VERIFICATION`, enviado a la dirección nueva):

```json
{
  "event_id": "7e81e315-e44e-58fb-0862-023bc8f829b3",
  "event_type": "EMAIL_SECONDARY_EMAIL_VERIFICATION",
  "event_version": 1,
  "timestamp": "2026-10-09T03:05:00Z",
  "producer": "tema-01-users-service",
  "payload": {
    "to": "ana.backup@gmail.com",
    "variables": {
      "firstNames": "Ana",
      "enlace": "https://app.example/secondary-email?token=..."
    }
  }
}
```
#### `ENROLLMENT_REQUEST_PENDING`

Lo publica Cursos (Tema 02) en este tópico cuando una matrícula queda pendiente de aprobación. Clave: `recipient_id`.

#### `MAIL_DELIVERY_RESULT`

Notificaciones lo publica la primera vez que un mail llega a un estado final (`SENT`, `FAILED` o `BOUNCED`). Producer `tema-11-social-notifications`. **Clave:** el `correlation_id` del mail si vino en el pedido; si no, el `event_id` de ese pedido. El `event_id` del resultado es nuevo y el consumidor deduplica por ese id: un pedido reentregado con el mismo `event_id` no genera un segundo resultado. Se escribe en la outbox en la misma transacción que el cambio de estado, y si el broker está caído sale una sola vez al recuperarse.

`SENT` significa que el relay SMTP aceptó el mensaje, no que el buzón exista. `FAILED` es un fallo permanente o una carta muerta. `reason` es `null` en `SENT`, y en `BOUNCED` distingue el tipo (`HARD: …` o `SOFT: …`).

```json
{
  "mail_event_id": "6d70d204-d33d-47ea-9751-f12ab7f718a2",
  "correlation_id": "<id de la fila del padrón>",
  "status": "SENT",
  "reason": null
}
```

El grupo de mail no consume este evento: solo toma los `event_type` que empiezan con `EMAIL_`.

#### Rebotes

El transporte desplegado es SMTP, así que `SENT` es la aceptación del relay y el rebote llega después. El mecanismo es un webhook: el proveedor (o un reenviador del buzón de rebotes) hace `POST /api/notifications/mailing/bounces` con el header `X-Mail-Bounce-Token`. El secreto es la variable `MAIL_BOUNCE_TOKEN` (`app.mailing.bounce-token`); si está vacío, el endpoint rechaza todo. El `From` del mail (`app.mailing.from`) es la dirección de retorno que el proveedor debe usar para correlacionar.

La fila se busca por `event_id`, si no por `correlation_id`, y si no por un destinatario con un único mail en `SENT`. Un rebote sin fila se registra en el log y no corta el proceso. Solo un mail en `SENT` pasa a `BOUNCED`, y esa transición publica otro `MAIL_DELIVERY_RESULT` con `status: "BOUNCED"`. `kind` es `HARD` (buzón inexistente u otro fallo permanente) o `SOFT` (buzón lleno u otro fallo temporal).

---

### 4.4. Dominio Chat (`chat.events`)

Clave de partición por defecto: `message_id`. Todos los eventos de este tópico son emitidos por el servicio de Chat de T11 (`producer: "tema-11-chat"`), excepto `MODERATION_DECISION_RESOLVED` que es emitido por el servicio LLM de T07 y consumido por T11.

#### `CHAT_MESSAGE_SENT`
Emitido por el servicio de Chat (T11) **una vez por destinatario** (no se envía al autor ni a quienes tengan el canal abierto en ese momento).
```json
{
  "message_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "room_id": "e280802e-744e-4f05-8025-a136bfbca909",
  "author_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "recipient_id": "09819779-7a70-424a-bb10-91a5e117498c",
  "body": "Hola grupo, ¿alguien pudo resolver el ejercicio 3?",
  "sent_at": "2026-09-27T14:10:00Z",
  "status": "APPROVED",
  "notification_type": "COURSE_CHAT"
}
```
* **`status`:** `APPROVED` | `BLOCKED` (determinado por moderación LLM).
* **`notification_type`:** Tipo de canal de chat.

#### `CHAT_MESSAGE_BLOCKED`
Emitido cuando un mensaje es bloqueado por el sistema de moderación.
```json
{
  "message_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "sender_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "channel_id": "e280802e-744e-4f05-8025-a136bfbca909",
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a"
}
```
* **`course_id`:** UUID del curso. Nullable (null si el canal es un 1:1 de staff).

#### `MODERATION_INCIDENT_CREATED`
Emitido cuando se crea un incidente de moderación (el LLM detecta contenido potencialmente inapropiado). Clave de partición: `message_id`.
```json
{
  "incident_id": "a1b2c3d4-e5f6-7890-abcd-ef1234567890",
  "message_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "channel_id": "e280802e-744e-4f05-8025-a136bfbca909",
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a",
  "sender_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "severity": "MEDIUM",
  "category": "HARASSMENT"
}
```
* **`severity`:** `LOW` | `MEDIUM` | `HIGH`.
* **`course_id`:** Nullable (null si es canal 1:1 de staff).

#### `MODERATION_DECISION_RESOLVED`
Producido por el **LLM Service (T07)** en `chat.events`. T11 lo consume para resolver el incidente.
```json
{
  "message_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "decision": "BLOCK",
  "severity": "HIGH",
  "category": "HARASSMENT",
  "decision_id": "b2c3d4e5-f6a7-8901-bcde-f12345678901",
  "resolved_at": "2026-09-27T14:10:05Z"
}
```
* **`decision`:** `ALLOW` | `BLOCK`.
* **`category`:** Null cuando `decision` es `ALLOW`.

#### `MODERATION_DECISION_REVERSED`
Emitido cuando un docente o administrador acepta una apelación y libera un mensaje bloqueado. Clave de partición: `message_id`.
```json
{
  "message_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "decision_id": "b2c3d4e5-f6a7-8901-bcde-f12345678901",
  "reversed_at": "2026-09-27T15:00:00Z"
}
```

#### `CHAT_UNREAD_MESSAGES`
Emitido cuando vence la ventana de mensajes no leídos de un canal (outbox pattern). Agrega el conteo de mensajes no vistos para notificación push.
```json
{
  "recipient_id": "09819779-7a70-424a-bb10-91a5e117498c",
  "channel_id": "e280802e-744e-4f05-8025-a136bfbca909",
  "channel_type": "COURSE_CHAT",
  "sender_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "unread_count": 7,
  "window_started_at": "2026-09-27T14:05:00Z"
}
```

#### `EXTERNAL_GROUP_BROADCAST`
Emitido cuando un mensaje de curso se retransmite a grupos externos (Telegram / Discord). Solo se emite si el canal tiene integración externa configurada.
```json
{
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a",
  "room_id": "e280802e-744e-4f05-8025-a136bfbca909",
  "body": "Clase de mañana suspendida por paro.",
  "channels": ["TELEGRAM", "DISCORD"]
}
```

#### `DICTIONARY_UPDATED`
Emitido por Backoffice (T12) cuando se actualiza el diccionario de palabras prohibidas del filtro léxico de chat. Al recibirlo, el servicio reconstruye el autómata Aho-Corasick en memoria sin reiniciar la réplica.
```json
{
  "event_id": "550e8400-e29b-41d4-a716-446655440000",
  "event_type": "DICTIONARY_UPDATED",
  "event_version": 1,
  "timestamp": "2026-10-04T12:00:00Z",
  "producer": "backoffice",
  "payload": {
    "pattern_version": "v1.0.1",
    "action": "ADDED",
    "term_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
    "updated_at": "2026-10-04T12:00:00Z"
  }
}
```
* **`action`:** `ADDED` | `REMOVED` | `UPDATED` | `RELOAD`.
* **`term_id`:** UUID del término afectado. Nullable en acciones masivas (`RELOAD`).
* **`updated_at`:** Timestamp de la modificación. Opcional.
* **`pattern_version`:** Identificador de versión del catálogo (ej. `"v1.0.1"`).
#### Retención y conservación académica

Cinco eventos que Chat emite al archivarse un curso, para cada canal docente (`STUDENT_TEACHER` o `TEACHER_TEACHER`) que entra en el ciclo de retención y conservación académica (HU 5/2 — T03). Producer `tema-11-chat`, clave `message_id` como el resto del tópico.

| `event_type` | Cuándo |
|---|---|
| `CHAT_RETENTION_STARTED` | El canal entra en el ciclo de retención |
| `CHAT_RETENTION_EXPIRING` | La retención está por vencer |
| `CHAT_RETENTION_EXPIRED` | La retención venció |
| `CHAT_RETENTION_EXTENDED` | Se extendió el plazo |
| `CHAT_RETENTION_ANONYMIZATION_REQUESTED` | Se pidió anonimizar el canal |

Los payloads están en `docs/contratos-kafka.md` de `tpi-notifications`.

> ⚠ En ese documento cada uno lleva al lado un nombre con puntos (`chat.retention.started`). Si es un alias viejo de routing, se saca; si son tópicos aparte, entonces faltan cinco filas en §3 y no cinco eventos acá. Pendiente de resolver dentro de Tema 11.

#### Entrega confiable de los eventos de chat (relay de la outbox)

Los eventos de este dominio no se publican de forma directa: el pipeline escribe la fila en `chat_outbox_event` dentro de la misma transacción que persiste el mensaje, y un relay la publica después en `chat.events`. La entrega es **at-least-once**, no exactly-once: si una réplica cae entre el envío que el broker ya aceptó y el marcado de la fila como publicada, esa fila se vuelve a emitir. Un mismo `event_id` puede llegar dos veces y el consumidor lo deduplica por ese campo.

Con varias réplicas, dos relays no publican la misma fila. El reclamo es una transacción corta que toma las filas vencidas (`PENDING` y con `next_attempt_at` ya cumplido) con `FOR UPDATE SKIP LOCKED` y adelanta `next_attempt_at` por un lease; la otra réplica salta lo que la primera ya tomó, y las filas de una réplica caída vuelven a ser elegibles cuando el lease expira.

Cada envío está acotado por un timeout configurable y el relay aísla cada fila: un timeout o una excepción en un evento no aborta el resto del lote. Los reintentos usan backoff exponencial con un tope de intentos; agotado el presupuesto, la fila queda `FAILED` con su `last_error` persistido. Las filas `PUBLISHED` se limpian por `published_at` (7 días por defecto) y las `FAILED` por `next_attempt_at` (30 días), sin borrar nunca las `PENDING`, que son las que todavía se le deben al broker. El backlog pendiente se expone como la métrica `chat.outbox.pending`.

---

### 4.5. Dominio Contabilidad (`accounting.events`)

> Producer: `tema-08-accounting-service`. Consumer group: `tema-08-accounting-service-group`.  
> Delivery: at-least-once via outbox; deduplicar por `event_id`.  
> Toda respuesta lleva `correlation_id` = el `event_id` del mensaje al que responde.  
> Catálogo de payloads: skill `accounting-service-kafka-contract` del Skill Hub, y el AsyncAPI `docs/contracts/accounting-service.asyncapi.yaml` en `tpi-accounting`.

**Clave de partición.** Vale para **todo lo que viaja en `accounting.events`**: lo que publica Accounting y también los comandos que Mercado y Roadmap publican en este tópico. Contabilidad tiene más de un agregado, así que la clave la fija el agregado del mensaje y no el tópico.

| Agregado del mensaje | Clave | Qué entra acá |
|---|---|---|
| **La cuenta del alumno en un curso** *(por defecto)* | `student_id:course_id` | Todo lo que es sobre un alumno: saldos, vidas, holds sueltos, ítems, liquidaciones, y los comandos sobre un hold o un inventario. |
| **La orden de varios alumnos** | `course_id:order_id` | Meta colectiva y extensión de vencimiento de una orden: cubren a N alumnos de una misma orden, así que no existe un `student_id` con el que armar la clave por defecto. El `order_id` es el `goal_ref` de Mercado. |

Para una respuesta que no pudo leer su comando entero, aplica la regla de fallback de §1 punto 4.

El caso de la orden **no es una excepción a la regla del checklist** (§9): una meta colectiva es un ahorro de curso al que aportan N alumnos y se cobra como una sola operación atómica, así que el agregado de ese mensaje es la orden y no la cuenta. Acordado entre Contabilidad (T08) y Mercado (T09) en [el comentario del 18/10 en tpi-market#200](https://github.com/2026-P4-BE/tpi-market/issues/200#issuecomment-6244360720), y declarado como `OrderKey` en el AsyncAPI de `tpi-accounting` desde su 2.3.0.

> **Sin orden garantizado entre las dos claves.** El cierre de una meta (`course_id:order_id`) y los movimientos por aportante del mismo lote (`student_id:course_id`) caen en particiones distintas. Ningún consumidor puede asumir que ve uno antes que el otro; para juntarlos se usa el `order_id`, no el orden de llegada.

**Lo que Accounting consume de otros dominios:** `courses.events` (`STUDENT_ENROLLED`, `STUDENT_UNENROLLED`, `COURSE_COHORT_ARCHIVED`), `market.events` (`ITEM_CONFIRMED`, `LIFE_PURCHASE_CONFIRMED`), `challenges.events` (`CHALLENGE_COMPLETED`, `CHALLENGE_ABORTED`, `CHALLENGE_REVERSED`, `CHALLENGE_RESULT_RECTIFIED`) y `administration.events` (`GLOBAL_CONFIGURATION_CHANGED`, solo el parámetro `PAR-12`).

---

### 4.6. Dominio Usuarios (`users.events`)

> **Espejo, no fuente.** Tema 01 todavía no publicó una skill de contrato usable para este dominio, así que los payloads de abajo quedan como última copia conocida y pueden estar atrasados. La fuente es `docs/KAFKA-EVENT-CONTRACTS.md` en `tpi-users`, que también cubre el tópico `identity.audit.events` y el inventario completo de solicitudes de correo de §4.3.B.
>
> **Clave de partición de `users.events`:** `user_id` (`student_id`), salvo los eventos de invitación de cohorte, que usan `course_cohort_id`.
>
> **Clave de partición de `identity.audit.events`:** el id del registro afectado — `user_id`, `entry_id`, `request_id`, `roster_entry_id` o `course_cohort_id` según el evento. Los registros de quién hizo qué quedan ordenados por registro, y registros distintos se reparten entre particiones. Varios de esos payloads llevan una dirección de correo en claro: tratarla bajo las mismas reglas de protección de datos que en cualquier otro lugar de la plataforma.

#### `STUDENT_REGISTERED`
```json
{
  "user_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "registered_at": "2026-09-27T14:05:10.101Z"
}
```

#### `PASSWORD_CHANGED`
```json
{
  "user_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "changed_at": "2026-09-27T14:05:10.101Z",
  "trigger": "USER_CHANGE"
}
```

#### `PROFILE_COMPLETED`
```json
{ "user_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6", "completed_at": "2026-09-27T14:05:10.101Z" }
```

#### `TOUR_COMPLETED`
```json
{ "user_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6", "completed_at": "2026-09-27T14:05:10.101Z" }
```

#### `ACCOUNT_DEACTIVATED`
```json
{ "user_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6" }
```

---

### 4.7. Dominio Cursos (`courses.events`)

> Producer: `tema-02-cursos-matricula`.  
> Catálogo de payloads: `docs/KAFKA-EVENT-CONTRACTS.md` en `tpi-course`. Tema 02 todavía no publicó una skill de contrato en el Skill Hub.

**Clave de partición.** La fija el agregado del mensaje:

| Agregado del mensaje | Clave | Qué entra acá |
|---|---|---|
| La cohorte | `course_cohort_id` | Ciclo de vida de la cohorte (`COURSE_COHORT_ACTIVATED`, `COURSE_COHORT_ARCHIVED`, `COURSE_COHORT_CALIBRATION_DUE`), staff (`PROFESSOR_ASSIGNED`, `PROFESSOR_UNASSIGNED`), invitaciones (`COHORT_INVITATIONS_REQUESTED`) y material de curso (`COURSE_MATERIAL_PUBLISHED`, `COURSE_MATERIAL_RETIRED`) |
| La matrícula | `enrollment_id` | `STUDENT_ENROLLED`, `STUDENT_UNENROLLED`, `STUDENT_GROUP_CHANGED` |

Cursos también publica en `notifications.events`: `ENROLLMENT_REQUEST_PENDING` (clave `recipient_id`) y `EMAIL_COHORT_INVITATION_ALERT` (clave `professor_id`). Ver §4.3.

> ⚠ v10 fijaba `course_cohort_id` para todo el dominio, y los tres eventos de matrícula se publican con `enrollment_id`. La tabla de arriba corrige ese desvío. Pendiente de confirmar con T02.

---

### 4.8. Dominio Roadmap (`roadmap.events`)

> **Espejo, no fuente.** Tema 10 no tiene contrato de eventos publicado, ni skill ni documento en su repo, así que los payloads de abajo quedan como última copia conocida y pueden estar atrasados.

Emitidos por el microservicio de Roadmap (Tema 10) via outbox. Clave de partición: `student_id`.

#### `NODE_COMPLETED`
Se emite cuando un estudiante completa un nodo del roadmap.
```json
{
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a",
  "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "node_id": "node-uuid",
  "challenge_id": "challenge-uuid",
  "section_id": "section-uuid"
}
```

#### `NODE_UNLOCKED`
Se emite cuando se habilita un nuevo nodo para el estudiante.
```json
{
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a",
  "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "node_id": "node-uuid"
}
```

#### `COURSE_LEVEL_UP`
Se emite cuando el estudiante sube de nivel en el curso (curva PAR-09).
```json
{
  "course_id": "3207945e-0256-48ce-bf44-07b84d722d8a",
  "student_id": "3fa85f64-5717-4562-b3fc-2c963f66afa6",
  "new_level": 2,
  "total_xp": 1500
}
```

---

### 4.9. Dominio Sandbox (`sandbox.events`)

> **Espejo, no fuente.** Tema 06 no tiene contrato de eventos publicado, ni skill ni documento en su repo, así que el payload de abajo queda como última copia conocida y puede estar atrasado.

Emitidos por el microservicio de Sandbox/Runtime (Tema 06).

#### `EXECUTION_COMPLETED`
Se emite al finalizar la ejecución de código en el entorno aislado.
```json
{
  "execution_id": "9b1deb4d-3b7d-4bad-9bdd-2b0d7b3dcb6d",
  "status": "COMPLETED"
}
```
* **Valores válidos de `status`:** `COMPLETED`, `TIMEOUT`, `MEMORY_LIMIT`, `INTERNAL_ERROR`.

---

### 4.10. Dominio Administración / Configuración (`administration.events`)

> Catálogo de payloads: skill `backoffice-global-parameters-contract` del Skill Hub.

Emitidos por el microservicio de Backoffice (Tema 12). Clave de partición: `param_key`. Los servicios que leen parámetros de Backoffice (Roadmap, Accounting, Cursos, Usuarios, Motor) invalidan su caché local con este evento.

#### `GLOBAL_CONFIGURATION_CHANGED`
Emitido cuando un parámetro global de la plataforma es modificado desde el panel de Backoffice.
```json
{
  "param_key": "PAR-12",
  "value": { "initial_lives": 3, "max_lives": 5 },
  "version": 4,
  "old_value": "{\"initial_lives\":3,\"max_lives\":3}",
  "new_value": "{\"initial_lives\":3,\"max_lives\":5}",
  "changed_by": "11111111-2222-3333-4444-555555555555",
  "changed_at": "2026-10-16T12:00:00Z"
}
```
* **`param_key`:** Identificador único del parámetro de configuración, con la forma `PAR-XX` (por ejemplo `PAR-12` o `PAR-13`). También actúa como clave de partición Kafka.
* **`value`:** (JSON) Valor nuevo del parámetro como JSON nativo: número, texto, lista u objeto. Tiene la misma forma que devuelve `GET /api/backoffice/parameters/{key}`.
* **`version`:** (Integer) Versión del parámetro después del cambio. Solo crece: el consumidor descarta el evento si `version` no es mayor que la versión que ya aplicó para ese `param_key`.
* **`old_value` / `new_value`:** String siempre (los consumidores convierten al tipo esperado).
* `value` y `version` se sumaron sin cambiar los campos anteriores, así que `event_version` sigue en 1. Los consumidores que ignoran campos desconocidos (`@JsonIgnoreProperties(ignoreUnknown = true)`) no se ven afectados.

---

### 4.11. Dominio Comunidad (`community.events`)

> Producer: el servicio de Comunidad. Consumidor: `tpi-notifications` (contrato aceptado en tpi-notifications#203; plantillas en la migración V55).  
> Clave de partición: `recipient_user_id` en los cuatro eventos. El agregado es el destinatario del aviso.  
> Delivery: outbox transaccional, at-least-once; deduplicar por `event_id`. Un único punto de armado: `integration/kafka/CommunityEventPublisher`.

| `event_type` | Destinatario | Campos del payload |
|---|---|---|
| `COMMUNITY_ANSWER_RECEIVED` | El autor de la pregunta | `recipient_user_id`, `cohort_id`, `post_id`, `post_title`, `answer_id`, `actor_user_id` |
| `COMMUNITY_COMMENT_RECEIVED` | El autor del contenido comentado | `recipient_user_id`, `cohort_id`, `post_id`, `target_type` (`POST` o `ANSWER`), `target_id`, `comment_id`, `actor_user_id` |
| `COMMUNITY_ANSWER_ACCEPTED` | El autor de la respuesta aceptada | `recipient_user_id`, `cohort_id`, `post_id`, `answer_id`, `actor_user_id` |
| `COMMUNITY_CONTENT_MODERATED` | El autor del contenido | `recipient_user_id`, `cohort_id`, `target_type` (`POST`, `ANSWER` o `COMMENT`), `target_id`, `action`, `reason` |

`post_title` es la única variable de template de los cuatro (`{{post_title}}`, con respaldo «sin título»). Si no hay título se omite el campo o se manda `null`, **nunca string vacío**, que el template renderiza vacío.

`COMMUNITY_CONTENT_MODERATED` no trae `actor_user_id` a propósito: no hay con quién comparar para el auto-aviso. `action` es un código (`HIDE`, `RESTORE`, …) y `reason` es texto libre del moderador; el template no muestra ninguno de los dos.

---

### 4.12. Dominio Mercado (`market.events`)

> Producer: `tema-09-market-service`.  
> Catálogo de payloads: `docs/async_doc/market-asyncapi.yaml` en `tpi-market`. Tema 09 todavía no publicó una skill de contrato en el Skill Hub.  
> Delivery: outbox transaccional, at-least-once; deduplicar por `event_id`.

**Clave de partición:** `course_id` para todo el tópico. El agregado es la cohorte.

Por acá viajan las transacciones del mercado (`ITEM_CONFIRMED`, `LIFE_PURCHASE_CONFIRMED`, que consume Contabilidad) y los cinco eventos de ciclo de vida de una meta colectiva dirigidos a Notificaciones: `COLLECTIVE_GOAL_PUBLISHED`, `COLLECTIVE_GOAL_CLOSING_SOON`, `COLLECTIVE_GOAL_FUNDED`, `COLLECTIVE_GOAL_FAILED` y `COLLECTIVE_GOAL_CANCELLED`.

> **Sin garantía de orden entre transiciones de negocio.** La clave `course_id` ordena lo que ya entró al outbox, pero el despacho es asíncrono y desacoplado: una intención que falla transitoriamente al resolver destinatarios y queda en reintento puede quedar atrás de otra posterior del mismo curso. El consumidor no debe deducir el estado de una meta del orden de llegada.

**Nunca se emite un evento con una lista parcial de destinatarios:** si la resolución de destinatarios contra Cursos falla, la inserción en el outbox se revierte entera.

> ⚠ Los comandos de una orden suelta que Mercado publica en `accounting.events` (compra directa y subasta) salen hoy con `student_id` pelado, no con `student_id:course_id` como fija §4.5. Pendiente de alinear con T09.

---

## 5. Implementación del Envelope en Java 21

El wire es **snake_case**. Si el servicio declara `spring.jackson.property-naming-strategy: SNAKE_CASE` globalmente, el `ObjectMapper` de Kafka ya lee y escribe el sobre correctamente. Si no usa estrategia global, se deben declarar `@JsonProperty` explícitos:

```java
package com.utn.socialnotifications.shared.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record EventEnvelope<T>(
        @JsonProperty("event_id")      UUID eventId,
        @JsonProperty("event_type")    String eventType,
        @JsonProperty("event_version") Integer eventVersion,
        Instant timestamp,
        String producer,
        T payload
) {
    public static <T> EventEnvelope<T> create(final String eventType, final String producer, final T payload) {
        return new EventEnvelope<>(UUID.randomUUID(), eventType, 1, Instant.now(), producer, payload);
    }
}
```

---

## 6. Implementación del Emisor (Producer)

### Configuración en `application.yml`

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9094}
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.apache.kafka.common.serialization.StringSerializer
```

### Publicación Tipada

```java
@Service
public class ChallengeEventPublisher {

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public ChallengeEventPublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    public void publishChallengeCompleted(String studentId, String challengeId, int score) throws JsonProcessingException {
        ChallengeCompletedPayload payload = new ChallengeCompletedPayload(studentId, challengeId, score, 1, "JAVA");
        EventEnvelope<ChallengeCompletedPayload> envelope = EventEnvelope.create(
                "CHALLENGE_COMPLETED",
                "tema-03-challenges-service",
                payload
        );

        String json = objectMapper.writeValueAsString(envelope);
        kafkaTemplate.send("challenges.events", studentId, json);
    }
}
```

---

## 7. Implementación del Receptor (Consumer)

### Configuración de Consumer

```yaml
spring:
  kafka:
    bootstrap-servers: ${KAFKA_BOOTSTRAP_SERVERS:localhost:9094}
    consumer:
      group-id: social-notifications-group
      auto-offset-reset: earliest
      enable-auto-commit: false
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.apache.kafka.common.serialization.StringDeserializer
    listener:
      ack-mode: manual
```

### Consumer Multitópico con Confirmación Manual (`Acknowledgment`)

```java
@Component
public class SystemEventsListener {

    private static final Set<String> SYSTEM_NOTIFICATIONS_ALLOWED = Set.of(
            "ACADEMIC_DATA_EXPIRING",
            "STUDENT_AT_HIGH_RISK",
            "EXPORT_READY"
    );

    private static final Set<String> CHALLENGES_ALLOWED = Set.of("CHALLENGE_COMPLETED");

    private final NotificationService notificationService;

    public SystemEventsListener(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @KafkaListener(topics = "challenges.events", groupId = "social-notifications-group")
    public void onChallengeResults(EventEnvelope<?> event, Acknowledgment acknowledgment) {
        notificationService.processEvent(event, acknowledgment, CHALLENGES_ALLOWED);
    }

    @KafkaListener(topics = "notifications.events", groupId = "social-notifications-group")
    public void onSystemNotifications(EventEnvelope<?> event, Acknowledgment acknowledgment) {
        notificationService.processEvent(event, acknowledgment, SYSTEM_NOTIFICATIONS_ALLOWED);
    }

    @KafkaListener(topics = "users.events", groupId = "social-notifications-group")
    public void onUserLifecycle(String rawPayload, Acknowledgment acknowledgment) {
        userLifecycleEventsListener.onUserEvent(rawPayload, acknowledgment);
    }
}
```

---

## 8. Resiliencia, Retries y Dead Letter Topics (DLT)

1. **Reintentos en memoria:** Ante fallas transitorias de procesamiento (e.g. timeout de base de datos), el consumidor reintenta hasta **3 veces** con un intervalo fijo de **2000 ms** (`FixedBackOff`).
2. **Derivación a DLT:** Si se agotan los reintentos, el mensaje es derivado a su Dead Letter Topic mediante un `DeadLetterPublishingRecoverer`:
   - Regla general: `<dominio>.events.DLT` (ej. `notifications.events.DLT`, `llm.events.DLT`).
   - Excepción de correo: fallas fatales de email caen en el buzón **`mail.events.dlt`** (en minúsculas).
3. **Idempotencia:** Si un mensaje ya fue procesado con anterioridad (mismo `event_id`), se realiza el ACK inmediato para confirmar el offset sin reejecutar la lógica de negocio.

### 8.1. Excepción y Desvío de Privacidad: Tópico `llm.events.DLT` (Tema 07)

> **Acuerdo Formal de Plataforma:** Homologado el 10/10/2026 y revalidado el 17/10/2026 entre Tema 11 (Social y Notificaciones — Autoridad de Infraestructura y Gobierno del Broker) y Tema 07 (LLM Service — G03 Evaluador, US #4463 / Tarea #4465).

Por regla general (§8 punto 2), los Dead Letter Topics almacenan el registro original devuelto por el `DeadLetterPublishingRecoverer`. Sin embargo, para **`llm.events.DLT`** rige una **excepción formal de Privacidad por Diseño (*Privacy by Design*)**:

1. **Sobre Redactado (Prohibición de Contenido Sensible):**  
   Al operar el cluster en modo `PLAINTEXT` sin ACLs de autorización granular activadas en `tpi-system-compose`, el publicador de errores de `llm-service` **NUNCA debe publicar el registro original completo ni el texto de las conversaciones de los estudiantes**.
   - Publica exclusivamente un **sobre redactado de metadatos técnicos**.
   - El esquema canónico del sobre remite formalmente a la especificación oficial de **`llm-service.asyncapi.yaml` (v9.5.0+)** de Tema 07, estructurado en `snake_case`:
     - `event_id` (`UUID`): Identificador único del evento DLT para deduplicación.
     - `event_type` (`String`): Tipo de evento rechazado (ej. `ATTEMPT_CLOSED`).
     - `event_version` (`Integer`): Versión del contrato (preservada incluso ante rechazo por versión distinta de 1).
     - `attempt_id` (`UUID`): Identificador del intento evaluado.
     - `course_cohort_id` (`UUID`): Identificador de cohorte/curso, que actúa como **clave de partición obligatoria** (`Kafka Key`).
     - `size_bytes` (`Integer`): Tamaño en bytes del payload descartado.
     - `sha256` (`String`): Huella criptográfica del cuerpo descartado para verificación forense de integridad.
     - Motivo o categoría de descarte (error de contrato, formato o validación).

2. **Lista Blanca de Cabeceras Kafka (Headers Whitelist):**  
   Queda terminantemente prohibido inyectar trazas de error, stacktraces o fragmentos del JSON en cabeceras de transporte (e.g. `x-exception-message`, `x-exception-stacktrace`).  
   Únicamente se propagan cabeceras técnicas en lista blanca estricta con formato validado:
   - `traceparent` (W3C Trace Context válido, ver §2).
   - `X-Request-Id` (UUID o token de correlación válido).
   - Los headers de identidad del evento original (`event_id` y `event_type`).
   - `organization_id` (UUID canónico, el mismo valor que el campo del sobre; obligatorio en eventos de tenant y `null` solo en tipos globales). Un evento de tenant sin él se rechaza y va al DLT.

3. **Política de Retención Reducida (24 Horas):**  
   A diferencia del valor global de 7 días (168 h / `log.retention.hours=168`), el tópico `llm.events.DLT` se configura y concilia en `event-bus/init-topics.sh` con una política de retención explícita de **24 horas** (`retention.ms=86400000`). Al ser un sumidero técnico de auditoría y no un canal de almacenamiento histórico, 24 horas garantizan el margen necesario para diagnóstico operacional sin saturar espacio en disco.

4. **Flujo de Reintento y Reproceso Asíncrono:**  
   - **El DLT no avisa ni reintenta:** Ningún consumidor escucha reactivamente `llm.events.DLT` para gatillar acciones de usuario.
   - **Reproceso a cargo de Desafíos Prácticos (Tema 05):** Si una entrega rechazada debe reenviarse tras un error transitorio o reconfiguración, el reintento lo realiza Tema 05 generando un aviso con un **`event_id` nuevo**. No existe reproceso automático desde el DLT.

5. **Límites de Tamaño de Payload en Plataforma:**  
   - **Límite duro del Broker Kafka:** **1024 KiB (1 MiB)** (`message.max.bytes` / `max.request.size`). Todo mensaje que supere este umbral es rechazado a nivel de transporte en el momento de producir.
   - **Recomendación de Diseño y Límite de Operación del Piloto (Tema 05):** Payloads de aplicación de hasta **512 KiB** netos, con un techo de **4.000 puntos de código por turno de chat** (máximo 200 turnos por sesión), dejando margen seguro para cabeceras y envolventes JSON.

---

## 9. Checklist de Integración para los 12 Grupos (SkillHub Ready)

Antes de conectar tu microservicio al bus de eventos compartido en staging/producción, verifica el siguiente checklist:

- [ ] **Sobre de 6 campos obligatorios en snake_case:** El JSON contiene `event_id`, `event_type`, `event_version`, `timestamp`, `producer` y `payload`; `organization_id` es obligatorio en eventos de tenant (`null` solo en tipos globales), coincide con el header y un evento de tenant sin él se rechaza y va al DLT.
- [ ] **`event_version` obligatorio:** El valor es `1` (`Integer`). Mensajes sin versión o con versión distinta de 1 serán descartados.
- [ ] **`event_type` canónico:** Escrito en inglés y en formato `SCREAMING_SNAKE_CASE`.
- [ ] **Payload en snake_case:** Todos los campos del payload usan snake_case (ej. `student_id`, `challenge_id`, `attempt_number`). Única excepción: las claves de `payload.variables` de las solicitudes de correo, que son los marcadores de cada plantilla (§4.3.B).
- [ ] **Tópico de Dominio Oficial:** Publicas en `<dominio>.events` según la tabla oficial de §3 (no se crean tópicos por microservicio ni por caso de uso).
- [ ] **Key del Mensaje Kafka:** La clave de partición es el ID del agregado de negocio **del mensaje**. Si tu dominio tiene más de un agregado, su sección en §4 dice cuál va con cuál. Para una respuesta a un comando que no se pudo leer entero, aplica la regla de fallback de §1 punto 4.
- [ ] **Payloads con su dueño:** El `event_type` y el payload que publicas están en la skill de contrato de tu dominio, no en este documento (§4). Si tu dominio todavía no tiene una, publicala.
- [ ] **Consumer Group Propio:** Tu `group-id` identifica a tu equipo (`tema-XX-service-group`) y nunca reutiliza el de otro grupo.
- [ ] **Texto JSON Plano:** Se utiliza `StringSerializer` y `StringDeserializer`. No se inyectan clases Java en los headers.
- [ ] **`EventEnvelope` compatible:** Si no usás `property-naming-strategy: SNAKE_CASE` global, el record tiene `@JsonProperty` en los campos del sobre.
- [ ] **Tracing opcional:** Si propagás traza distribuida, el header `traceparent` viaja como texto plano W3C Trace Context y puede ser ignorado por consumidores sin tracing (§2).
