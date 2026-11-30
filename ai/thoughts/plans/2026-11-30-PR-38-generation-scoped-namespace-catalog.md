# Generation-scoped namespace catalog implementation plan

## Overview

Implement a complete authenticated invocation catalog for one serving namespace. Cloud can compare its process and generation identity with a fresh instance observation before serving documentation. This is Steps 2 and 3 of the approved Full 5-Step Pipeline.

The developer requires the existing Java–Go `consoleCompatibilityVersion` to remain `1.0.0-beta.10-SNAPSHOT`. Framework has no production deployments. In-scope breaking changes are authorized and compatibility shims must not be introduced.

## Current State Analysis

`SkillGenerationManager.active` selects an immutable generation under the publication monitor. `SkillGeneration` owns capability metadata and a sorted public catalog containing descriptions and schema strings. The public catalog omits entry policies. The Console adapter exposes an instance snapshot and separate paginated skill list/detail operations. Its runtime UUID supplies the instance body and authenticated response header.

Effective Java and model-YAML entry policies come from `CapabilityMetadata.accessPolicy`. Executor YAML combines that policy with the selected executor registration policy. Java registrations are scanned once into `SkillGenerationManager.fixedExecutors` and reused for all prepared generations throughout that manager's lifetime. The new metadata projection can use that immutable authority without admitting an invocation, retaining runtimes, traversing child graphs, or consulting a later foreign active generation.

### Key discoveries

- `src/main/java/ai/loomspan/internal/skill/SkillGenerationManager.java:121` owns active selection and publication synchronization.
- `SkillGenerationManager.java:255` constructs target capability metadata from validated documents and fixed Java declarations. `diagnosticSource` already reads checked executor bindings.
- `SkillGenerationManager.java:487` initializes the immutable Java capabilities and executor registrations once.
- `src/main/java/ai/loomspan/internal/security/SkillRoleEvaluator.java:35` combines capability and executor policies with AND. Roles within one policy are alternatives.
- `src/main/java/ai/loomspan/internal/observability/web/ObservabilityRouteRegistrar.java:127` owns process identity and manager-to-observability wiring.
- `src/main/java/ai/loomspan/internal/observability/web/BoundedJsonPageWriter.java:84` supplies complete-object serialization. The 16 MiB limit applies to its paginated writer.
- `src/test/java/ai/loomspan/internal/observability/web/ConsoleRestFixtureCorpusTest.java:37` owns the exact generated fixture inventory.
- `pom.xml:9` and `src/main/resources-filtered/META-INF/loomspan-release.properties:1` establish the compatibility source. Go checks exact equality in `loomspan-console/internal/applicationclient/client.go:200`.

## Desired End State

Register `GET /_loomspan/observability/v1/namespaces/{namespace}/catalog` on the existing Console adapter. The request accepts no query parameters and uses the existing Console API-key filter and `SKILL_READ` operator check. Full Cloud's mTLS remains a deployment transport boundary.

Successful JSON has these required fields in deterministic order.

| Field | Meaning |
| --- | --- |
| `namespace` | Exact requested namespace |
| `instanceId` | Same process UUID as the instance snapshot and response header |
| `generationId` | Captured active target generation ID |
| `publicationVersion` | Exact supplied string, including empty strings, or explicit JSON null |
| `entries` | Complete array sorted by qualified `name` |

Each entry has `name` (exact `namespace:local-name`), `description`, `inputSchema`, `outputSchema`, and `accessPolicy`. Schema fields use the existing JSON-text string representation. `outputSchema` is explicit JSON null when unavailable. Preserve description, schema and role content exactly.

`accessPolicy` contains `allOf`, a nonempty ordered array of clauses. Each clause has `kind` and `roles`. Kind is `UNRESTRICTED`, `DENIED`, or `ROLES`, and roles is always an array. Java and model YAML entries have their single capability-policy clause. Executor YAML has its capability clause followed by its executor-registration clause. Every clause must pass, and roles within a `ROLES` clause are OR alternatives. Retain an explicitly empty Java `ROLES` policy as `ROLES` with an empty array. Annotation provenance is irrelevant to the effective predicate and stays internal.

For example, an executor leaf can report this policy.

