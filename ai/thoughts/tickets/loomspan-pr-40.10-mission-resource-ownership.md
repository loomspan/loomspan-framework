# PR 40.10 — Let the owning mission determine resource access

## Outcome

Give every resource operation one mission authorization decision. Helpers can
use resources across threads without borrowing the current thread's authority.
Rebinding an execution has no effect on resource lifetime.

## Context

First of three follow-ups to implemented PR 40.1–40.9. The
[agreed lifecycle decisions](../future/binary-resource-simplifications.md)
1–3 and integrations A, B and E govern this ticket and supersede conflicting
40.3 and 40.9 expectations. Preserve other contracts. 40.11 owns store
attachment, publication and reclamation. 40.12 owns read and metadata
delivery and final integration. Leave Java binding policy, one-shot adapters
and unrelated admission rules alone throughout the series.

## Requirements

- Make `MissionLifecycle` the sole mission authority, including ancestry.
  Remove the parallel resource ancestry, revocation state, authority monitors
  and independent invocation lifetime across callers. Keep
  `ExecutionBindingScope.CURRENT` as the only ambient context. Remove
  `RESOURCES` and its installation and teardown. Do not relocate that work
  into a binding field, another holder or dispatch-specific policies.
- End access at `owningReturned()` on success or failure, or earlier on
  cancellation, ancestor cancellation, framework cutoff or session completion.
  Application method return can precede result conversion, transformation and
  validation. Do not wait for diagnostics, frame closure or physical completion.
  Preserve callback-only writer use and parameter stream cleanup.
- Expose a lifecycle decision using the existing owning-return state with
  cross-thread visibility and existing locked signaling. It must be safe to
  query under the store monitor without waiting on mission ancestry locks or
  trace recording. Keep both engines' existing return signals, parallel task
  accounting, diagnostic write grace, graceful drain, cutoff and physical
  completion for generation retirement. No new flag, deadline or engine
  completion block.
- Keep Java injection and `invocation.resources()`. Capture mission and session
  when supplying the lightweight service. Check the original owner on every
  operation, including through retained handles, readers and writers. Supplying
  or fetching the service alone creates no store, registration or lifetime.
- Track outstanding managed readers and destinations by owner locally in the
  session on use, including work before service retrieval. Make expiry visible
  first, then request asynchronous traversal of that session on lifecycle
  transitions. Ask each owner about eligibility and request close or abandonment
  only for expired owners. Revisiting siblings is acceptable. No per-ancestor
  subscriptions, event bus, polling or cross-session search. Keep traversal
  and I/O off mission locks and shutdown waits. A racing registration must
  either join traversal or detect expiry and arrange cleanup itself.

## Acceptance criteria

- [x] Text-only callable and executor work, unused service retrieval and
  step-loop failure recording incur no resource setup or teardown from binding.
  Leaving a nested binding preserves same-mission views. A real child exit
  expires its views while parent and sibling access continues.
- [x] An unbound helper and one under another binding retain only the original
  authority. With frame cleanup paused after success or failure and notification
  delayed, neither can start another operation. Late scopes and registrations
  cannot restore access. A late-opened delegate closes without usable access.
- [x] While cleanup notification is delayed, parent cancellation immediately
  denies new descendant operations. A child writer awaiting final authorization
  cannot publish, even before abandonment runs. Preserve this invariant from
  `sharedAuthorityFencesPublicationWhileRevocationNotificationsAreStillRunning`
  through 40.11 using real mission ownership. Notification reaches idle
  descendant resources without callback return, spares active siblings and
  tolerates repetition. Published
  content remains available through another authorized mission's own view.
- [x] Executor result conversion and subsequent model steps retain access
  through the owning work. One parallel task returning leaves parent attachments
  live. Grace admits completion, cutoff works with occupied mission locks and
  generation retirement waits for all started work.
- [x] Callers and fixtures no longer manufacture resource authority or simulate
  mission completion with binding exit. A new termination cause needs no second
  eligibility rule in dispatch, binding or storage. Documentation states the
  owner and expiry boundary.

## Accepted Architectural Complexity

- **Shared runtime cost** — Low. Removing parallel authority and binding teardown reduces ongoing coordination.
- **Accepted** — `MissionLifecycle` exposes the existing owning-work return and cancellation decision across threads. After expiry becomes visible, lifecycle transitions request asynchronous traversal of outstanding readers and destinations in that session.
- **Architectural boundaries** — The original mission decides eligibility. The VFS acts on that decision. Binding changes carry no resource lifetime, and cleanup notification never determines when access ends.
- **V1 limitations** — Repeated transitions may revisit unaffected siblings. Cleanup can lag expiry while those siblings retain access.

## Execution profile

- **Recommended:** Full 6-Step Pipeline
- **Confidence:** high
- **Rationale:** Changing cross-thread authorization and mission termination affects both execution engines and their callers.
- **Reassessment triggers:** If a prerequisite is missing or a settled decision proves infeasible, identify the conflict and obtain agreement before changing the contract.

## Pipeline notes

- Loomspan has no deployments. Destructive changes within scope are intentional. Replace obsolete code, fixtures and expectations directly. No compatibility shims, aliases, migrations, deprecations or temporary fallback paths. Keep the public API closed.
- Work in numeric order with one local commit per ticket. Do not push or sync between tickets. Intermediate breakage at a ticket boundary is allowed. Record each deferred integration, expected failure or unrun check, its reason and owning ticket in the plan or execution notes. Keep unrelated regressions separate.
- Run affected suites and `LoomspanPublicSurfaceArchitectureTest` after production type changes. Update affected README, API docs, authoring guides, examples and [binary resource design](../future/binary-resources.md) in present tense as native behavior. Omit change history, comparisons, migration advice and ticket references.
