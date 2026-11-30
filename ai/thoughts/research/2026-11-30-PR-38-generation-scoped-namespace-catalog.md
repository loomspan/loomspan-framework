---
date: 2026-11-30T13:33:16-08:00
researcher: Codex (GPT-6.1-sol)
git_commit: 14a123be47379acba90d1fd2b401877f2d8609a3
branch: main
repository: loomspan-framework
topic: "PR 38 generation-scoped namespace catalog"
tags: [research, codebase, observability, namespace, generation, authorization]
status: complete
last_updated: 2026-11-30
last_updated_by: Codex
---

# Research for PR 38 generation-scoped namespace catalog

## Research question

Map the current Framework Console observability surface, generation snapshots,
invocation metadata, effective entry-point policies, fixture corpus, and Java–Go
compatibility handling for `ai/thoughts/tickets/loomspan-pr-38-generation-scoped-namespace-catalog.md`.
This is Step 1 of the approved Full 5-Step Pipeline.

## Developer decisions and checkout scope

- Keep `consoleCompatibilityVersion` unchanged. The current Maven product version
  is `1.0.0-beta.10-SNAPSHOT`.
- Framework has no production deployments. The developer permits breaking
  changes needed for this ticket and requests no compatibility shims.
- At the start of research, HEAD was
  `14a123be47379acba90d1fd2b401877f2d8609a3` on `main`. The ticket was the only
  untracked file, with no tracked staged or unstaged edits.
- Research changed only this artifact. No tests were run during research.

## Summary

The existing public `SkillCatalog` is an eager immutable snapshot containing one
namespace, generation ID, optional publication label, and all callable descriptors
for that namespace. It contains descriptions and schema strings, with no access
policy field. `SkillGeneration` owns this catalog alongside immutable capability
metadata, YAML definitions, and executor registrations. The generation manager
selects the active generation under the same monitor used by publication.

The servlet Console adapter currently offers an instance snapshot and separate
paginated skill-list and skill-detail routes. The diagnostic skill catalog
aggregates all active namespaces and exposes provenance and effective output
schemas. It has a different purpose and shape from invocation metadata. No
namespace invocation catalog route exists in the checkout.

Effective declarative access for a Java method or a model YAML skill comes from
its capability policy. Executor YAML leaves require both their YAML policy and
the policy of the captured Java executor registration. Each role list contains
alternatives, and the two lists are conjunctive. Management inspection is
unfiltered by caller skill roles. The current policy evaluator also honors the
host's role prefix and hierarchy.

## Detailed findings

### Generation identity, capture, and retirement

- `src/main/java/ai/loomspan/internal/skill/SkillGenerationManager.java:44`
  owns active namespaces, a publication monitor, and published generations.
  Startup initializes default plus namespaces assigned fixed Java declarations
  or executor registrations. Empty namespaces have real generation identities.
- `SkillGenerationManager.java:121` returns one active `SkillGeneration` under
  `generationMonitor` and throws `SkillReloadException` for a missing namespace.
  The existing exception is a Java reload failure, with no HTTP-specific
  missing-namespace mapping.
- `SkillGenerationManager.java:142` captures namespace status rows under the
  monitor. Every row comes from one generation and includes its ID, publication
  label, runtime trace policy, and mission timeout. Rows are sorted by namespace.
- `SkillGenerationManager.java:255` builds a complete detached generation before
  publication. IDs use a manager-specific random UUID plus an increasing
  ordinal. A restart creates a different UUID even with the same publication
  label. Publication labels preserve null and exact supplied strings, including
  empty strings.
- `SkillGenerationManager.java:303` swaps the active generation under the
  monitor. Preparation has no active-state effect. Publishing checks the target's
  expected base ID. Removal also occurs under this monitor.
- `SkillGenerationManager.java:343` captures the root-reachable callable graph
  and executor-owner generations under that monitor and retains runtime leases.
  Admission then validates dependencies outside the monitor. This path is for
  execution and includes graph validation and ownership accounting.