```json
{"allOf":[{"kind":"ROLES","roles":["SALES","SUPPORT"]},{"kind":"ROLES","roles":["DATABASE_WRITE"]}]}
```

This is declarative entry metadata. Host role prefix/hierarchy, trusted caller authentication, dependency availability and namespace visibility, and argument-dependent application advice retain their invocation responsibilities. The endpoint returns the same complete catalog to all authenticated Console operators, including restricted and denied entries and entries in Private namespaces. Reference-only executor registrations have no callable entry.

An active empty generation returns HTTP 200 with its real identity and `entries: []`. A valid namespace with no active generation returns the existing HTTP 404 `NOT_FOUND` problem. Malformed namespace input returns HTTP 400 `INVALID_REQUEST`. Missing or invalid Console credentials return the existing HTTP 401 problem before catalog access. Successful authenticated responses retain `Cache-Control: no-store` and `X-loomspan-Instance-Id`.

Use complete-object serialization. No page-size, cursor, partial response, or truncation semantics are added. This follows the existing object-response convention and preserves the ticket's complete-read guarantee.

## Scope

Framework owns the route, metadata projection, protocol fixtures and delivery evidence. Cloud PR 2.3.7 owns the Go consumer, cache freshness, documentation endpoints, MCP and browser adoption. Existing Java API signatures, manifest syntax, invocation authorization, instance and skill-list/detail response shapes, and release version sources remain outside this implementation's required edits.

## Skill-Authoring Documentation Impact

**Impact — Affected.** Authors and operators gain a complete invocation-contract diagnostic read, with explicit declarative policy composition and serving-generation identity.

- Update `agent-skills/loomspan-docs/references/skill-authoring/observability-http.md` with the route, complete envelope, schema strings, clauses, empty/missing distinction, identity, authentication and policy limitations.
- Update the Observability HTTP diagnostics coverage row in `agent-skills/loomspan-docs/references/skill-authoring/README.md` with focused test anchors because this topic's coverage expands.
- Update root `README.md` observability route guidance and `loomspan-console-fixtures/README.md` corpus descriptions.
- Keep the knowledge base version aligned with Maven `1.0.0-beta.10-SNAPSHOT`. Existing authorization and HTTP guidance is classified **aligned** against production source and tests. Add the new contract once its focused tests establish it.
- Support claims with `NamespaceCatalogIntegrationTest`, manager projection tests, the route-backed shared fixture, and existing authentication and policy tests. Use focused self-contained HTTP guidance and link to `authorization.md` for role prefix/hierarchy and actual invocation advice. Product guidance describes current behavior. Work tracking and commit handoff belong in the ticket.

## Contract and Compatibility Impact

| Surface | Impact and supporting evidence | Planned compatibility treatment |
| --- | --- | --- |
| Application API | Existing `SkillCatalog`, `SkillDescriptor` and reload facade are allowlisted. The endpoint needs internal metadata only. | Retain signatures and keep the supported API allowlist closed. |
| Supported SPI | Repository instructions expose no supported Java SPI or bean-replacement contract. | Add none. |
| Configuration and manifest contracts | Existing adapter enablement/key, YAML roles and Java policy resolution supply metadata. | Keep accepted syntax and evaluation semantics. |
| Persisted or serialized contracts | Add the namespace catalog REST response consumed by future Cloud integration. Existing same-version Console payloads retain their current shapes. | Add current Java writer, deterministic corpus, route verification and precise documentation together. |
| Ephemeral diagnostic formats | Add one current-process metadata read. Canonical traces, journals and SSE are unaffected. | Preserve full content and existing explicit access controls. |
| Internal or accidentally exposed implementation | Extend generation-manager projection, observability runtime wiring, DTOs, controller and route registrar. | Update affected constructors and callers atomically. |

