# PR 40.11 — Publish once and reclaim storage at the session boundary

## Outcome

Give each destination one irreversible outcome, published or abandoned.
Keep published files available for the session and reclaim incomplete files
even when application code never returns. Slow storage cannot prolong access
or delay shutdown.

## Context

Second of three PR 40 follow-ups. Requires [40.10](loomspan-pr-40.10-mission-resource-ownership.md)
and its mission decision and session-local cleanup notifications. Apply
[decisions 4 and 7A–7C and integrations A, C and D](../future/binary-resource-simplifications.md)
over conflicting 40.2, 40.3 and 40.9 expectations. Preserve remaining limits,
isolation and ownership contracts. 40.12 completes managed reader behavior and
end-to-end verification. Leave binding and input admission policy unchanged.

## Requirements

- Attach VFS storage lazily to the session. Prefer removing the engine-wide
  store identity map where practical. Remove the separate revocation listener
  and keep the session authoritative for storage lifetime. Keep capacity
  accounting engine-wide. In `LoomspanSessionRunner.completeSession`, permanently
  end admission before trace finalization on every outcome, even for unused
  sessions. Neither unused nor already ended sessions need a new store.
  Coordinate first attachment, registration, creation, lookup and reopening
  with completion. Run host-supplied code, including filename lookup, outside
  lifecycle and storage locks. Recheck admission after blocking host work.
- Finish writing, successfully close and verify the file before publication.
  Under the existing session store monitor reject abandoned destinations,
  obtain final authorization from the original owner including session status,
  then record publication and ownership together. Abandonment uses the same
  monitor and affects only pending destinations. Neither outcome can reverse.
- Expiry before that check prevents publication, including while waiting for
  the monitor. Successful authorization wins even if expiry precedes the
  registry update. Cancellation neither rolls back publication nor restores
  access or mission success. Never authorize before taking the monitor as a
  substitute. No authority lock hierarchy or transaction protocol. Cancellation
  and cutoff never wait for the store. Keep physical I/O, accounting cleanup,
  trace recording and application code outside the registry critical section.
- On expiry request asynchronous best-effort close of outstanding managed
  streams and discard of incomplete destinations once safe. Track active
  physical operations locally before handoff. Respect writes, close and final
  verification. An idle destination can be reclaimed despite a blocked callback
  or source. Never close a caller's creation source. A failed close prevents
  publication but still permits safe discard. A late callback cannot resume,
  publish or affect a replacement even if it catches errors.
- Remove explicit published-file `discard` and coordination solely for it.
  No replacement release operation, including in tests. Keep incomplete
  discard. Published paths, slots and applicable session charges last through
  the session, even after producer cancellation or last reader close.
  Host registrations consume neither slots nor storage bytes.
- On success, failure or cancellation hand existing storage to one asynchronous
  best-effort cleanup pass as soon as pending operations permit. Remove host
  registrations and delete only owned files within the session boundary.
  Release claims and reservations once on reclamation, with engine charges
  held until deletion or verified absence. Warn and continue on failure,
  preserve the primary outcome and keep measured unreclaimed bytes charged
  for the engine lifetime. Never retry a failed discard at session end.
- Blocked I/O may retain the whole store and charges indefinitely. No cleanup
  deadline, stream monitor service, shutdown wait or hook, retry list, startup
  scan or periodic sweep. Hosts manage crash leftovers. No result lease or
  post-session lookup.

## Acceptance criteria

- [ ] Race completion with first use, delayed host filename lookup and the
  last physical operation. Completion proceeds while host lookup is blocked,
  and its late result cannot register a resource. Repeated completion neither
  resurrects storage nor releases twice. Validation and unused deferred inputs cause no registration
  or reads. Host-only use needs no disk directory and leaves originals intact.
- [ ] Cancel a child writer via its parent before and just after final
  authorization. Only the latter publishes. Before authorization, cancellation
  alone prevents publication even with 40.10's cleanup notification delayed.
  Concurrent lookup sees coherent ownership, abandonment cannot release a
  winning charge and same-path retries
  respect claims. Partial, failed and abandoned writes stay inaccessible.
  Cancellation and cutoff proceed while publication is paused.
- [ ] A stuck callback and a stuck caller source each allow idle destination
  reclamation before return, including after close failure. Active destination
  I/O delays reclamation until safe. Repeated notifications close, delete and
  release at most once. Reclaimed paths can be reused safely despite stale writers.
- [ ] Capacity coverage uses supported transitions. At exact limits, including
  empty files and active writers, publication retains slots and charges.
  Failed creation with successful cleanup recovers path, slot and bytes in
  session. Partial writes with failed deletion retain measured charges.
  Preserve ledger overflow and idempotent release coverage.
- [ ] Sessions can use identical paths independently. While terminal deletion
  blocks, another session can spend only the remaining engine balance without
  waiting on accounting locks. Successful deletion makes capacity reusable.
- [ ] Across all session outcomes, two engines sharing a root preserve shared
  parents, pre-existing directories, other sessions, unrelated files, link
  targets and traces. Failed deletion leaves other entries eligible for cleanup
  without changing the original result or cause. Documentation explains
  publication races, path lifetime and delayed or failed reclamation.

## Accepted Architectural Complexity

- **Shared runtime cost** — Low. Session ownership and a single publication decision reduce coordination.
- **Accepted** — `LoomspanSessionRunner.completeSession` permanently ends admission. The VFS uses the existing store monitor to settle publication or abandonment and tracks physical work locally for safe cleanup and shared capacity accounting.
- **Architectural boundaries** — Final authorization uses 40.10's mission decision inside the store monitor. No second authority, explicit published-file discard or shutdown wait. Any retained identity map serves lookup only.
- **V1 limitations** — Publication authorized before cancellation can finish and keep the path claimed for the session. Blocked I/O can retain the entire store indefinitely. Failed deletion leaves unreclaimed bytes charged for the engine lifetime.

## Execution profile

- **Recommended:** Full 6-Step Pipeline
- **Confidence:** high
- **Rationale:** Publication races, irreversible session termination and shared accounting require coordinated concurrency and failure analysis.
- **Reassessment triggers:** If a prerequisite is missing or a settled decision proves infeasible, identify the conflict and obtain agreement before changing the contract.

## Pipeline notes

- Loomspan has no deployments. Destructive changes within scope are intentional. Replace obsolete code, fixtures and expectations directly. No compatibility shims, aliases, migrations, deprecations or temporary fallback paths. Keep the public API closed.
- Work in numeric order with one local commit per ticket. Do not push or sync between tickets. Intermediate breakage at a ticket boundary is allowed. Record each deferred integration, expected failure or unrun check, its reason and owning ticket in the plan or execution notes. Keep unrelated regressions separate.
- Run affected suites and `LoomspanPublicSurfaceArchitectureTest` after production type changes. Update affected README, API docs, authoring guides, examples and [binary resource design](../future/binary-resources.md) in present tense as native behavior. Omit change history, comparisons, migration advice and ticket references.