- `src/main/java/ai/loomspan/internal/skill/SkillGeneration.java:78` copies the
  capability, definition, executor, and configuration maps. It constructs the
  public and diagnostic catalogs eagerly. `close()` closes the execution runtime,
  while metadata accessors remain simple reads of retained objects.
- `src/main/java/ai/loomspan/internal/skill/DefaultSkillReloader.java` provides
  the supported reload facade and delegates active snapshot reads to the
  generation manager. Candidate updates expose their own immutable snapshot.

### Callable metadata and schemas

- `src/main/java/ai/loomspan/api/SkillCatalog.java:11` is deliberately supported
  Application API. It exposes namespace, generation ID, optional publication
  version, sorted descriptors, and exact local-name lookup. Its documentation
  explicitly describes discovery as unfiltered.
- `src/main/java/ai/loomspan/api/SkillDescriptor.java:11` contains namespace,
  local name, description, kind, input schema, and nullable output schema.
  Schemas are JSON text strings. The qualified name is derived from namespace
  and local name.
- `src/main/java/ai/loomspan/internal/skillapi/DefaultSkillCatalog.java:24`
  builds descriptors from `CapabilityMetadata`, validates namespace ownership,
  rejects duplicates, and sorts by exact qualified name.
- `src/main/java/ai/loomspan/internal/core/CapabilityMetadata.java:13` retains
  invocation policy, executable invoker, tool descriptor, resolved input
  contract, and diagnostic source. Its public modifier is internal technical
  exposure under repository API policy.
- `src/main/java/ai/loomspan/internal/core/CapabilityToolDescriptor.java:5`
  contains the effective input and output schema strings. Output schema, when
  present, is validated as JSON object text.
- `SkillGenerationManager.java:255` combines fixed `@SkillMethod` capabilities
  with published YAML definitions. Executor YAML leaves are callable `JAVA`
  capabilities. Standalone `@SkillExecutor` registrations have a separate index
  and are absent from callable catalogs.
- `src/main/java/ai/loomspan/internal/runtime/observation/catalog/DefaultRegisteredSkillCatalog.java:24`
  builds the existing diagnostic summary/detail representation from capability
  metadata and YAML source. It retains declaration form and provenance, authored
  YAML, and nullable output schema. It does not expose invocation descriptions,
  input schemas, or entry policies.

### Entry authorization and executor policy composition

- `src/main/java/ai/loomspan/internal/security/SkillAccessPolicy.java:8`
  represents `UNRESTRICTED`, `DENIED`, or `ROLES`, with an immutable list and an
  annotation-provenance flag. Empty Java `@RolesAllowed` remains a role policy.
  Omitted or empty YAML roles are unrestricted.
- `src/main/java/ai/loomspan/internal/security/SkillAccessPolicyResolver.java:18`
  uses Spring's JSR-250 annotation scanner for method/class/interface resolution.
  `@PermitAll`, `@DenyAll`, and `@RolesAllowed` supply the declarative policy.
- `src/main/java/ai/loomspan/internal/security/SkillRoleEvaluator.java:24`
  evaluates the policy using the host's `GrantedAuthorityDefaults` and
  `RoleHierarchy`. Default authority prefix is `ROLE_`. Listed roles are an OR.
- `SkillRoleEvaluator.java:35` locates an executor leaf's binding in the admitted
  snapshot and ANDs the leaf capability policy with its executor registration
  policy. A single flattened OR list would describe different authorization.
- `src/main/java/ai/loomspan/internal/skill/SkillDependencyValidator.java:173`
  resolves local or qualified executor references in the captured namespace map,
  checks foreign namespace visibility, selects the registration and configuration,
  and creates an immutable executor binding with the owner generation ID.
- `src/main/java/ai/loomspan/internal/skill/SkillAdmissionSnapshot.java:9`
  retains selected generations and executor bindings. The registration used by
  authorization is the captured one, even after replacement or removal.
- `SkillGenerationManager.java:487` copies Java capabilities and executors once
  from the Java bean scanner. Normal prepared publications attach the same fixed
  registrations assigned to that namespace. Internal tests can construct
  `SkillGeneration` values with different executor registrations and verify
  captured-policy selection.
