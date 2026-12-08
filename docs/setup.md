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

For a standalone Java application, determine the released version `X` of
`ai.loomspan:loomspan-spring-boot-starter` in the application's resolved dependency.
Ask your assistant to use its supported skill manager to install the complete
`agent-skills/loomspan-docs` directory from
`https://github.com/loomspan/loomspan-framework` at the exact tag `vX`.
Default to project scope, or an explicitly requested supported scope. Preserve
all reference files. Before installation, verify `name: loomspan-docs`,
`loomspan-component: framework`, and `loomspan-version: X` in `SKILL.md`.
Report the tag, resolved source revision, installed version and scope.
If the exact release or complete docs are unavailable or mismatched, report the
source and reason and stop. Snapshot installation is outside this release workflow.
If the host cannot inspect exact sources or install skills, report that limitation.

For example, replace `X` with the starter release and ask:

```text
Install agent-skills/loomspan-docs from loomspan/loomspan-framework tag vX
in supported project scope. Check its name, Framework marker and exact version,
then install the complete folder and report the actual result.
```

Cloud users follow the Cloud-owned
`platform/agent-skills/loomspan-cloud-install/SKILL.md` workflow.
Sidecar users follow the Sidecar-owned
`agent-skills/loomspan-sidecar-install/SKILL.md` workflow.
Each accepts one product release and selects Framework docs from its release POM.
[Cloud guidance](https://github.com/loomspan/loomspan-cloud/tree/main/platform/agent-skills)
and [Sidecar guidance](https://github.com/loomspan/loomspan-sidecar/tree/main/agent-skills).

After installation, requests can be as direct as:

```text
Use loomspan-docs to help me design this application's skill tree.
Use loomspan-docs to integrate invocation and error handling in my Java service.
```

Runtime investigation also requires a configured Console MCP connection. Follow
[Console setup](console-setup.md); installing its skill alone does not connect it.

For an assistant-led integration, use this request after choosing the runtime:

```text
Install the complete loomspan-docs folder from the Framework tag matching
my starter release in supported project scope. Report installed version,
source revision and any host limitations.
Then follow the matching runtime's quickstart to implement and run one skill.
Report the observed invocation result separately from installation status.
For embedded Java runtime inspection, follow the servlet bridge and Console setup,
verify the installed MCP tools, and inspect the resulting execution. If local MCP
access is unavailable, explain the browser inspection steps and the evidence gap.
```
