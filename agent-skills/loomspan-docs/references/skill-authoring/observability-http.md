---
audience: loomspan-application-developer
status: development
applies_to: bundled-loomspan-revision
coverage: source-verified
---

# Observability HTTP diagnostics

Use when diagnosing a direct observability request or trace artifact transfer.
For ordinary AI investigation, use the version-matched Console skill and MCP tools.
These are same-version diagnostic contracts, not supported application Java APIs.
Enable the adapter with `loomspan.observability.enabled: true` and configure
`loomspan.observability.auth.api-key` before using these routes. It is servlet-only
and disabled by default. The target key is separate from the Console MCP key.

The API root is `/_loomspan/observability/v1/`. Every request must present
exactly one `X-loomspan-Api-Key` header. Authenticated responses use
`Cache-Control: no-store` and identify the current process with
`X-loomspan-Instance-Id`.

The current routes are `instance`, `skills`, `skills/{registeredName}`, `namespaces/{namespace}/catalog`,
`active-executions`, `active-executions/{sessionId}`, `activity`, `traces`,
`traces/{traceId}`, and `traces/{traceId}/artifact` beneath the API root. The
artifact route accepts only GET with no query, range, or conditional headers
and an absent, wildcard, or NDJSON-compatible `Accept` header:

```bash
curl -H "X-loomspan-Api-Key: $LOOMSPAN_OBSERVABILITY_API_KEY" \
  -H "Accept: application/x-ndjson" \
  -OJ "http://localhost:8081/_loomspan/observability/v1/traces/$TRACE_ID/artifact"
```

Active execution list/detail responses expose `activeBranches`, never a single
truncated path. Each branch is one current open leaf with a complete ordered
root-to-leaf `path` and nullable `planId`, `taskId`, `stepNumber`,
`parallelGroup`, and `effectiveConcurrency` assignment facts inherited from the
nearest assigned frame. Shared prefixes are identical, leaves are ordered by
their frame-open sequence, and an empty array means no frame is currently open.
These live and finalized-trace shapes are same-version diagnostic contracts,
not application APIs.

## Skill classification and declaration

`kind` identifies execution; `declaration` identifies authorship. Both are required.

| Form | kind | declaration | Locations |
| --- | --- | --- | --- |
| Model manifest | YAML | YAML | sourcePath |
| Executor manifest | JAVA | YAML | sourcePath, executorName, beanName, method |
| Annotated method | JAVA | SKILL_METHOD | beanName, method |

Details include unchanged `yaml` for every YAML declaration, including Java execution,
and nullable effective `outputSchema`. Java outputSchema is null. Summaries omit both
detail fields. Inapplicable locations are omitted. `executorName` is the resolved
qualified reference; its original spelling remains in YAML. Locations are diagnostic
text, never invocation aliases. Reference-only executors are absent from callable
catalogs; a same-name callable remains a single entry. No REST skill kind exists.

Evidence: `DefaultRegisteredSkillCatalogTest`, `RegisteredSkillEntryTest`,
`ExecutorGenerationExecutionTest`, `ConsoleRestFixtureCorpusTest`, and Console
`TestAllCallableFormsPreserveProvenanceAndRejectInvalidContracts`.

## Canonical identity and captured generations

The existing skills list/detail/count inspect all currently published namespace
metadata, including Private and role-restricted skills, under the existing
observation key. Catalog summaries and details expose the exact `namespace`,
`localName` and colon-qualified `registeredName`. Names and lookups use complete
`namespace:local-name` identities, such as `orders:lookup`; equal local names in
different namespaces remain distinct. Runtime
discovery is independently execution-permission filtered. `PUBLIC` permits
cross-namespace skill calls. Observation and configuration use independent access boundaries.

`GET /_loomspan/observability/v1/instance` returns the current process `instanceId`
and a required `namespaces` array, sorted by namespace. Every installed namespace,
including Private and empty namespaces, has one row with required `namespace`,
`generationId`, `publicationVersion`, `tracePersistencePolicy`, `missionTimeout`,
and `priorGenerationsDrained`. Policy is always
present and is `NEVER`, `ONERROR` or `ALWAYS`, including when the publication version
is null. It is the effective policy of that namespace's active runtime. The version
is the exact supplied string or JSON null when omitted. A supplied empty string is distinct from null. The array
is empty when every namespace has been removed.

`priorGenerationsDrained` is a JSON boolean for that namespace's listed
generation on the authenticated JVM. It becomes true once all work admitted
under every earlier generation has finished or been released and all of its
trace writes, renames and deferred removals have finished. It includes pending
admissions before active execution registration and physical child work. Once
true for that generation, earlier work cannot resume writing. Work in an
unrelated namespace is independent.

The host labels a complete documents-and-configuration publication at preparation
and defines its meaning across engines. Active ID, label and policy come from one
immutable generation and become visible together after successful publication. A
publication overlapping a snapshot produces the complete prior or replacement
generation's values within each row. Prepared or abandoned updates leave active
reads unchanged. Each replacement supplies its own
optional label. Restart requires host reinstallation and label supply and produces
new process/generation identities.

The top-level `tracePersistencePolicy` reports the active `default` namespace policy
and uses `ONERROR` when its generation or runtime is absent. Other namespaces do
not determine this top-level value.