- `src/test/java/ai/loomspan/internal/skill/ExecutorDependencyResolutionTest.java:253`
  verifies that retained and fresh admission snapshots select their own executor
  registration policies even when the callable's owning generation is shared.
- Application expression advice is evaluated on real invocation. Declarative
  catalog metadata does not predict argument-dependent `@PreAuthorize` results.
  Child roles and runtime namespace authority are separate invocation checks.

### Console REST wiring, security, and response conventions

- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityApiPaths.java:5`
  reserves `/_loomspan/observability/v1`. Existing routes include `instance`,
  `skills`, individual skills, active executions, activity, and traces/artifacts.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityRouteRegistrar.java:95`
  creates the runtime and dynamically registers GET handlers after configuration
  and collision checks. It installs a reserved-root fallback and rolls back
  mappings if activation fails.
- `ObservabilityRouteRegistrar.java:127` creates a process UUID once per
  observability runtime. This same UUID supplies both instance response metadata
  and authenticated response headers. It supplies generation-manager functions
  for current diagnostic catalog and namespace-status reads.
- `src/main/java/ai/loomspan/internal/observability/ObservabilityRuntime.java:27`
  stores runtime identities, suppliers, registries, configuration, and trace
  facilities. Its constructors and supplier types are internal wiring.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityRestController.java:56`
  serves the instance DTO. It obtains diagnostic count and namespace status via
  separate runtime reads. Skill list at line 80 is cursor-paginated. Detail at
  line 109 performs an exact registered-name lookup.
- `src/main/java/ai/loomspan/autoconfigure/LoomspanObservabilityWebAutoConfiguration.java:115`
  registers the API-key filter over the whole reserved root for all dispatcher
  types. Infrastructure beans have no supported replacement SPI.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityApiKeyFilter.java:24`
  requires exactly one `X-loomspan-Api-Key` header matching the configured key.
  It installs an observability operator authentication, restores the previous
  security context, adds `Cache-Control: no-store`, and adds
  `X-loomspan-Instance-Id` after successful authentication. Non-GET methods are
  rejected. Missing/invalid credentials yield 401 with
  `LOOMSPAN_API_KEY_REJECTED`.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityAccessService.java:7`
  defines read-operation labels and accepts only its operator authentication.
  Operation names do not encode caller skill-role filtering.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityProblem.java:3`
  defines the existing problem envelope, including `NOT_FOUND`, `INVALID_REQUEST`,
  `LIMIT_EXCEEDED`, and `APPLICATION_ERROR`. Existing exact detail misses produce
  404/NOT_FOUND through `ObservabilityRestController.java:494`.
- `src/main/java/ai/loomspan/internal/observability/web/BoundedJsonPageWriter.java:10`
  enforces a 16 MiB cap for paginated serialization. Its `writeObject` method
  serializes an object without a byte-length limit. The existing APIs distinguish
  a complete object from a page with `hasMore` and `nextCursor`.
- `src/main/java/ai/loomspan/internal/observability/web/dto/ObservabilityDtos.java:22`
  contains the current response records. `publicationVersion` on namespace
  status and `outputSchema` on detail explicitly serialize JSON null when absent.
  The current response schema has no namespace invocation catalog record.
- mTLS is a deployment transport boundary. This checkout's adapter performs
  Console API-key authentication and coexists with the host servlet/security
  environment. The ticket calls for this existing authentication boundary.

### Java–Go compatibility and consumers

- `pom.xml:9` defines `1.0.0-beta.10-SNAPSHOT` as the product version.
  `src/main/resources-filtered/META-INF/loomspan-release.properties:1` sets
  `consoleCompatibilityVersion=${project.version}`.
- `src/main/java/ai/loomspan/internal/release/LoomspanReleaseVersion.java:12`
  validates and loads that single filtered resource. The instance endpoint and
  canonical trace writer use this source.
- `loomspan-console/internal/buildtool/productversion.go:13` extracts the direct
  root-POM version for Console packaging. `loomspan-console/internal/release/version.go:9`
  holds the build-injected product version and defaults to `development`.
