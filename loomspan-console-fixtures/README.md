# Loomspan Console Trace Fixtures

This directory is the current-release Java-to-Go semantic contract for execution traces. Every generated trace begins with the framework-owned `consoleCompatibilityVersion`; a complete raw NDJSON file is portable only to Console at that exact version. The trace format itself remains an ephemeral diagnostic format, not a durable application API or a promise that older files remain readable.

`traces/` contains valid traces and deliberately invalid artifacts. `expected/` contains only semantic results needed by Console analysis: identity, outcome, terminal failure, the run-start configured-limit snapshot when present, physical attempts and retry usage, usage completeness, validation-to-attempt links, root/frame hierarchy facts, inherited frame assignments, union-based inclusive/self duration availability, direct/descendant/inclusive and unframed attributed usage, terminal usage, the derived unattributed remainder, payload descriptors, gaps, uncertainties, selected active-branch prefixes, authoritative plan transitions, complete plan projections for the concurrent contract, or one invalidity category. The corpus includes fully bound input assembly and mixed child assembly with exact output provenance and separate raw model/child payloads, single and nested designated-child forwarding with exact accepted-task provenance after all accepted work, planned-success and unplanned-failure tool lifecycles, nested and repeated frames, incomplete and overlapping duration cases, a canonical concurrent group with out-of-order starts/completions, nested assignment inheritance and shadowing, failed join and stale plan, grouped-disabled and ungrouped serial tasks, strict transition and assignment mutations, chunked text and JSON payloads, an advisor retry with lowercase relationship facts and uppercase structured-output retry/pass outcomes, a recovered provider attempt with bounded stack and provider diagnostics, an actionable terminal provider failure linked to its final failed attempt, independently reported component totals, compatibility-marker rejection, and minimal chunk/frame/failure/attempt/usage/structural-limit mutations. It intentionally contains no UI model, MCP model, or diagnosis.

Representative diagnostic matrix:

| Purpose | Fixture or deterministic generator | Bound/workflow evidence |
| --- | --- | --- |
| Executor diagnostics | `java-root-success`, `nested-frame-usage` | Producer-written concurrent diagnostics, explicit null/absent/unavailable/truncated content, ordinary notices, child ROOT_MISSION identity, and local HTTP failure/retry alongside unchanged native usage |
| Executor failure classification | `executor-recoverable-failure`, `executor-terminal-failure` | Authored outcome-shaped JSON stays opaque; actual Framework failure recording supplies classification and terminal linkage |
| Failed execution | `runtime-terminal-failure` | `WF-FE-*`; runtime-produced terminal failure, direct frame/attempt relationships, and missing response evidence |
| Aborted execution | `runtime-terminal-abort` | Runtime-produced abort, stable terminal failure linkage, complete frames, and missing response evidence |
| Expensive execution | `nested-frame-usage`, `unattributed-usage`, `incomplete-frame-duration` | `WF-UE-*`; direct/descendant/inclusive usage without double counting |
| Unfamiliar skill path | `repeated-skill-invocations`, `nested-frame-usage` | `WF-SP-*`; invocation identity and exact recorded skill names |
| Live to completed inspection | `single-attempt-success` | `WF-SE-*`; configured limits and terminal facts |
| Recovered provider attempt | `recovered-provider-attempt-diagnostic` | Stack-first attempt-local diagnostics through the ordinary chunked content descriptor, followed by a successful provider retry and successful terminal outcome with no canonical failure |
| Rejected provider response | `rejected-provider-response` | Receipt retains original incomplete content and exact usage; the same physical attempt then fails and links to the terminal failure without duplicate usage |
| Terminal provider failure | `terminal-provider-failure-actionable` | Canonical terminal failure linked to its validated final failed attempt, whose payload contains stack, Loomspan guidance, and raw provider diagnostics in that order |
| Designated-child forwarding | `forwarded-child-result`, `nested-forwarded-child-result` | Producer return and later required work precede authoritative forwarding identity; nested missions retain their own plan/task coordinates without parent synthesis or phantom provider usage |
| Tool lifecycle | `planned-tool-success`, `unplanned-tool-failure` | One canonical pre-invocation start, planned/unplanned linkage, explicit completion/failure, frame identity, and terminal tool usage |
| Concurrent planning contract | `canonical-concurrent-contract` | Authoritative admission/join facts validated against complete snapshots, accepted-order task IDs, admission concurrency, enabled overlap, disabled/ungrouped serialization, nearest assignment inheritance, union self duration, failed outcomes, and selected live prefixes |
| Deep/page continuation | Go's deterministic 20,000-frame calculation and browser pages over 100 rows | finite continuations; no semantic hierarchy cap |
| Large evidence range | `makeLargeChunkedPayloadArtifact` in `web/e2e/artifact-storage.spec.ts` | multi-megabyte content read in deliberate 64-KiB ranges |
| Recorded attachment descriptors | `attachment-descriptors`, `chunked-attachment-descriptors` | owning mission, ordered JSON Pointer associations, reference/direct Resource sources, null filename, absent optional fields, exact metadata/Unicode and complete logical reconstruction through tiny byte ranges; no Resource handles or file contents |
| Structural limits | named invalid line/depth/usage/chunk/frame cases | exact bounded parser rejection |
| Configured-limit strictness | `configured-limits-*` invalid cases | missing, unknown, duplicate, fractional, negative, and overflow rejection |

