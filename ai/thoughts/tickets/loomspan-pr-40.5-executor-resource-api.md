# PR 40.5 — Create, resolve and return resources through the public Java API

## Outcome

Allow an executor to generate content and another executor to consume it in one session using only supported public types. Let either Java role return references naturally.

## Requirements

- Expose SkillResources, SkillResource and ResourceWriter in ai.loomspan.api and resources() on the v1 SkillExecutorInvocation. Both `create` overloads return `SkillResource` and throw `IOException`. Framework owns the destination. The caller owns the source.
- `SkillResource` extends Spring `Resource`. Support length, nullable filename, independent streams and inherited deliberate buffering. Report isFile() false. Disable file, file path, URI, URL and relative lookup and omit backing paths from descriptions.
- SkillResources.resolve(Object) accepts a complete published or registered session reference or a valid Framework handle after ownership, session and invocation checks. Reject null, unsupported values, unknown or malformed references and expired or foreign handles without coercion or rewrapping. Apply the same authority to automatic executor resolution. Expire access on invocation exit.
- Convert results while authority is valid. Both Java roles return exact bare text for direct handles and reference strings. Nested resources serialize as JSON strings via @JsonValue with application naming preserved. With annotations disabled, authors supply explicit nested strings. Leave mapper settings alone.
- Include supported types in the closed allowlist, README and supported-surface tests. Keep internal types out of public signatures. Keep SkillInvocationResult unchanged. Durable bytes require persistence during execution.
- Use `@Nullable String path, @Nullable String contentType` followed by `InputStream input` or `ResourceWriter writer`. Declare `SkillResource resolve(Object value)` and `@FunctionalInterface ResourceWriter` with `void write(OutputStream output) throws IOException`. The callback may use the destination only during the call. Expose no commit, delete, mutation or writable resource handle. `SkillResource` declares `@JsonValue String reference()`, `String contentType()` and `String sha256() throws IOException`.

## Acceptance criteria

- [ ] A producer and consumer exchange both forms of created content through public executor calls in one session. Generic untransformed inputs resolve whole references recursively. Invalid and expired inputs fail without gaining access.
- [ ] Public metadata, deliberate buffering and independent reads work without exposing backing storage. Leaked readers and handles expire.
- [ ] Direct results remain unquoted with annotations enabled or disabled. Encoded references survive records, maps, collections and arrays with default and custom naming without metadata or content reads.
- [ ] The public surface is limited to the agreed declarations. A returned reference or session ID provides no post-execution access.
- [ ] An expired or foreign handle cannot be recovered by extracting its reference inside `resolve`. An ordinary Spring resource has no implicit result reference. With annotations disabled explicit nested reference strings still work. Both Java roles have the same return semantics, verified together at 40.7.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

The explicit service carries invocation authority into helpers without ambient session lookup. Convert top-level `SkillResource` in `JavaSkillInvoker` before Jackson to avoid JSON quotes. Nested values use the application mapper without custom modules or recursive result traversal. Host-backed digest I/O can fail, so its checked exception is intentional. Session completion precedes `invoke()` returning. Persist during execution to avoid result leases or abandoned storage.

Requires the 40.4 storage gate. 40.6 supplies ordinary Java parameters. 40.7 owns authored markings, marked host binding and transforms. Do not add an interim public API for those routes.

This is ticket 5 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Changes the supported Java and executor contracts, serialization and invocation authority.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.7 owns the Java and schema gate. Treat unrelated regressions separately.