- `loomspan-console/internal/applicationclient/client.go:200` compares the
  instance marker exactly with the expected version, then validates instance
  metadata and the single matching instance header. No separate protocol counter
  exists for the new read.
- Existing protected protocol consumers include Go `applicationclient`, Console
  observability services and MCP adapters, and browser contracts in
  `loomspan-console/web/src/api/contracts.ts`. Existing instance/skill routes
  supply these consumers. The new catalog consumer is the sibling Cloud proxy
  described in its PR 2.3.7 ticket.
- The sibling Cloud documents were available read-only. Its integration contract
  requires a complete single read with namespace/instance/generation/publication
  identity. The roadmap caches catalogs across callers and compares fresh
  observations before serving or replacing them. It defines no route spelling or
  entry-policy wire representation. Cloud owns client/cache/browser integration.

## Surface classification and exposure inventory

| Inventory | Current classification and evidence |
| --- | --- |
| Public declarations, interfaces, constructors | `SkillCatalog`, `SkillDescriptor`, and `SkillReloader` are Application API under the closed allowlist. Internal manager, runtime, DTO, and policy declarations are Internal or accidentally exposed implementation regardless of Java visibility. |
| Supported SPI | The repository exposes no supported Java SPI or bean-replacement contract. Infrastructure beans do not create one. |
| Spring beans and conditions | Observability web auto-configuration creates infrastructure beans and servlet filter registration. These are internal integration machinery. |
| Configuration and manifests | Existing `loomspan.observability.*`, `rbac_roles`, executor references, JSR-250 policies, and namespace visibility have documented Configuration and manifest contracts. The requested read consumes their resolved metadata. |
| Serialized formats | The Console Java-to-Go REST/SSE and consumed NDJSON boundary is a deliberately coordinated same-version serialized contract. Existing fixture writers and consumer tests establish executable protocol evidence. The ticket authorizes an additional namespace read. |
| Traces and diagnostic metadata | Existing trace and observability formats are Ephemeral diagnostic formats with protected current-run usefulness, fidelity, and access boundaries. A cross-process consumer does not create a supported Java API. |
| Tests and fixtures | Current fixture and semantic tests verify present behavior. They do not independently create additional Application API or Supported SPI. |
| Verified usage | Public catalog usage is in reload snapshots and tests. Diagnostic catalogs supply current Console list/detail/count. Cloud's future consumer is documented in the sibling ticket, with implementation outside this Framework ticket. |

`src/test/java/ai/loomspan/architecture/LoomspanPublicSurfaceArchitectureTest.java:27`
is the executable authority for the supported Java surface. Repository guidance
requires it after changing production types.

## Verification and fixture map

- `src/test/java/ai/loomspan/internal/observability/web/NamespacePublicationObservationIntegrationTest.java`
  starts real servlet engines and exercises staged versus published reads,
  empty namespaces, exact publication strings, removal, and restart identities.
  It uses `ObservabilityRestIntegrationTest.TestApplication` with an unused YAML
  location and accesses `SkillReloader` through Spring.
- `src/test/java/ai/loomspan/internal/observability/web/ObservabilityRestIntegrationTest.java`
  uses MockMvc with real auto-configuration and filter registration for
  authentication, list/detail, header, invalid-method, and invalid-query checks.
- `src/test/java/ai/loomspan/internal/observability/web/ObservabilityHostSecurityIntegrationTest.java`
  exercises API-key behavior with the host security stack and forwarded requests.
- `src/test/java/ai/loomspan/internal/skill/SkillGenerationManagerTest.java:38`
  uses a controlled publication overlap to verify namespace status retains one
  generation while publish waits on the same monitor.
- `src/test/java/ai/loomspan/internal/skillapi/DefaultSkillCatalogTest.java`
  covers sort order, immutable descriptors, namespaces, exact lookup, and empties.
- `src/test/java/ai/loomspan/internal/security/SkillRoleEvaluatorTest.java`
  and `ExecutorDependencyResolutionTest` cover policy composition and snapshot
  registration ownership. `SharedDeclarativeAuthorizationIntegrationTest` covers
  metadata checks versus actual dispatch and application expression advice.