Canonical failure fixtures carry one or more bounded diagnostic objects in the
`ERROR_RECORDED` data. Provider-attempt fixtures instead carry bounded Java
stack, framework guidance, and provider diagnostic objects in the failed
attempt's ordinary logical payload. A terminal provider failure links the
canonical failure summary to that validated final-attempt payload. Terminality is derived only from a matching terminal
completion record; an attempt-local diagnostic is not a failure fact, while an
error record is recovered/nonterminal when no completion links its `failureId`.
A response receipt records available evidence and usage; a following failed-attempt fact is authoritative for acceptance. Receipt followed by failure is one physical attempt, and usage is counted from receipt once.
Diagnostic text is opaque application content and is loaded separately from
failure and attempt summaries.

The Java test generates valid cases through `DefaultExecutionTraceHandle`; invalid cases are minimal named mutations. Normal tests generate into a temporary directory and byte-compare the complete inventory:

```text
mvn -Dtest=ConsoleTraceFixtureCorpusTest test
```

Regenerate intentionally with:

```text
mvn -Dtest=ConsoleTraceFixtureCorpusTest -Dloomspan.console.fixtures.regenerate=true test
```

Run regeneration twice and require the second run to produce no diff. PR 06 will stream this same corpus as artifacts, and PR 13 will consume these expected results from Go; neither should copy it elsewhere.

This corpus is replaced atomically when the same-version diagnostic contract
changes. It deliberately retains no historical trace or live-payload reader.
`application-rest/active-executions/` holds the shared valid and invalid
`activeBranches` payload corpus consumed by Java and Go, including zero, serial,
grouped-disabled, concurrent, and nested cases.

`application-rest/` contains deterministic REST and problem bodies produced by
Java. `application-sse/` contains complete handshake, activity, failure, and
replay frames produced by the application stream framer.

`application-rest/namespace-catalog.json` defines the complete response from
`GET /_loomspan/observability/v1/namespaces/{namespace}/catalog`. It carries
process and serving-generation identity, a nullable exact publication label,
sorted invocation entries, JSON-text schemas and conjunctive `accessPolicy.allOf`
clauses. `ConsoleRestFixtureCorpusTest` generates it and
`NamespaceCatalogIntegrationTest#productionRouteMatchesSharedFixture` compares
it with the production route. That comparison first verifies actual identities,
then substitutes only the fixture's deterministic `instanceId` and `generationId`.

The SSE activity endpoint (`/_loomspan/observability/v1/activity`) streams
`text/event-stream` frames with two event types:

- **handshake**: emitted once on connection open, contains `instanceId`,
  `observedAt`, and `afterCursor` (the replay starting point).
- **activity**: emitted for each activity event, contains `id` (the cursor),
  `instanceId`, `cursor`, `sessionId`, `traceId`, `canonicalSequence`,
  `timestamp`, `kind`, `executionStatus`, `summary`, and `details`.

The Console's Go client (`applicationclient.ActivityStream`) parses these
frames with strict protocol and size limits. The `live.Service` maintains a
2,048-entry/8-MiB ring buffer of recent activities and relays them to the browser via
`/api/console/v1/activity/stream` (SSE) and `/api/console/v1/activity/recent`
(POST JSON).

`application-artifact/download-response.json` records the exact artifact route,
status, and response headers. Its `bodyFixture` points to the existing
`traces/single-attempt-success.ndjson`; transport fixtures never duplicate an
NDJSON body. The JSON is test metadata, not a runtime manifest or a separate
artifact version.

Console requires the exact target `consoleCompatibilityVersion` from
`application-rest/instance-status.json` before making snapshot, SSE, catalog,
or artifact requests. The same current-release processor consumes the semantic
corpus and imported raw traces without creating a second trace format.

Console's **Save trace file** path is a fresh exact-byte upstream download; it
does not save an installed analysis bundle. **Open trace file** accepts the raw
NDJSON body and rebuilds current indexes under an `IMPORTED` evidence owner.
Exact released versions must match. Matching `development` values are accepted
only on a best-effort basis for the current checkout; mixing `development` with
a release is rejected. Imports are capped at 4 GiB and also by any smaller
finite workspace capacity, including derived bytes. A duplicate imported trace
ID is rejected instead of replaced. Imported entries are transient, survive
target rotation, and disappear on Console shutdown/restart. Bundle layouts,
handles, cursors, catalogs, and indexes are never portable.

Trace files can contain sensitive diagnostics and application paths and are
not secret-scanned or redacted. The compatibility marker says nothing about
who produced a file or whether its content is trustworthy.

The `namespace-captured-context` case records the colon-qualified `orders:search`
entry and resolved `tax:search` target. Raw model content retains `tax--search`
and the original `warehouse-lookup` business reference and argument text. Catalog
REST fixtures expose required `namespace` and `localName` components alongside
the exact `registeredName`.
