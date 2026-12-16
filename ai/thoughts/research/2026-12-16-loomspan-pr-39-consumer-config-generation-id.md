---
date: 2026-12-16T08:14:20-08:00
researcher: GPT-6
git_commit: d510f87211e6e90f4a3cafde1e83c6387f208e64
branch: main
repository: loomspan-framework
topic: "PR 39 — captured consumer configuration generation identity"
tags: [research, codebase, executors, generations, public-api]
status: complete
last_updated: 2026-12-16
last_updated_by: GPT-6
---

# Research: Captured consumer configuration generation identity

**Date:** 2026-12-16T08:14:20-08:00  
**Researcher:** GPT-6  
**Git Commit:** d510f87211e6e90f4a3cafde1e83c6387f208e64  
**Branch:** main  
**Repository:** loomspan-framework

## Research Question

Map the existing generation capture, executor configuration selection, invocation
construction, retirement, tests, and documentation relevant to
`ai/thoughts/tickets/loomspan-pr-39-consumer-config-generation-id.md`. Identify how
the existing Decisions TypeSafe extension can be verified against the updated
Framework without modifying extension sources.

The approved route is Full 5-Step Pipeline. The ticket explicitly authorizes direct
updates to affected signatures and tests, with no compatibility shims, obsolete
signatures, or migration notes. PostgreSQL, Cloud, pools, and extension implementation
changes are outside this Framework ticket.

## Summary

The authoritative root admission snapshot already captures one immutable generation
per reachable namespace, including both the executing YAML leaf and its executor
owner. Admission resolves independent owner/consumer configuration maps from these
captured generations. The supported v1 invocation currently exposes the executor
owner's generation ID but has no consumer generation accessor.

`ExecutionCoordinator` constructs invocations from an admitted executor binding and
has the same captured snapshot available when it dispatches the leaf. Its target
generation is selected using the executing capability namespace, independently of
the entry/parent namespace. Capture and retirement already retain all selected
generations across publication/removal/recreation.

The existing real execution fixture includes `support -> billing -> infra`, consumer
rotation/omission, and retained handoffs; other fixtures cover owner removal/recreation
and retirement. The sibling Decisions module uses only supported v1 accessors and
mocks the invocation in transport unit tests. Its independently built support-triage
example exercises actual Framework-created invocations through the installed pack.

## Detailed Findings

### 1. Public invocation and internal construction

- `src/main/java/ai/loomspan/api/extensions/v1/SkillExecutorInvocation.java:17`
  declares a final supported API class, with a private constructor at line 30.
  Four map fields are recursively copied into immutable map/list containers;
  arbitrary noncontainer leaves retain identity.
- Its metadata currently consists of `skillName` and
  `executorConfigGenerationId`. Null and blank metadata are rejected, while
  valid strings retain their exact text (`:36-47`). Its public accessor at
  `:61` returns the stored owner ID. There is no consumer generation field or
  accessor today.
- `src/main/java/ai/loomspan/internal/core/ExecutorInvocations.java:20-42`
  obtains the private constructor using an exact method-handle signature and
  calls it with `invokeExact`. Both the lookup signature and invocation arguments
  are therefore coupled to the private constructor signature.
- The sole production `ExecutorInvocations.create` call is
  `src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java:191`.
  Additional direct bridge calls are test fixtures in `ApplicationApiValueTest`,
  `SkillExecutorTest`, `VersionedExecutorInvocationTest`,
  `FrameworkExecutionLifecycleTest`, `JavaInputDeclarationTest`,
  `SharedJavaDiscoveryInvocationTest`, `ExecutorDependencyResolutionTest`, and
  `SkillReloaderTest`.
- `src/test/java/ai/loomspan/api/ApplicationApiValueTest.java:232-237`
  asserts the exact public invocation method-name set. `SkillExecutorTest:88-104`
  verifies required metadata and blank rejection; `:43-46` verifies exact strings.
  `VersionedExecutorInvocationTest` verifies final/no-public-constructor shape,
  diagnostics type, and live lifecycle suppliers.

### 2. Capture and configuration binding

- `src/main/java/ai/loomspan/internal/skill/SkillAdmissionSnapshot.java:8-43`
  stores an immutable namespace-to-`SkillGeneration` map. `generation(namespace)`
  returns the captured generation or fails if the namespace was not captured.
  `entryGeneration()` specifically identifies the root entry, not every descendant.
- Its nested `ExecutorBinding` (`:10-18`) holds the registration, copied owner
  configuration, copied consumer configuration, and `generationId` for the owner.
  It currently contains no separate consumer generation ID.