Current reads work before any invocation and use the existing observation key.
Console MCP clients call `LOOMSPAN_get_instance` for the selected target. Operators
use the namespace table in Instance Overview, which includes Trace persistence
and displays a null version as “Not supplied”.
Fresh connections, refresh, reconnect and reopening read current state. Current
publication metadata is independent of captured invocation metadata.

Active and finalized trace metadata retain `entryNamespace` and the captured
`namespaceGenerationIds` map; `generationId` remains entry-scoped. These values
come from admission, rather than the current publication, and remain meaningful
after removal/recreation. Canonical trace records carry known executing-owner
facts as `executingNamespace`/`executingGenerationId` where applicable; operation
routes and unknown-skill diagnostics retain their established meanings. One
invocation remains one session, trace, sequence and completed observer flow.

Live Console connections and saved complete traces require exact equality with
Framework's `consoleCompatibilityVersion`, the release string derived from Maven
`${project.version}` through filtered `META-INF/loomspan-release.properties`.
Missing or unequal resolved release markers reject without inference. Matching
`development` markers permit normal complete validation but do not promise
compatibility between development builds. No alternate protocol counter, legacy
reader is provided.

A successful download is
`application/x-ndjson; charset=utf-8`, has the exact cataloged
`Content-Length`, and uses a standards-encoded attachment disposition whose
`filename`/`filename*` values represent
`loomspan-trace-<traceId>.ndjson`. Clients should use the decoded attachment
filename rather than comparing the serialized header text.
The process admits eight downloads independently from the 16 SSE subscriptions;
a ninth receives `429/LIMIT_EXCEEDED` without queuing. Transfers time out after
five minutes. A transfer admitted before expiration may finish, but new
requests for unknown, expired, deleted, or raced resources receive
`404/NOT_FOUND`.

The body is the exact finalized diagnostic file: Loomspan does not parse,
rewrite, normalize, redact, compress, or buffer it in full. Authenticated traces
may contain application business data and paths already recorded by canonical
diagnostics. Ordinary DTOs, lookup identifiers, response headers, and safe
download filenames never expose or derive from the internal artifact path.

## Complete namespace invocation catalog

`GET /_loomspan/observability/v1/namespaces/{namespace}/catalog` returns all
published invocation entry points from one captured active generation. Use the
existing Console key and a JSON-compatible `Accept` header. The route accepts no
query parameters. A malformed namespace receives `400/INVALID_REQUEST`, and a
valid namespace without an active generation receives `404/NOT_FOUND`.

The response contains `namespace`, `instanceId`, `generationId`,
`publicationVersion` and `entries`. `instanceId` matches the current JVM's
instance snapshot and `X-loomspan-Instance-Id` header. The publication label is
the exact supplied string or explicit JSON null. Entries are sorted by qualified
`name` and contain `name`, `description`, `inputSchema`, `outputSchema` and
`accessPolicy`. Schemas are JSON-text strings. An unavailable output schema is
explicit JSON null. An active empty generation returns HTTP 200, its real
identity and `entries: []`. The complete response has no pagination or truncation.

`accessPolicy.allOf` is a nonempty array of `{kind, roles}` clauses. Every clause
must pass. `UNRESTRICTED` passes, `DENIED` denies, and `ROLES` requires any listed
effective role. Each clause always contains a `roles` array. An explicitly empty
Java role policy remains `ROLES` with `[]`. Java and model-backed YAML entries
have one clause. Executor-backed YAML has its YAML clause followed by the
Java executor-registration clause. For example, YAML roles `[SALES, SUPPORT]`
and executor role `DATABASE_WRITE` require `(SALES OR SUPPORT) AND DATABASE_WRITE`.

Authenticated Console operators receive restricted and denied entries and
Private namespace metadata. Reference-only executors have no callable entry.
These declarative policies describe entry requirements. Actual invocation also
applies trusted caller authentication, host role prefix/hierarchy, namespace
visibility, dependency availability and applicable application advice. The
authorization guide explains evaluation and execution boundaries.
[Authorization guide](authorization.md)

All response metadata belongs to the same captured target generation, including
during publication cutover. Prepared updates leave serving reads unchanged.
A same-version restart produces a new instance and generation ID. Clients
comparing against a fresh instance observation should compare both identities.
This read performs no skill, executor or model invocation.

## Verification anchors

Namespace metadata and semantic agreement are exercised by
`NamespaceCatalogIntegrationTest`,
`SkillGenerationManagerTest#invocationCatalogRetainsCapturedMetadataAfterRetirement`,
`NamespaceObservationIntegrationTest`, `NamespacePublicationObservationIntegrationTest`,
`SkillGenerationManagerTest#namespaceSnapshotRetainsOneGenerationDuringPublication`,
`SkillGenerationManagerTest#defaultPolicyFallsBackWhenGenerationOrRuntimeIsAbsent`,
`ConsoleRestFixtureCorpusTest` and `ConsoleTraceFixtureCorpusTest`.
The preserved contracts are exercised by `ObservabilityArtifactIntegrationTest`,
`ObservabilityRestIntegrationTest`, and `ObservabilityHostSecurityIntegrationTest`.
Use matching source when diagnosing an exact protocol edge case. Live branch
interpretation is documented in [traces-and-debugging.md](traces-and-debugging.md).