- Supported-contract evidence comes from `AGENTS.md`, `LoomspanPublicSurfaceArchitectureTest`, public catalog documentation, existing Console consumers, and the ticket's new endpoint requirement.
- Public-surface delta is zero. New records live under `ai.loomspan.internal`. Keep internal type references out of supported API signatures.
- **Shim decision — No shim.** The developer expressly requests this, and internal wiring can change atomically.
- **Java-to-Go boundary coordination — Required for the new wire contract and corpus.** The Framework route, fixture, documentation and Java route proof ship together. Existing Go exact-release and fixture tests verify current consumers. No Go catalog client is required in this repository because Cloud owns adoption and existing clients never call the new route.
- **Compatibility marker decision — Keep `consoleCompatibilityVersion` at `1.0.0-beta.10-SNAPSHOT`.** The developer explicitly requires it. This additive route does not change any payload parsed by existing consumers. Keep Maven, filtered release properties, Go packaging derivation and exact release rejection coherent.
- Execution notes align with the developer's explicit lifecycle and compatibility decisions. No additional intentional wire or supported Java breaks are necessary.

## Implementation Approach

Use a small internal immutable namespace invocation catalog model near `internal.runtime.observation.catalog`, with nested entry and clause records if that keeps ownership local. It carries only immutable strings, enum/string policy kind, and copied lists. Transport DTOs add the observability runtime's instance ID to this metadata projection.

The generation manager exposes a namespace-specific optional lookup. Validate the namespace, select one active generation under `generationMonitor`, and project outside the monitor from that retained immutable object. An absent selection is distinct from a projection with no entries. Reuse `SkillGeneration.skillCatalog` descriptors and exact capability metadata for policy. Resolve executor references with `SkillIdentity.resolve` and use the manager's immutable fixed registration index for both local and foreign executor policy. Build an exact per-read lookup from `fixedExecutors` if needed rather than adding a second mutable registry. Document the invariant that the production manager installs those same registrations in every generation. Missing required fixed registration is an internal invariant failure, never a synthesized unrestricted policy.

Projection must avoid later `active(namespace)` reads. Retired generation closure releases runtime resources and leaves these immutable metadata objects readable. Read paths create no invocation, provider call, execution lease, generation resource, or business-method call.

Extending existing `SkillCatalog` with policy was considered but would grow supported application API for a Console requirement. Reusing per-entry execution admission was considered but would tie management metadata to reachable graph validation and execution ownership. An immutable metadata projection uses the current authoritative owners with fewer lifecycle dependencies.

## Phase 1 — Metadata projection

1. Add the immutable internal catalog, entry and policy clause representations.
2. Add the manager namespace lookup and complete sorted projection described above.
3. Add focused tests for kinds, roles, conjunction, namespace ownership, output-schema null, unknown/empty namespaces, exact publication labels and generation capture across cutover. Construct fixed registrations through the existing scanner test fixture so tests reflect the manager-lifetime production invariant.

Automated success requires focused manager/catalog tests and the existing policy and catalog tests to pass. Retained projections must keep A's metadata after B publishes and A retires.

## Phase 2 — Console route

1. Add `NAMESPACE_CATALOG` path constant and register its GET handler through `ObservabilityRouteRegistrar`.
2. Supply the manager lookup through `ObservabilityRuntime` as an internal function and update its construction sites atomically. Reuse the operator access service.
3. Add transport records or mapper methods for the exact envelope, entry and policy shape. Explicitly serialize nullable publication/output fields.
4. Implement the controller method with no-query validation, namespace validation, one catalog lookup, existing 404 problem and complete-object serialization.
5. Add production-route integration coverage using the existing auto-configured servlet engine and reload facade. Exercise all callable forms and policy composition, headers/authentication, A serving/B staged, concurrent cutover, same-version restart, and empty/unknown namespaces.

Automated success requires the route integration tests and existing observability regression/security tests to pass, with all accepted responses internally consistent.

## Phase 3 — Corpus, guidance and Cloud handoff

1. Extend `ConsoleRestFixtureCorpusTest` inventory with `application-rest/namespace-catalog.json` using deterministic instance and generation IDs and representative callable metadata/policies.
2. Compare a real production-route response for the same semantic fixture to that committed JSON, normalizing only the runtime-generated instance and generation IDs. Assert the original runtime values against instance and reload snapshots before normalization. Reuse the generated fixture values or a small test helper so fixture and route setup agree without creating a parallel contract.
3. Regenerate the REST corpus with the existing flag, then verify byte-for-byte idempotence with the flag disabled. Existing fixtures should retain their bytes.
4. Update the exact documentation files listed above. Record route, field semantics, fixture path, tests and actual source revision status in the ticket's execution notes for Cloud.
5. Recheck version-source diffs and exact-release Go tests. Keep release source files unchanged.