- `src/main/java/ai/loomspan/internal/skill/SkillGenerationManager.java:416-455`
  captures the root's declared reachable callable graph and executor dependencies
  under the publication monitor. A namespace is selected once. Merely retaining an
  executor namespace does not traverse its unrelated callable declarations. An
  `OwnerLease` increments ownership for every selected generation.
- `SkillGenerationManager.java:460-462` validates that captured snapshot outside
  the registry monitor. `SkillDependencyValidator.java:100-124` reconstructs
  executor bindings from the retained generation objects, preserving the original
  namespace association even when the active registry has changed.
- `src/main/java/ai/loomspan/internal/skill/SkillDependencyValidator.java:174-183`
  converts generations into namespace views with each generation's ID and immutable
  namespace configuration. The candidate view used during staging has the literal
  marker `"candidate"` (`:84`); preparation-time bindings are metadata checks, not
  the invocation's serving identity.
- `SkillDependencyValidator.java:200-212` resolves an executor using the YAML
  definition's namespace, chooses its owner's registration, and selects both maps.
  The consumer map is selected from `definition.identity().namespace()`, irrespective
  of the parent. Same-namespace execution produces an empty consumer map.
- `SkillDependencyValidator.java:216-241` uses the annotation's exact dot path.
  No selector yields an empty map. Missing optional consumer keys yield an empty map;
  malformed present nodes fail. Owner selection remains required. Selection never
  merges the maps or derives identity from their contents.

### 3. Execution and diagnostic facts

- `src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java:103-108`
  obtains the target generation from the captured snapshot using the capability's
  namespace, checks capability ownership, and loads its retained YAML definition.
- `ExecutionCoordinator.java:133-194` receives that definition and the current
  execution binding. For executor YAML it obtains the admitted binding by the
  executing leaf's canonical name, resolves business input, applies its input
  transform, creates bounded diagnostics, and constructs the v1 invocation with
  `definition.config()`, binding owner/consumer maps, and binding owner ID.
- The `parentBinding` variable carries the root admission snapshot, which includes
  every reached namespace. It is not a request to use the parent's namespace as
  the leaf's identity. The root `entryGeneration()` can differ from both leaf and
  executor owner.
- `ExecutionCoordinator.java:148-152` currently adds `executorName` and
  `executorConfigGenerationId` to the mission frame. This is an existing ephemeral
  diagnostic fact, separate from the v1 invocation API. The ticket does not request
  a REST/SSE, trace, acquisition, or Console protocol addition.

### 4. Process-local IDs, publication, and retirement

- `SkillGenerationManager.java:64` allocates a manager-local random namespace;
  `:331-333` appends an increasing ordinal when constructing a generation. A
  generation ID is not a hash of configuration, credentials, or publication labels.
  Re-preparation of identical content still allocates a distinct ID.
- `SkillGenerationManager.java:375-397` atomically installs a candidate after checking
  the target base. A stale rejection precedes activation and leaves the serving
  association unchanged. Removal (`:400-412`) withdraws only the expected active
  generation and marks it superseded. Recreation constructs another generation.
- Capture retains both leaf and owner regardless of map contents. Retirement
  selection (`:495-500`) requires superseded state and zero owners; callbacks receive
  that exact state's ID. Dispatch closes the generation and invokes selected
  listeners outside the publication lock (`:503-511`), isolating listener failures.
- `SkillAdmissionSnapshotTest:44-74` checks all reachable selected generation IDs
  are withheld from retirement until the capture is released.
  `SkillAdmissionSnapshotTest:111-145` covers coherent capture racing replacement
  or removal. The ticket keeps these lifecycle mechanisms unchanged.
- Public retirement documentation additionally specifies no replay/order/retry or
  durable delivery guarantee and possible shutdown omission. Application resources
  remain owned by executors/applications.

### 5. Existing executable tests and fixtures