- `src/test/java/ai/loomspan/internal/observability/web/ConsoleRestFixtureCorpusTest.java:37`
  constructs fixtures, serializes them with the production-shaped Jackson setup,
  and compares exact bytes and the entire fixture filename set against
  `loomspan-console-fixtures/application-rest/`. The regeneration flag is
  `-Dloomspan.console.fixtures.regenerate=true`. A new committed file also needs
  inclusion in this generated corpus because the test asserts the full file set.
- Go `loomspan-console/internal/applicationclient/client_test.go:134` reads this
  shared corpus. Other Go observability/MCP contract tests consume existing
  skill and instance fixtures.
- Root Maven uses Surefire for test classes named `*Test`, including the existing
  servlet integration tests. Suitable focused invocation syntax is
  `.\mvnw.cmd test "-Dtest=ClassA,ClassB" -DfailIfNoTests=false`.
  Console instructions provide `go test ./...` and
  `go run ./internal/buildtool verify`. Required commands depend on the actual
  production and consumer changes selected in planning.

## Documentation evidence and skill-authoring impact

The repository-local `agent-skills/loomspan-docs/SKILL.md` reports
`1.0.0-beta.10-SNAPSHOT`, matching the root Maven version. It was consulted as the
documentation router after source investigation. The skill-authoring index,
`authorization.md`, and `observability-http.md` were read.

Drift classification is **aligned** for existing declarative policy composition,
unfiltered management reads, callable/executor separation, process/generation
identity, and exact version checking. The diagnostics topic enumerates the
current route set and describes existing skill detail rather than a complete
namespace invocation catalog. The requested feature adds HTTP diagnostics
knowledge an operator or author can use. Its documentation touchpoint is that
topic and the README's observability section. Existing manifest syntax,
authorization evaluation, and execution semantics are distinct current behavior.

## Historical context and related research

`ai/thoughts/framework-feature-design-lens.md` records the current surface
categories, pre-release posture, fidelity rules, and ownership of authoritative
facts. The current `ai/thoughts/` checkout has no prior research or plan artifacts
for this ticket. The ticket and sibling Cloud files are the direct context.

Sibling references read for the cross-repository contract were
`../loomspan-cloud/ai/thoughts/future/execution-engine-api.md`,
`../loomspan-cloud/ai/thoughts/future/go-backend-roadmap.md`, and
`../loomspan-cloud/ai/thoughts/tickets/PR-2.3.7-describe-the-serving-skill-catalog.md`.

## Open questions for planning

The following are implementation design details for Step 2. Existing evidence
does not require a developer decision before planning.

- The exact route, envelope/entry field names, nullable schema representation,
  and effective-policy wire representation are new contracts. Executor YAML's
  conjunctive role alternatives and Java denied/empty-role policies are relevant
  inputs. Role prefix/hierarchy and application expression advice have the
  boundaries described above.
- Entry policy projection needs an explicit owner for executor bindings,
  including foreign executor registrations, while all successful entry metadata
  remains associated with one captured target generation. Runtime admission and
  metadata inspection currently have separate purposes and lifecycle costs.
- A missing active namespace currently raises a reload exception in the manager,
  whereas Console detail misses use 404/NOT_FOUND. A successful empty generation
  has real identity and an empty list.
- The complete-read response's resource behavior and the distinction from
  paginated list truncation need specification using existing serialization and
  limit behavior.
- The production-route fixture needs deterministic identity normalization or
  deterministic test wiring because real runtime IDs are random. Current corpus
  fixtures are DTO-generated, and the ticket additionally asks for route proof.
- The implementation commit for Cloud's adoption does not exist at research
  time. The baseline above identifies the researched source. Delivery can record
  the final containing commit only after one exists.

## Metadata collection

The requested `bash ai/scripts/spec_metadata.sh` was attempted. Windows' default
Bash returned `Bash/E_ACCESSDENIED`, and Git Bash failed initializing its MSYS
object under the sandbox. Equivalent metadata was collected successfully with
PowerShell `Get-Date -Format o`, `git rev-parse HEAD`,
`git branch --show-current`, and `git remote get-url origin`. No external
research or network access was needed.