The source revision handoff must be truthful. The researched baseline is `14a123be47379acba90d1fd2b401877f2d8609a3`. That commit lacks this feature. Until a containing implementation commit exists, record the implementation as uncommitted and identify the Cloud pin as pending. Once a containing commit exists, record its full hash as Cloud's adoption pin. Do not label the baseline as the implementation commit. This plan authorizes no commit, push or PR operation by a planning agent.

## Testing Strategy

The dedicated testing plan specifies red-first route evidence, metadata and policy cases, deterministic cutover, real servlet integration, fixture identity normalization, current Go consumer regression and architecture verification. The complete acceptance matrix must be recorded in Step 4 results and independently verified in Step 5.

## Performance Considerations

Capture a single generation under the existing lock and serialize outside it. Projection is linear in the target entry count plus a fixed executor lookup and sort, with immutable schema strings retained by reference. Complete-object serialization buffers the response in memory, matching the existing non-page convention. No persistent cache or separate freshness state is introduced.

## Migration Notes

Framework has no deployments. This additive endpoint requires no data migration. Cloud adopts the containing implementation revision and shared fixture during its own follow-up.

## References

- Ticket `ai/thoughts/tickets/loomspan-pr-38-generation-scoped-namespace-catalog.md`.
- Research `ai/thoughts/research/2026-11-30-PR-38-generation-scoped-namespace-catalog.md`.
- Testing plan `ai/thoughts/plans/2026-11-30-PR-38-generation-scoped-namespace-catalog-testing.md`.
- Design lens `ai/thoughts/framework-feature-design-lens.md` and documentation evidence protocol `ai/commands/shared/loomspan-docs-protocol.md`.

Planning checklist completed — source and policy inventory, surface classification, endpoint and policy decisions, documentation impact, phases and executable verification design.

## Implementation progress

- [x] Phase 1 metadata projection and deterministic retained-generation verification.
- [x] Phase 2 authenticated Console route, atomic constructor updates and production-route coverage.
- [x] Phase 3 deterministic corpus, route comparison, HTTP guidance and truthful Cloud handoff.

## Step 4 verification results

The metadata model and route follow the planned wire contract. Complete policy/form cases run through the real servlet route and Java discovery, while the manager unit test isolates deterministic publication overlap and immutable retained data. This allocation exercises production policy resolution alongside the actual endpoint. Documentation and executable behavior are classified **aligned** for the completed route and policy claims.

The full focused suite passed 109 tests with zero failures or errors. It includes `NamespaceCatalogIntegrationTest`, `SkillGenerationManagerTest`, `DefaultSkillCatalogTest`, `SkillRoleEvaluatorTest`, `ExecutorDependencyResolutionTest`, `ObservabilityRestIntegrationTest`, `ObservabilityHostSecurityIntegrationTest`, `NamespacePublicationObservationIntegrationTest`, `ObservabilityRouteCollisionDetectorTest`, `ObservabilityCollisionIntegrationTest`, `LoomspanPublicSurfaceArchitectureTest`, `ConsoleRestFixtureCorpusTest`, `ObservabilityRuntimeTest`, `ObservabilityActivationCoordinatorTest` and `ObservabilityApiKeyFilterTest`.

The suite ran from the repository root with the following command.

```powershell
.\mvnw.cmd test '-Dtest=NamespaceCatalogIntegrationTest,SkillGenerationManagerTest,DefaultSkillCatalogTest,SkillRoleEvaluatorTest,ExecutorDependencyResolutionTest,ObservabilityRestIntegrationTest,ObservabilityHostSecurityIntegrationTest,NamespacePublicationObservationIntegrationTest,ObservabilityRouteCollisionDetectorTest,ObservabilityCollisionIntegrationTest,LoomspanPublicSurfaceArchitectureTest,ConsoleRestFixtureCorpusTest,ObservabilityRuntimeTest,ObservabilityActivationCoordinatorTest,ObservabilityApiKeyFilterTest' '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/net/bytebuddy/byte-buddy-agent/1.18.17/byte-buddy-agent-1.18.17.jar' -DfailIfNoTests=false
```

