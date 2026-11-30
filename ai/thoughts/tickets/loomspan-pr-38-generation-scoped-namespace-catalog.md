# PR 38 — Read a complete namespace catalog from one serving generation

## Outcome

The Full Cloud Console proxy can retrieve authoritative invocation metadata for one application's namespace in a single authenticated engine read. The response identifies the JVM and serving generation that supplied the metadata, so Cloud can compare it with a fresh instance observation before serving documentation.

## Requirements

- Expose a namespace-scoped read on the existing Framework Console observability surface. Apply the same Console authentication as the instance snapshot. The Full Cloud deployment uses mTLS and the existing Console API key.
- Capture one active generation. Return its namespace, generationId and publicationVersion together with the same instanceId reported by that JVM's instance snapshot. Include every published invocation entry point in that namespace, with its name, description, input schema, output schema when available, and effective entry-point access policy. Cloud serves this catalog across callers with different skill roles.
- A concurrent publish or same-version restart can change which generation a request sees. All entries, policies and generation metadata in a successful response must describe the same captured generation. A request for a namespace with no active generation must be distinguishable from a successful read of an active generation with zero entries.

## Acceptance criteria

- [x] A request with valid Console credentials retrieves the complete catalog in one response. Verify its identity against the instance snapshot, confirm that restricted entries include their effective policies, and demonstrate that another namespace's entries are excluded. The route rejects requests lacking the required Console credential.
- [x] With publication A serving and B staged, a read describes A. Across a cutover between generations with different schemas and policies, each successful response is internally consistent. A same-version restart is distinguishable by its new generationId.
- [x] An active generation with no entries returns its real identity and an empty catalog. An unknown namespace yields a distinguishable outcome.
- [ ] Framework's Console fixture corpus includes a response verified against the production route. Record the route, wire shape, fixture location and Framework commit for Cloud to adopt.

## Context

This Framework ticket precedes Loomspan Cloud PR 2.3.7. Framework owns the engine route and its protocol fixtures. Cloud's follow-up adopts the Framework pin and owns the Go client, cache freshness checks, REST and MCP documentation, and browser integration. The existing Java SkillCatalog snapshot provides a starting point for generation-consistent reads. The separate Console skill list and detail operations do not provide the single-read guarantee.

[Engine integration contract](../../../../loomspan-cloud/ai/thoughts/future/execution-engine-api.md#integration-contracts) · [Namespace catalog contract](../../../../loomspan-cloud/ai/thoughts/future/go-backend-roadmap.md#namespace-skill-catalog) · [Cloud consumer ticket](../../../../loomspan-cloud/ai/thoughts/tickets/PR-2.3.7-describe-the-serving-skill-catalog.md)

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** The change defines an authenticated cross-repository wire contract and requires consistent reads during generation cutover.
- **Reassessment triggers:** Reassess if the current checkout already supplies the complete authenticated route and only bounded verification remains.


## Execution notes

- The developer approved the Full 5-Step Pipeline after Step 0.
- Keep the Java–Go `consoleCompatibilityVersion` unchanged. Check the Maven version and Java and Go compatibility sources during implementation and review.
- The developer confirmed that Framework has no production deployments. Breaking changes are acceptable where needed for this ticket. Do not add compatibility shims.
- At triage the ticket was the only untracked file and there were no staged or unstaged tracked changes.
- The developer agreed to a dedicated namespace catalog route so standard instance observations stay lightweight.
- Implemented `GET /_loomspan/observability/v1/namespaces/{namespace}/catalog` using the existing Console key and operator authentication. Successful responses contain `namespace`, `instanceId`, `generationId`, explicit nullable `publicationVersion` and the complete sorted `entries` array.
- Each entry contains its qualified `name`, exact `description`, JSON-text `inputSchema`, explicit nullable JSON-text `outputSchema` and `accessPolicy.allOf`. Every policy clause must pass, with OR roles inside each `ROLES` clause. Executor YAML includes both YAML and fixed Java executor policies. Active empty and absent namespaces return HTTP 200 with an empty array and HTTP 404 respectively.
- Cloud can adopt `loomspan-console-fixtures/application-rest/namespace-catalog.json`. `ConsoleRestFixtureCorpusTest` generates the fixture, and `NamespaceCatalogIntegrationTest#productionRouteMatchesSharedFixture` verifies it through the production route with only the runtime instance and generation IDs normalized after validation.
- Framework implementation pin is pending while changes are uncommitted. Current baseline `14a123be47379acba90d1fd2b401877f2d8609a3` lacks the endpoint. Record the full containing implementation commit after it exists before Cloud adopts the Framework pin.
- Compatibility remains `1.0.0-beta.10-SNAPSHOT`. Maven, filtered Java release properties, Go release sources and the existing Go client have no implementation changes. The existing Go client exact-version tests pass.

- Step 4 verification passed 109 focused Java tests, the final 39-test restored-route check and Go `applicationclient` tests. The implementation plan records exact commands and maps each acceptance criterion to executable evidence. The fixture and handoff portions of the final acceptance criterion are complete, with the containing commit pin pending and independent review still to run.
