# Mensajes de Motor en `challenges.events`

Fixtures para `ChallengeEventsInboundHandlerTest`. Se copiaron de
`tpi-engine-challenge` (solo lectura) en su `develop`, commit `0e4355f`
(2026-10-05), y el 2026-10-11 se pasaron **a mano** a snake_case (sobre y
payload), que es la forma de `contratos-kafka` v8 y la única que Accounting lee.
La identidad usa los nombres del contrato (`id_user`, `id_course`, `id_node`,
`id_attempt`), no la conversión mecánica de `userId`. Los valores no se tocaron.

Motor ya publica en snake_case (su PR #211, mergeada el 2026-10-11; el issue
#202 lo cerró Motor a mano, sin palabra clave). El 2026-10-14 se compararon con
su `develop` (`380e0cc`) y con su esquema
`docs/contracts/eventos-cierre-schema.json` (claves, `required`, tipos y
enums):

- `aborted.json`, `completed-normal-approved.json` y
  `completed-normal-disapproved.json` cumplen el esquema completo. Los dos
  primeros, además, coinciden en nombres y valores con lo que arma su
  `EventSerializationTest`.
- `completed-v8-published.json` es un payload mínimo: le faltan 19 claves
  requeridas. Es lo que Motor publicó en la PR #222, copiado tal cual.
- `completed-lives-approved.json` trae `challenge_id: null` y
  `difficulty: null`. El esquema admite el segundo, pero no el primero (exige un
  string). Es lo que arma el código de Motor para una recuperación: en su
  `AttemptClosureEventAssemblerTest`
  (`recoveryCompletionGrantsLifeButKeepsCoinsAndXpAtZero`) el intento
  `RECOVERY` se arma sin `challengeId`. Es una discrepancia entre el esquema y
  el código de Motor, no de Accounting.
- `completed-normal-malformed-fields.json` incumple el esquema a propósito.

La única diferencia que se corrigió fue `difficulty: "EASY"` en `aborted.json`,
que el esquema ya no admite (`BASIC`, `MEDIUM` o `ADVANCED`): pasó a `BASIC`.
Accounting no usa ese campo.

| Archivo | Origen |
|---|---|
| `completed-v8-published.json` | **Copiado tal cual** del mensaje que Motor publicó en su comentario de la PR #222 de tpi-accounting (2026-10-11), el wire de tpi-engine-challenge#211 (`contratos-kafka` v8). Es el único que no pasó por nuestra conversión. |
| `completed-normal-approved.json` | Copiado del JSON de `EventSerializationTest.completedEvent()` (shared/events). |
| `aborted.json` | Copiado del JSON de `EventSerializationTest.abortedEvent()`. |
| `completed-normal-approved-with-bonuses.json` | **Armado a mano** a partir de `completed-normal-approved.json`, con el `resources.bonuses` que describe tpi-engine-challenge#609 (`[{type, coins, xp}]`, con `coins` 214.00 y un bono `DAILY_GOAL` de 114.00 que es parte de ese total). No es un mensaje que Motor haya publicado: la PR sigue abierta. Si cambia la forma del campo, se ajusta acá. |
| `completed-normal-disapproved.json` | **Armado a mano.** Reglas de `AttemptClosureEventAssembler.completed` (`STATUS_DISAPPROVE`) y `AttemptRewardRules.costsLife`. |
| `completed-normal-malformed-fields.json` | **Armado a mano, no es un mensaje que Motor haya publicado.** Un aprobado de `NORMAL` con campos de Motor mal tipados: `coins` como texto, un `null` en `active_item` y banderas que no son booleanas. Sirve para los casos de borde del lector. |
| `completed-lives-approved.json` | **Armado a mano.** Reglas de `AttemptRewardRules.grantsLife` y el caso `recoveryCompletionGrantsLifeButKeepsCoinsAndXpAtZero` de `AttemptClosureEventAssemblerTest`. |

Los tres armados a mano no salen de un JSON que Motor haya generado: se
serializaron mirando sus records (`Event`, `ChallengeClosurePayload`,
`ChallengeClosureResources`, `ChallengeClosureResult`) y sus reglas. Los
`event_id` e `id_attempt` de esos tres se cambiaron para distinguirlos.

Accounting lee solo snake_case: un mensaje en camelCase llega sin identidad y
va al DLT (lo cubre `aClosureInCamelCaseIsMalformed`).
