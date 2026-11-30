# Generation-scoped namespace catalog testing plan

## Change Summary

Add an authenticated, complete namespace invocation catalog at `GET /_loomspan/observability/v1/namespaces/{namespace}/catalog`. The response combines one serving generation's identity, descriptions, schema strings and declarative policy clauses with the existing process identity. This is Step 3 of the approved Full 5-Step Pipeline, continuing the implementation planning context.

Controlling artifacts are the PR 38 ticket, `ai/thoughts/research/2026-11-30-PR-38-generation-scoped-namespace-catalog.md`, and `ai/thoughts/plans/2026-11-30-PR-38-generation-scoped-namespace-catalog.md`. The developer requires `consoleCompatibilityVersion` to stay `1.0.0-beta.10-SNAPSHOT`, permits in-scope breaking changes, confirms no deployments, and requests no compatibility shims.

## Impacted Areas

- `SkillGenerationManager`, its new immutable catalog projection, fixed executor policy resolution and captured generation metadata.
- `ObservabilityRuntime`, route registrar, API paths, controller and DTO serialization.
- New `NamespaceCatalogIntegrationTest` under `src/test/java/ai/loomspan/internal/observability/web/` and focused manager/catalog tests.
- `ConsoleRestFixtureCorpusTest` and `loomspan-console-fixtures/application-rest/namespace-catalog.json`.
- HTTP diagnostics guidance, its coverage row, root README and corpus README.
- Existing Go `applicationclient` exact-release and shared-fixture tests.

## Risk Assessment

The main risks are mixing A's generation ID with B's schemas or policies, flattening the YAML/executor conjunction into role alternatives, caller-filtering a shared management catalog, losing exact schema or role content, omitting nullable fields, and treating an active empty generation as missing. Fixture-only construction could also agree with a DTO while the production route behaves differently.

Java executor registrations are fixed once per manager, including their declarative policies. Tests must establish the projection uses that production authority and exact local/foreign reference resolution. Namespace availability/visibility and argument-dependent advice remain invocation checks. Catalog inspection must perform no invocation or graph admission.

The supported Java API receives no signature change and the closed surface architecture test remains mandatory. No supported SPI is added. Manifest/configuration syntax and existing Console response shapes retain current behavior. The new serialized contract is additive, with the existing exact release marker. Internal constructor callers move atomically. No historical or dual wire behavior is introduced.

## Existing Test Coverage

- `SkillGenerationManagerTest#namespaceSnapshotRetainsOneGenerationDuringPublication` supplies a latch-based publication overlap pattern.
- `DefaultSkillCatalogTest` covers sorted immutable schema descriptors, namespaces and empty catalogs.
- `SkillRoleEvaluatorTest` and `SharedDeclarativeAuthorizationIntegrationTest` establish role alternatives, conjunction, deny behavior, actual application advice and trusted caller boundaries.
- `ExecutorDependencyResolutionTest#retainedSnapshotsSelectTheirOwnExecutorPolicy` establishes immutable captured registration policy for invocations.
- `NamespacePublicationObservationIntegrationTest` starts actual servlet engines, prepares and publishes through `SkillReloader`, and verifies serving/staged, empty, label, removal and restart facts.
- `ObservabilityRestIntegrationTest` and `ObservabilityHostSecurityIntegrationTest` exercise real adapter authentication and response conventions.
- `ConsoleRestFixtureCorpusTest` compares the exact file inventory and serialized corpus bytes.
- Go `applicationclient` tests reject missing/unequal release strings and consume shared current-version fixtures.

## Bug Reproduction / Failing Test First

Add the smallest real-route test in `NamespaceCatalogIntegrationTest`. Start the existing auto-configured test servlet application, publish a namespace with one role-restricted model manifest, and GET its catalog using the configured Console key. Assert HTTP 200 and target namespace/generation identity plus that entry's schema and policy. Before implementation the reserved-root fallback rejects the unknown route, so the expected-200 assertion fails. Run and record this red test before production edits, then extend the same suite for the remaining contract. Use existing fake/model-free preparation support so no provider request is required.