| Evidence | Current coverage |
| --- | --- |
| `ExecutorDependencyResolutionTest:57-86` | Independent selected maps, empty/missing/no-selector/same-namespace consumer cases, malformed selections |
| `ExecutorDependencyResolutionTest:138-180` | Captured owner settings/ID across owner replacement/removal/recreation, retirement only after lease release |
| `ExecutorGenerationExecutionTest:65-96` | Actual coordinator construction after resource-reference resolution; same-namespace owner ID |
| `ExecutorGenerationExecutionIntegrationTest:68-98` | Resolved owner/consumer/leaf settings retained across independent rotations |
| `ExecutorGenerationExecutionIntegrationTest:101-122` | Startup and republished identical selected data have different owner generations |
| `ExecutorGenerationExecutionIntegrationTest:124-184` | Public retained execution after owner replacement/removal/recreation, original owner identity/settings, retirement correlation, no-selector execution |
| `ExecutorGenerationExecutionIntegrationTest:240-289` | Secured retained handoff, captured maps and owner generations through replacement/removal/recreation |
| `ExecutorGenerationExecutionIntegrationTest:292-369` | Real `support` parent -> `billing` leaf -> `infra` executor; another consumer; same-namespace leaf; consumer-only replacement, rejected foreign config, omission, retained maps |
| `ApplicationApiValueTest:232-237` | Exact supported v1 invocation method set |
| `LoomspanPublicSurfaceArchitectureTest:39` | Invocation's explicit inclusion in the closed supported type allowlist |

Current tests assert owner IDs and consumer map values; there is no assertion for
the requested accessor, which is absent at this revision. The ticket's acceptance
requirements include consumer-only identical-settings republication, failed
publication, leaf removal/recreation with retained execution, and correlation of
the leaf's reported ID with its retirement notification.

### 6. Surface inventory and compatibility classification

| Category | Exposure and current evidence |
| --- | --- |
| Application API | `SkillExecutorInvocation` is exactly allowlisted; existing final/private-constructor semantics and public accessor set are tested. Ticket explicitly adds a String accessor and waives compatibility preservation. `SkillReloader` retirement callbacks are existing supported API and remain unchanged. |
| Supported SPI | None. Executor annotations declare application-owned methods; no supported internal bean replacement or application implementation of the invocation exists. |
| Configuration and manifest contracts | `executor:`, skill `config`, and namespace `loomspan.executor-config` retain current selection/publication semantics. Identity is independent of selector presence, empty maps, or setting equality. |
| Persisted or serialized contracts | No new persisted or portable serialized format is requested. Generation IDs remain process-local. |
| Ephemeral diagnostic formats | Existing executor mission-frame owner generation ID and general namespace execution facts; no requested format change or new protected Console consumer. |
| Internal or accidentally exposed implementation | Constructor bridge, snapshot record/binding, validator, generation manager, coordinator, Spring integration machinery. Public Java modifiers do not establish supported API or SPI. |

Public declarations/interfaces/constructors: the affected supported class is final
and Framework-created, with no public constructor/interface to implement.
Spring beans/conditionals: `LoomspanAutoConfiguration` wires the existing internal
generation manager, reloader, and execution services; the accessor does not create a
new bean contract. In-repository usage: all production invocation construction is in
the coordinator; test construction and the exact accessor allowlist are listed above.
Tests/fixtures and documentation are inventoried separately in sections 5 and 7.
There is no ticket-scoped Console REST/SSE, acquisition/problem, NDJSON or Java-to-Go
consumer contract change. There is no request to change content fidelity or journal
redaction behavior.

### 7. Documentation routing and authoring impact

The in-checkout `agent-skills/loomspan-docs/SKILL.md` was used as the documentation
router after tracing production and tests. Its version is
`1.0.0-beta.11-SNAPSHOT`, matching the Framework POM. Relevant routes are the
`java-api` index, `java-api/java-skills.md`, `java-api/skill-reload.md`,
`java-api/compatibility-and-boundaries.md`, and the `skill-authoring` index and
`skill-authoring/executor-skills.md`.

Drift classification: **aligned** for current owner identity, independent leaf map
selection, retained capture, and retirement semantics. The missing consumer accessor
is the ticket's deliberate new API, not a discrepancy with existing documentation.

Existing guidance anchors:

- `README.md:312-322` distinguishes owner, consumer and leaf maps and says the owner
  accessor remains the owner's ID.
- `README.md:482-507` summarizes the closed supported Java API and executor handoff.
- `agent-skills/loomspan-docs/references/java-api/java-skills.md`, “Reference-only
  executor declaration,” lists the exact accessors, their ownership and capture.
- `agent-skills/loomspan-docs/references/java-api/skill-reload.md`, “Executor-owned
  application resources,” correlates the existing owner ID with retirement
  callbacks and describes application ownership and delivery limitations. “Publish
  consumer executor settings” documents independent consumer publication.
- `agent-skills/loomspan-docs/references/skill-authoring/executor-skills.md`,
  “Namespace executor data,” “Dependency capture and lifecycle,” and “Evidence and
  next topics,” describe leaf namespace selection, independent rotation and IDs.
  Both topic indexes carry source-verification coverage entries for these semantics.

