# Skill Hub (MCP) en Claude Code

El repo trae un [`.mcp.json`](../.mcp.json) que conecta Claude Code al Skill Hub de la cátedra
(`https://marketplace-utn.tech/api/mcp`): el catálogo de convenciones y contratos entre servicios
que comparten todos los equipos. Claude lo consulta antes de escribir código Java.

El archivo **no contiene ninguna key**: solo referencia la variable de entorno `SKILL_HUB_API_KEY`.
Cada integrante usa **su propia** key; nunca se comparte ni se commitea.

## Configuración (una sola vez por persona)

VS Code solo lee las variables de entorno al arrancar. Para no depender de cómo se abre, la key
queda como **variable de tu usuario**: llega a VS Code aunque lo abras desde el ícono.

1. Entrar al Skill Hub con tu cuenta y generar una API key.
2. Cargarla, **sin pegarla nunca en el chat de Claude**. Cualquiera de estas dos:
   - Pedirle a Claude "configurá el Skill Hub": corre `.tpi/setup/preparar.sh pedir skill_hub`,
     que abre sola una ventana de terminal y te pide la key sin mostrarla.
   - O a mano, en PowerShell:
     ```powershell
     $s = Read-Host "API key del Skill Hub" -AsSecureString
     [Environment]::SetEnvironmentVariable('SKILL_HUB_API_KEY', [Net.NetworkCredential]::new('', $s).Password, 'User')
     ```
3. Cerrar **todas** las ventanas de VS Code y volver a abrirlo. Listo: no hay que repetirlo.

La key queda en tu perfil de Windows (solo tu usuario la lee). Si la regenerás en el hub, repetir
el paso 2.

### macOS / Linux

`preparar.sh pedir skill_hub` la guarda en `~/.config/skillhub/api-key` (permisos 600). Falta
exportarla:

- Linux: agregar a `~/.profile` la línea
  `export SKILL_HUB_API_KEY="$(cat ~/.config/skillhub/api-key)"` y volver a iniciar sesión.
- macOS: las apps abiertas desde el Dock no leen `~/.zshrc`. Agregar la misma línea a `~/.zshrc`
  y abrir VS Code con `code .` desde la terminal, o correr
  `launchctl setenv SKILL_HUB_API_KEY "$(cat ~/.config/skillhub/api-key)"` (dura hasta reiniciar).

## Primera vez en el repo

Al abrir Claude Code, pregunta si confiás en el server `skillhub` del `.mcp.json`: aceptar.
Para verificar, escribir `/mcp` en el chat de Claude Code (no en la terminal): `skillhub` debe
figurar como conectado.

## Problemas comunes

- **401 "API key inválida, revocada o ausente"**: correr `.tpi/setup/preparar.sh check` (o
  pedírselo a Claude). Si dice "guardada, pero este VS Code se abrió antes", quedó alguna
  ventana abierta de antes: cerrarlas todas y reabrir. Si dice "no configurada", falta el paso 2.
  Si la variable está y sigue el 401, la key está revocada: generar otra y repetir el paso 2.
- **No aparece la pregunta de aprobación**: revisar el estado con `/mcp`; si el server figura
  como rechazado, reabrir la aprobación con `claude mcp reset-project-choices`.