## Tests to Add/Update

### 1. Complete immutable projection and effective policies

- Type is unit, located in `SkillGenerationManagerTest` or a focused `NamespaceInvocationCatalogTest` next to the selected implementation owner.
- Build real capability metadata for unannotated/PermitAll Java, DenyAll Java, role-restricted Java, explicitly empty Java roles, model YAML roles, and executor YAML. Seed the scanner with immutable local and foreign executor registrations.
- Assert exact sorted callable names, descriptions, input/output JSON text, exact role strings and order, and explicit distinction between unrestricted and empty `ROLES`. Each non-executor has one clause. Executor YAML has the capability clause followed by executor policy. Cover `(SALES OR SUPPORT) AND DATABASE_WRITE`, unrestricted plus restricted, denied constituent, and local and qualified executor references.
- Include reference-only executors and a second namespace with an equal local callable name. Assert that reference-only registrations have no entry and only target namespace callables appear.
- Assert copied lists are immutable and a completed projection retains A after publication/retirement. Exact publication label cases include null, empty, whitespace and non-ASCII text.
- Use mocks only for scanner/runtime infrastructure where the existing manager helper requires them. Keep policy values and generation objects real.
- Affected surfaces are internal implementation and current diagnostic metadata. Expected compatibility is present-revision coherence.

### 2. One captured generation through publication

- Type is unit, located in `SkillGenerationManagerTest`.
- Reuse the existing bounded latch pattern to pause metadata extraction after A was selected. Concurrently publish B with a different description, input schema, output schema, role policy, publication label and generation ID. Release extraction and assert each completed projection equals A or B in every field. Ensure both versions are observed through a pre-read and post-read.
- If projection occurs outside the publication monitor, B may complete while A is paused. The retained A metadata must still be readable after retirement. Never rely on sleeps or a probabilistic reader loop as the only cutover evidence.
- Mocks may provide a blocking catalog accessor, but target generation and policies should represent the same coherent generation. Executors retain manager-fixed Java policy while YAML policy changes across target generations.
- Affected surfaces are internal lifecycle/concurrency and diagnostic identity. Expected compatibility is one complete captured target snapshot.

### 3. Authenticated complete production-route read

- Type is servlet integration, located in `NamespaceCatalogIntegrationTest`.
- Use real Spring auto-configuration, API-key filter, route registration and reload facade. Register Java declarations with working JSR-250 enforcement as required by their annotations. Publish model and executor YAML, including role-restricted/denied entries and a foreign executor in a Public namespace.
- Assert the exact envelope field set, complete entry field set and policy clause shape. Compare `instanceId` with `/instance` and `X-loomspan-Instance-Id`, and generation/publication with the public reload snapshot. Assert `Cache-Control: no-store`, JSON content type and HTTP 200.
- Request with only the Console key and assert that restricted entries remain present. Assert a second namespace's callables are excluded and Private target metadata is available to the authenticated operator. Business/executor methods and any model client must remain unused.
- Include more than the default page size of 1,000 small entries in a focused projection or route test so completeness is established beyond the existing list default. Assert no pagination fields and no dropped entry. A single reused compact manifest builder can create this set.
- Missing, wrong and duplicate keys receive existing HTTP 401 semantics. Unknown query keys and `pageSize`/`cursor` receive HTTP 400. A malformed namespace receives HTTP 400, and unsupported methods retain existing filter behavior.
- Mocks are limited to the existing provider fixture. Authentication, handlers and metadata lifecycle remain real.
- Affected surfaces are the serialized endpoint and operator access boundary. Expected compatibility is current authenticated Console semantics.

### 4. Serving versus staged, cutover and restart

