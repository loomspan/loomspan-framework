# Setup and integration choices

## Choose the runtime boundary

For **embedded Java**, use a Java 21+ application with the Loomspan Spring Boot
starter. This checkout targets Spring Boot 4.2.0-RC2 and Spring AI 2.1.0-RC2.
Maven builds need 3.9+; the framework checkout includes a wrapper. Follow the
[Java quickstart](quickstart-java.md).

For **Sidecar**, use the separate
[Loomspan Sidecar repository](https://github.com/loomspan/loomspan-sidecar) and its
version-matched setup guidance. Applications call its HTTP API; an SDK is not a
prerequisite. Determine the exact Sidecar target first, then use its POM dependency
to select framework guidance. Framework and Sidecar version numbers are independent.
Do not assume an SDK or language-specific Agent Skill exists without checking its
owner's published sources.

## Configure model access

Model-backed YAML skills select a named model alias. The alias selects a named
connection and a provider model ID. Supported chat drivers are `openai`, `anthropic`,
and `gemini`. The `openai` driver uses stateless Responses for OpenAI, Meta,
OpenRouter and Ollama. For local Ollama, use `http://127.0.0.1:11434/v1` with
`api-key: ollama`; authenticated deployments require their actual credentials.
Services must accept Responses; Chat Completions-only endpoints are unsupported.
Loomspan does not inherit `spring.ai.*` settings.

TypeSafe Choice, Noul, and Score use the independently versioned Decisions pack
through ordinary `executor: typesafe` YAML leaves. Supply resolved credentials
and endpoint values through captured executor/skill maps; Framework model aliases
and connections do not configure the pack. Read the
[TypeSafe pack reference](../agent-skills/loomspan-docs/references/skill-authoring/typesafe-skills.md)
for its local artifact, declaration and invocation-time limitations.

The quickstart shows one chat connection. For additional providers, gateways, retry
policies, and timeouts, use the authoritative
[connection reference](../agent-skills/loomspan-docs/references/skill-authoring/model-selection-and-connections.md).
Compatibility with an OpenAI-style endpoint is feature-specific; do not assume
that tools, media, structured output, reasoning options, and usage reporting all
behave identically.

## Equip your development assistant

Start with the assessment prompt in the [README](../README.md). Once an integration
and exact runtime version are chosen, ask your assistant to follow
[loomspan-install](../agent-skills/loomspan-install/SKILL.md).

The installer selects the `loomspan` router, `loomspan-docs` references, and
`loomspan-console` guidance. Sidecar customers also need Sidecar authoring guidance;
SDK guidance, when available, follows the actual SDK dependency. The installer
checks exact sources and compatibility evidence before using the host's skill
manager. It defaults to supported project scope and reports missing host capabilities.
It does not change dependencies or runtime configuration.

Release `X` selects source tag `vX`. A snapshot uses main only if its root POM
matches the exact selected snapshot. Those source rules apply to Framework and
Sidecar. Console uses the matching Cloud download or exact Cloud revision.
Choose the Console version separately and follow [Console setup](console-setup.md)
for the tested Framework version and package instructions.

After installation, requests can be as direct as:

```text
Use loomspan-docs to help me design this application's skill tree.
Use loomspan-docs to integrate invocation and error handling in my Java service.
```

Runtime investigation also requires a configured Console MCP connection. Follow
[Console setup](console-setup.md); installing its skill alone does not connect it.

For an assistant-led integration, use this request after choosing the runtime:

```text
Use the selected exact Loomspan runtime and Console product versions.
Follow loomspan-install to install the complete guidance set in supported project
scope, reporting installed versions, source revisions and any host limitations.
Then follow the matching runtime's quickstart to implement and run one skill.
Report the observed invocation result separately from installation status.
For embedded Java runtime inspection, follow the servlet bridge and Console setup,
verify the installed MCP tools, and inspect the resulting execution. If local MCP
access is unavailable, explain the browser inspection steps and the evidence gap.
```