The Windows sandbox denied Mockito's dynamic attachment pipe in the first focused attempt. Loading the existing Byte Buddy agent at JVM startup resolved that environment issue. The public-surface test initially caught a missing internal-type classification reason, which was added to its technically-public-internal allowlist. The supported application API allowlist has no changes. No repository build configuration changed.

The first red-first command failed during test compilation against stale `target/classes`, before reaching its assertion. A normal production recompilation resolved those stale classes. A later temporary mutation removed only the new route registration, and the expected-200 route assertion failed with HTTP 404 `NOT_FOUND`. The mutation used a `try/finally` that restored the exact original registrar bytes. This establishes the regression check, with a different chronology from the planned pre-implementation red run.

The REST fixture regeneration passed using `.\mvnw.cmd test '-Dtest=ConsoleRestFixtureCorpusTest' '-Dloomspan.console.fixtures.regenerate=true' -DfailIfNoTests=false`. The initial unquoted dotted property was split by PowerShell and rejected by Maven, so the successful command quotes it. The subsequent focused suite verified committed corpus bytes with regeneration disabled. Existing fixture files have no diff, and `application-rest/namespace-catalog.json` is the sole new fixture.

`go test ./internal/applicationclient` passed from `loomspan-console`. The instance route reports `1.0.0-beta.10-SNAPSHOT`. `git diff --exit-code -- pom.xml src/main/resources-filtered/META-INF/loomspan-release.properties loomspan-console/internal/release loomspan-console/internal/applicationclient` passed. The implementation adds no compatibility shims or extension beans. `git diff --check` passed.

| Acceptance criterion | Executable evidence |
| --- | --- |
| Complete authenticated read, matching JVM, restricted policies, namespace isolation and rejected credentials | `NamespaceCatalogIntegrationTest#returnsCompleteCatalogForServingNamespace`, `#authenticatesAndValidatesRequests`, `#returnsEveryEntryBeyondTheExistingListPageSize` and existing host-security tests |
| A serving/B staged, coherent cutover, same-version restart | `NamespaceCatalogIntegrationTest#readsServingGenerationThroughStagingCutoverAndRestart` and `SkillGenerationManagerTest#invocationCatalogRetainsCapturedMetadataAfterRetirement` |
| Empty active versus unknown namespace | `NamespaceCatalogIntegrationTest#distinguishesActiveEmptyMissingAndRemovedNamespacesAndExactLabels` and `#authenticatesAndValidatesRequests` |
| Production-route-backed shared fixture and Cloud handoff | `NamespaceCatalogIntegrationTest#productionRouteMatchesSharedFixture`, `ConsoleRestFixtureCorpusTest` and the ticket execution notes with route, wire format, fixture path and current revision status |

Cloud's full implementation commit pin remains pending because the implementation is uncommitted. Baseline `14a123be47379acba90d1fd2b401877f2d8609a3` lacks this endpoint. Optional developer checks are none. The fresh independent Step 5 review remains the pipeline's completion gate.


The final check after restoring route registration passed all 39 tests with zero failures or errors using the following command.

```powershell
.\mvnw.cmd test '-Dtest=NamespaceCatalogIntegrationTest,SkillGenerationManagerTest,LoomspanPublicSurfaceArchitectureTest,ConsoleRestFixtureCorpusTest' '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/net/bytebuddy/byte-buddy-agent/1.18.17/byte-buddy-agent-1.18.17.jar' -DfailIfNoTests=false
```

The temporary absent-registration mutation ran `.\mvnw.cmd test '-Dtest=NamespaceCatalogIntegrationTest#returnsCompleteCatalogForServingNamespace' '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/net/bytebuddy/byte-buddy-agent/1.18.17/byte-buddy-agent-1.18.17.jar' -DfailIfNoTests=false` and failed exactly at expected HTTP 200 versus actual HTTP 404 `NOT_FOUND`. After the final passing run, `git diff --check` and the compatibility-source `git diff --exit-code` command above both passed again. No Framework-owned implementation or verification check remains unresolved.