- Type is servlet integration in `NamespaceCatalogIntegrationTest`.
- Publish A, prepare B with changed schemas and YAML policy, then read and assert every A field while B is staged. Publish B and assert every B field. Run a bounded publisher/reader overlap and validate each response against a complete known-generation tuple. The deterministic unit overlap supplies race proof and the route overlap verifies wiring.
- Close the first engine, start a new one using the same product release and same publication label, reinstall the namespace and assert new process and generation IDs with the same label and content. Compare each catalog to that engine's instance and reload snapshots.
- Include active zero-entry generation with real ID and HTTP 200. Unknown and removed namespace receive HTTP 404 `NOT_FOUND`. Empty and null publication labels remain distinguishable.
- Use real engines and no business execution. Affected surfaces are lifecycle and serialized identity. Expected compatibility is truthful current-serving metadata.

### 5. Shared fixture verified through the route

- Type is fixture corpus plus servlet integration.
- Add `application-rest/namespace-catalog.json` to `ConsoleRestFixtureCorpusTest` using the exact DTO shape and deterministic UUID/generation values. Include representative single-policy and composed-policy entries and nullable output/publication coverage in the suite.
- Obtain the equivalent response via the production route. Assert its real process and generation identities first. Normalize only those two nondeterministic IDs to the fixture's documented values, then compare the entire parsed JSON to the committed fixture. Preserve all schema, role and description values during comparison.
- Regenerate through the existing Java flag, run without regeneration, and inspect diffs to ensure existing corpus bytes remain stable. The full fixture filename-set assertion must pass.
- Affected surface is same-version serialized contract. Expected compatibility is agreement among writer, real route and current committed corpus.

### 6. Existing contracts and exact compatibility marker

- Run existing observability REST, host-security, namespace-publication and route-collision tests to catch registrar, runtime constructor and filter regressions. Existing constructor test fixtures must be updated atomically for the internal function dependency.
- Run existing public catalog, role evaluator, executor dependency resolution and `LoomspanPublicSurfaceArchitectureTest` checks. Keep new types internal and expose no new application extension seam.
- Run Go `applicationclient` tests for existing response fixtures and exact release rejection. Inspect `pom.xml`, filtered release properties and Go build/release version sources for any ticket diff. The required observed version remains `1.0.0-beta.10-SNAPSHOT`.
- Existing trace/journal code paths are unaffected. New broad trace fixtures or tests are unnecessary unless implementation introduces an actual trace dependency.

## Documentation Claims and Evidence

Existing authorization and HTTP guidance is **aligned** with source. Updated HTTP guidance must map to these executable claims.

| Claim | Evidence |
| --- | --- |
| Complete sorted namespace catalog with schema text | Projection test and production-route suite |
| Process and serving generation identity, staging/cutover/restart | Deterministic manager overlap and real servlet lifecycle tests |
| Complete restricted metadata under Console credentials | Route integration, key rejection and existing host-security suite |
| OR within a clause and AND across executor clauses | Projection cases and existing evaluator/invocation authorization tests |
| Empty active and missing namespaces differ | Real route 200/404 assertions |
| Current Java writer and route share the fixture | Corpus byte comparison and normalized real-route comparison |
| Exact release marker remains coherent | Source diff inspection, existing Java version assertion and Go applicationclient tests |

Update only the relevant Observability HTTP coverage row and topic, root observability guidance and fixture README. Keep runtime role/hierarchy/advice qualifications explicit and route readers to authorization guidance.

## How to Run

Run from the repository root in PowerShell. Quote comma-separated Maven test selections as a single argument.

1. Red-first route test after adding the test and before production edits.

   `.\mvnw.cmd test "-Dtest=NamespaceCatalogIntegrationTest#returnsCompleteCatalogForServingNamespace" -DfailIfNoTests=false`

