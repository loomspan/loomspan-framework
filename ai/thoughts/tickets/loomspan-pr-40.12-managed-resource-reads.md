# PR 40.12 — Authorize each managed read and verify resource lifetimes across callers

## Outcome

Stop new reads immediately on expiry while allowing already admitted I/O
to finish. Apply the same rule to metadata and verify the complete resource
lifecycle through Java, executor and model workflows.

## Context

Final PR 40 follow-up. Requires [40.10](loomspan-pr-40.10-mission-resource-ownership.md)
and [40.11](loomspan-pr-40.11-session-resource-storage.md). Apply
[decisions 5, 6 and 7A and integration E](../future/binary-resource-simplifications.md)
over conflicting 40.3 and 40.9 expectations. Preserve remaining contracts.
The separate 40.6 review, Java resolution and binding policy changes,
one-shot adapter support and unrelated admission changes are out of scope.

## Requirements

- Check the original mission's authority and local availability at open and
  before each underlying managed read, including bulk transfers and metadata
  scans. Reject new reads, skip, reset and availability operations immediately
  on expiry. Always allow close. Remove temporary buffers and synchronization
  used solely to arbitrate delivery against revocation.
- An admitted read may update the caller's buffer and return after expiry or
  fail through ordinary I/O or interruption. A single read may deliver an
  entire document and multiple readers can have operations in flight. There
  is no small byte bound. Delivery grants no further access or publication.
- Validate the handle and authorize each metadata request at entry, including
  cache hits. Return known values without a delivery check or content read.
  Measure host length on demand. Close scan readers on success and failure.
  An admitted end-of-stream can complete a measurement after expiry. Any
  further read requires fresh authorization.
- Cache only successful complete SHA-256 results in the registration's
  thread-safe cache, even if the computing mission has since been cancelled.
  Another authorized mission can reuse the result while registered. Never
  recreate an expired registration or extend access. Hosts own content
  stability. Preserve resource identity and underlying I/O causes.
- Request best-effort close on owner expiry without waiting for session end.
  Let active operations settle safely. No cleanup deadline or additional
  shutdown wait. A stuck operation or close can retain resources indefinitely.
  Preserve explicit close and binding cleanup. Track Framework-opened ordinary
  Spring readers even without stored files and avoid double tracking managed
  readers. Close parameter streams on return and partial binding failure,
  including directly supplied stream parameters. Creation sources remain
  caller-owned and host originals stay intact.
- Complete deferred work from both preceding tickets. Keep the existing
  failure path and trace identity across late I/O and cleanup failure.
  Document the delivery, caching and cleanup limitations for consumers.

## Acceptance criteria

- [x] Revoke during a blocked read. The admitted delegate can deliver into
  the original buffer, new operations fail immediately, and eventual close
  occurs once. A blocked close leaves other streams free to close and does
  not extend cancellation or shutdown. Independently authorized readers work.
  `readAllBytes()` and `transferTo()` stop at the next denied read.
- [x] A late end-of-stream permits a complete metadata result. A scan needing
  another read fails. A successful digest survives computing-owner cancellation
  for authorized reuse. Expired handles fail even on hits. Failed or partial
  scans leave no cached result and allow authorized retry. Known metadata
  requires no reads. Failures retain identity and cause.
- [x] Exercise callable and executor roles on return, binding failure, timeout
  and shutdown. Verify parameter and creation-source ownership, ordinary
  Spring and managed reader cleanup, direct handles, host registration,
  transformed references and executor result conversion.
- [x] Publish from Java and resolve the reference after producer return in
  another namespace in the same session. The consumer owns its view and a
  parallel sibling stays usable. Binding and transformation reject expired,
  counterfeit and foreign handles without extracting references to bypass checks.
- [x] Actual standard and step-loop model requests consume media under the
  requesting mission. Returning step workers preserve attachments for later
  steps. Owner expiry prevents new reads. Step-loop failure recording and
  late cleanup preserve one original outcome, cancellation cause and trace identity.
- [x] Verify 40.10 and 40.11 acceptance together, including resource-free calls,
  delayed notification, publication races, isolation, shared capacity and
  blocked I/O. No duplicate authority, artificial binding lifetimes, obsolete
  delivery assertions or outstanding intermediate breakage remain. Consumer
  docs and the design agree on all three tickets' behavior.

## Accepted Architectural Complexity

- **Shared runtime cost** — Reduced. Per-delivery coordination with mission transitions disappears.
- **Accepted** — Managed readers check the original owner before each read. Metadata uses entry authorization and the same read rule for scans. Successful digest caching stays local to the registration.
- **Architectural boundaries** — Java binding, executors and model requests share 40.10's ownership rule and 40.11's cleanup path. No second delivery check, caller-specific lifetime or failure recorder.
- **V1 limitations** — An admitted read may update the caller's buffer and deliver an entire document after expiry. Completed metadata may return and a successful digest may be cached after revocation. Any further read requires fresh authorization.

## Execution profile

- **Recommended:** Full 6-Step Pipeline
- **Confidence:** high
- **Rationale:** Read admission and metadata delivery change observable concurrency behavior across Java and model consumers. This ticket also verifies the integrated lifecycle.
- **Reassessment triggers:** If a prerequisite is missing or a settled decision proves infeasible, identify the conflict and obtain agreement before changing the contract.

## Pipeline notes

- Loomspan has no deployments. Destructive changes within scope are intentional. Replace obsolete code, fixtures and expectations directly. No compatibility shims, aliases, migrations, deprecations or temporary fallback paths. Keep the public API closed.
- Work in numeric order with one local commit per ticket. Do not push or sync between tickets. Resolve all deferred integration and verification from 40.10 and 40.11 before finishing.
- Run affected suites and `LoomspanPublicSurfaceArchitectureTest` after production type changes. Update affected README, API docs, authoring guides, examples and [binary resource design](../future/binary-resources.md) in present tense as native behavior. Omit change history, comparisons, migration advice and ticket references.