Authoring impact is guidance about how an executor author observes the namespace
generation and correlates its resources with retirement; YAML syntax, configuration
selection and skill execution semantics remain the same. This is why the executor
authoring topic is relevant alongside public Java guidance.

### 8. Sibling Decisions TypeSafe verification without extension changes

Read-only inspection used `../loomspan-extensions/AGENTS.md`, its root POM/README,
`extensions/decisions/pom.xml`, TypeSafe executor/transport test sources, and the
support-triage example POM/test. No sibling files were modified.

- `../loomspan-extensions/extensions/decisions/pom.xml:18` defaults
  `loomspan.version` to `1.0.0-beta.10-SNAPSHOT`; Framework is currently beta.11.
  The dependency uses `${loomspan.version}`. Verification needs an explicit CLI
  override so it actually checks the updated Framework.
- `TypeSafeExecutor.java:15-18` accepts the supported invocation and forwards it
  to its transport. Transport tests use Mockito invocation values
  (`TransportTestSupport.java:15-17`) rather than the private constructor bridge.
  Adding an accessor does not require extension source updates.
- `extensions/decisions/README.md:46-70` documents Framework install, Decisions
  install, and the separate example verify step. Pack installation runs transport,
  Spring and local HTTP tests; the separate example is a real downstream consumer,
  using normal Boot discovery and public APIs, including parent composition.
- `examples/support-triage/pom.xml:7` depends on the independently versioned
  `loomspan-decisions:0.1.0-SNAPSHOT`. It is not a module of the root aggregator.
  Its ordinary verification requires no live account, provider inference or Console.
- `TypeSafeConsumerTest.java:13-197` covers ordinary dependency discovery, native
  request/result fidelity, transformations, rejected settings, retries and evidence,
  and supported-only imports. Other example tests cover composition.

Available verification sequence from Framework root, with Java 21+ and Maven 3.9+:

```powershell
./mvnw.cmd -B -DskipTests install
mvn -B -f ../loomspan-extensions/extensions/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean install
mvn -B -f ../loomspan-extensions/extensions/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"
mvn -B -f ../loomspan-extensions/extensions/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"
mvn -B -f ../loomspan-extensions/extensions/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean verify
```

The tree checks are evidence requirements: both consumers must resolve exactly the
updated Framework beta.11 artifact. An extension's installed raw POM can still carry
its default version property; the example tree must be checked rather than inferred
from a successful pack build or CLI spelling. Any alternate resolution must be
resolved in a disposable verification harness/temporary artifact metadata, preserving
the sibling source tree. These commands are documented for the implementation and
review stages and have not been run in research. Builds write Maven/target outputs;
the sandbox may require approval for sibling/local-repository writes, or the sibling
can be copied to a disposable workspace verification directory before running them.
Record original/final sibling `git status --short` to establish no source edits.

## Architecture Documentation

The existing model separates root entry identity, executing target identity and
executor ownership. One admission snapshot captures the entire reachable graph;
immutable retained generations own settings and definitions, and an ownership lease
controls retirement. Configuration selection belongs to dependency binding, not
application input or live registry lookup. The invocation is a deliberately narrow
supported value constructed through an internal bridge.

## Historical Context (from ai/thoughts/)

- `ai/thoughts/framework-feature-design-lens.md` defines the six exact surface
  categories used above, the distinction between exposure and support, and the
  existing process-local/diagnostic policy.
- The ticket itself supplies the intentional compatibility posture and scope.
- No earlier executor/consumer generation-specific research or plan was found by
  filename/topic searches. Current executable source and focused tests are primary.

## Related Research

No directly related prior research artifact was identified.

## Metadata and Investigation Limits

`bash ai/scripts/spec_metadata.sh` was attempted but the default WSL bash returned
`Bash/E_ACCESSDENIED`. Explicit Git Bash also failed before execution with an MSYS
`NtCreateDirectoryObject` access error. Equivalent date/time, branch, commit and
repository metadata were collected using PowerShell and Git; no placeholders are
used. Tests/builds are deferred to implementation/review; this step changed only
this research artifact. Initial status contained only the untracked ticket.

## Open Questions

No developer decision remains. Planning must choose the internal propagation shape
using the existing captured leaf generation: it is available directly from the
snapshot and can also be carried explicitly in an admitted executor binding. Both
locations are internal; the supported contract is the leaf's captured generation,
independent of parent, selector and map content. Verification must establish that
the separate downstream example resolves the updated Framework artifact.