2. Focused metadata, route, security and architecture verification after implementation. Adjust the new test class name only if implementation uses an equally focused owner and record the exact executed command.

   `.\mvnw.cmd test "-Dtest=NamespaceCatalogIntegrationTest,SkillGenerationManagerTest,DefaultSkillCatalogTest,SkillRoleEvaluatorTest,ExecutorDependencyResolutionTest,ObservabilityRestIntegrationTest,ObservabilityHostSecurityIntegrationTest,NamespacePublicationObservationIntegrationTest,ObservabilityRouteCollisionDetectorTest,ObservabilityCollisionIntegrationTest,LoomspanPublicSurfaceArchitectureTest,ConsoleRestFixtureCorpusTest" -DfailIfNoTests=false`

3. Regenerate the REST corpus once after the new fixture is registered, then rerun with regeneration disabled to establish exact committed bytes.

   `.\mvnw.cmd test "-Dtest=ConsoleRestFixtureCorpusTest" "-Dloomspan.console.fixtures.regenerate=true" -DfailIfNoTests=false`

   `.\mvnw.cmd test "-Dtest=ConsoleRestFixtureCorpusTest" -DfailIfNoTests=false`

4. Run existing Go client contract checks from `loomspan-console`.

   `go test ./internal/applicationclient`

5. Inspect `git diff --check`, production and fixture diff summaries, and release source diffs. No version bump is part of this ticket. If broader Go, browser, or build wiring changes become necessary, run the affected repository-standard suites, including `go test ./...` and `go run ./internal/buildtool verify` for substantive Console changes. Broaden Java testing when failures or additional touched production paths justify it.

No live provider, mTLS deployment, external Cloud runtime or browser is required to prove the Framework-owned endpoint. Existing servlet setup validates the API-key boundary. Full Cloud deployment transport and consumer adoption belong to the Cloud follow-up.

## Acceptance Mapping and Exit Criteria

| Ticket criterion | Required evidence |
| --- | --- |
| Complete authorized namespace read, matching instance, restricted policies, namespace isolation and missing-key rejection | Tests 1 and 3 |
| A serving/B staged, consistent cutover and restart identity | Tests 2 and 4 |
| Active empty versus unknown | Tests 1 and 4 |
| Route-backed shared fixture and Cloud contract handoff | Test 5, documentation and truthful revision status in ticket execution notes |

- [x] The first production-route assertion fails on the missing endpoint and passes after implementation.
- [x] Focused new and existing tests pass with recorded commands and results.
- [x] Deterministic cutover verifies a complete captured generation, and real routes agree.
- [x] Composed and denied policies remain present and exact, with schema/description fidelity.
- [x] Corpus matches committed bytes and the real route, with ID normalization limited to the two documented random identities.
- [x] Existing Go client exact-version tests pass and compatibility version sources have no ticket changes.
- [x] The public surface architecture check passes and the new model/wiring remain internal.
- [x] Updated authoring guidance is supported by the mapped tests and contains current behavior.
- [x] Cloud handoff identifies route, wire format, fixture and actual revision status. Record a full containing commit hash when one exists. Do not misidentify the researched baseline as a feature-containing commit.
- [ ] Fresh Step 5 independently verifies the completed implementation. Step 4 acceptance results are recorded in the implementation plan.

Optional developer checks are none. All Framework-owned correctness requirements have executable evidence. The implementation commit pin is a delivery fact that must be reported accurately according to checkout state.


## Step 4 execution notes

The implementation plan records actual commands, the 109-test focused pass, fixture and Go results, compatibility-source checks and acceptance mapping. Complete policy/form coverage is concentrated in the real-route suite, with deterministic capture and immutability isolated in the manager unit test. The first red attempt stopped at stale compiled classes. After recompilation, an absent-route mutation produced the expected HTTP 404 failure and its registration was restored exactly. Thus the regression check is proven with a changed chronology from the planned initial red run. Dotted Maven properties need quotes in PowerShell. Mock-based suites in this Windows sandbox used the already-cached Byte Buddy agent through the command-line `argLine` recorded in the implementation plan.
