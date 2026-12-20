# Simplifying binary resources after PR 40

## How to resume

PR 40.1 through 40.9 are implemented. This note records the agreed design
for simplifying the existing implementation, reviewed at `aec0c97`.
**PR 40.3 is ready for ticketing. All nine decisions (1–6 and 7A–7C)
and integrations A–E are settled.**
No simplification tickets or production changes have been made as part of
this review.

Read the decision index, the relevant decisions and the consolidated review
below before drafting. For these follow-ups, use the agreed decisions here
where they change [the original design](binary-resources.md), the original
[capacity](../tickets/loomspan-pr-40.2-resource-capacity.md),
[lifecycle](../tickets/loomspan-pr-40.3-resource-lifecycle.md) or
[verification](../tickets/loomspan-pr-40.9-binary-resource-verification.md)
criteria, or existing test expectations. Preserve the remaining contracts.
The old implementation plan describes the original work. Its design choices
do not override these decisions.

Carry the relevant decisions, rejected alternatives, caller-visible limitations
and verification cases into each ticket. Routine implementation choices are
open. Do not re-poll agreed trade-offs or silently adopt a fallback. If new
evidence makes a decision infeasible, identify the specific conflict and
obtain agreement before changing that decision. Development permits breaking
changes. Preserve the closed public API and follow repository guidance.
The 40.6 notes are a separate review, outside the agreed lifecycle changes.

### Ticketing handoff

Scope the work by existing owner. The rows below show dependencies and
checks to carry together. They do not prescribe a ticket count or sequence.

| Owner | Decisions to carry together | Check at the boundary |
| --- | --- | --- |
| Mission and execution binding | 1–3, A, B, E | Remove the old authority and second thread-local across callers. Verify expiry even when notification is delayed. |
| Session and VFS | 4, 7A–7C, A, C, D | Keep one publication outcome, permanent session cutoff and safe reclamation with shared accounting. Include the 40.2 discard tests. |
| Managed readers and metadata | 5–6, 7A, E | Update the delivery contract and tests together, including binding cleanup and model consumption. |

Use E as end-to-end acceptance criteria across the series. Check each
intermediate change for duplicate authority. Keep Java binding policy,
one-shot adapter support and unrelated admission changes outside this work.

## Decision index

| Area | Status | Agreed direction |
| --- | --- | --- |
| 40.3 mission authority | Decision 1 agreed | Eliminate the parallel mission authority. See Decision 4 for publication ordering. |
| 40.3 ambient context | Decision 2 agreed | Remove the second thread-local and resource lifetime management from execution binding changes. |
| 40.3 access lifetime | Decision 3 agreed | End access at owning work completion or earlier cancellation. Changing to final closure requires a new decision. |
| 40.3 atomic publication | Decision 4 agreed | Option B. Final authorization inside the VFS registry lock determines the winner. Option C requires a new decision. |
| 40.3 in-flight reads | Decision 5 agreed | Option B. Authorize each read. Previously admitted reads may deliver bytes after revocation. |
| 40.3 metadata | Decision 6 agreed | Option B. Authorize at entry and per read. Allow completed results and successful digest caching after revocation. |
| 40.3 physical stream closure | Decision 7A agreed | Option B. Request best-effort closure on expiry without waiting for cleanup. |
| 40.3 incomplete writes | Decision 7B agreed | Option B. Reclaim abandoned destinations when safe without waiting for a blocked callback or source to return. |
| 40.2–40.3 published files | Decision 7C agreed | Remove explicit discard. Published files remain session-owned until terminal cleanup. |
| Cancellation notification | Integration A agreed | Trigger a session-local traversal of outstanding resources. Each owning mission decides access. |
| Work completion | Integration B agreed | Reuse the existing owning-work return state. Expose it safely without waiting for mission ancestry locks. |
| Publication and discard | Integration C agreed | Use the session store monitor for the mutually exclusive publication or abandonment decision. |
| Session termination | Integration D agreed | Attach storage lazily to its session. Session completion permanently ends admission and starts asynchronous cleanup. |
| Resource callers | Integration E agreed | Capture the existing owner when supplying the service. Allocate storage and track operations only as needed. |

## Consolidated architectural review for ticketing

The largest shared cost today is one duplicated authority spanning
Decisions 1–4. Count it once. Removing it should leave a narrow integration
between mission termination and resource cleanup. Decisions 5–6 remove
per-delivery coordination. Decisions 7A–7C keep physical state in the VFS.
Use the [V1 review rules](../v1-ticket-review-rules.md) to assess what a
future maintainer must coordinate. The checks below identify interactions
to verify. They do not prescribe new subsystems or reopen product choices.

### Integration A — Session-local cleanup notification (agreed)

**Agreement.** Track outstanding managed readers and destinations locally
in their session, only when used. Associate each with its owning mission.
When an existing lifecycle transition ends access, request a traversal
of that session's outstanding resources. Ask each owner whether it still
permits access, including ancestor state. Request local close or abandonment
for expired owners only. Keep completed session content available under
Decisions 4 and 7C. The traversal is triggered by lifecycle events, with
no periodic scan or cross-session search.

**Why.** A check on the next operation cannot reclaim an idle destination
if the callback never returns. Interrupting futures cannot guarantee
cooperation. A parent can lose authority while a child is blocked. Asking
the child's existing owner during traversal handles this case without
per-ancestor subscriptions, a second hierarchy, or a general event bus.
Resource-free bindings require no registration or restoration.

**Ordering.** Make loss of authority effective before requesting cleanup.
Every new operation checks its owner even if notification is delayed.
Keep traversal and physical I/O off mission locks and the shutdown wait
path. A racing registration must either be seen by cleanup or observe
expiry itself and arrange closure. For example, if opening a reader
blocks until after the traversal, close the late delegate without
returning usable access. Repeated notifications must not duplicate
physical close, deletion or capacity release.

**Accepted V1 cost.** A transition may examine outstanding resources of
unaffected sibling missions. Repeated transitions may revisit the same
entries. Accept this work in exchange for avoiding a second ancestry
index. Physical reclamation can lag revocation under 7A and 7B.

**Verification.** Cancel a parent while a descendant callback is idle
and an unrelated sibling branch is still active. Delay the traversal,
verify immediate access rejection, then verify independent reclamation
without callback return. Keep the unaffected branch usable. Race first
registration with revocation and test repeated notifications.

### Integration B — Reuse existing mission work completion (agreed)

**Agreement.** Extend [MissionLifecycle](../../../src/main/java/ai/loomspan/internal/core/MissionLifecycle.java)
narrowly so resource authorization can observe the existing `owningReturned`
state across threads without acquiring potentially blocking mission ancestry
locks. For example, make that field volatile while preserving the existing
locked update and signaling. Keep the decision inside the lifecycle alongside
existing ancestry, cancellation and cutoff checks. Expose the decision to
resource consumers, not mutable state. Do not add another expiration flag.

**Ordering.** Both mission engines already signal `owningReturned()` in
worker cleanup. Make the return visible before requesting the session-local
traversal from A. Do not add resource-specific completion blocks to the
engines. Keep physical cleanup outside lifecycle locks. Decision 4 requires
a caller holding the registry monitor to check authorization without
waiting for a mission lock that could be held during trace recording.

**Rationale and limits.** `isCancelled()` misses successful return.
`taskReturned()` tracks individual parallel tasks and must not expire
their parent. `onPhysicalCompletion` waits for closure and physical work
and already serves generation retirement in
[FrameworkExecutionLifecycle.AdmittedRoot.register](../../../src/main/java/ai/loomspan/internal/core/FrameworkExecutionLifecycle.java).
Preserve that callback, parallel task accounting, diagnostic write grace
and shutdown semantics. Cross-thread visibility alone does not serialize
publication or initiate cleanup. Decisions 4 and A cover those roles.
No additional caller-visible concession is needed.

**Verification.** Hold frame cleanup open after success and failure.
A helper on another thread must see expiry before traversal completes.
Complete one parallel task while another continues and verify the parent
can still use its attachments. Preserve generation retention until all
started work returns. Test graceful drain, cutoff while mission locks are
occupied and late registration without restored access.

### Integration C — One outcome per destination (agreed)

**Agreement.** Use the existing session store monitor as the single
coordination boundary for publication versus abandonment. Under that
monitor, reject an abandoned destination, obtain final authorization per
Decision 4 and record publication and ownership together. A cleanup request
uses the same monitor to mark a pending destination abandoned. It leaves
published or already abandoned destinations alone. Neither outcome may
transition to the other.

**Rationale.** At the reviewed commit `CountingDestination.published` and
`abandon` synchronize on the destination. Removing the authority monitors
without coordinating these two paths could let a cleanup request invalidate
a publication that already won. The store already protects registry lookup.
Use that boundary without adding a transaction coordinator, another
mission transition or a new lock hierarchy. Stream-local tracking of
physical operations remains permissible under 7A and 7B.

**Ordering and limits.** Integration A requests cleanup asynchronously.
Cancellation and cutoff never wait for the store monitor. Integration B
keeps authorization independent of blocking mission locks. Keep physical
close, deletion, accounting cleanup, trace recording and application code
outside the registry critical section. Contention or active I/O may delay
reclamation. Existing capacity charges remain until reclamation succeeds.

**Verification.** Pause publication inside the store boundary immediately
after final authorization. Cancel and request abandonment before resuming.
Verify cancellation can proceed, publication wins, lookup sees coherent
ownership, and discard cannot release the charge. Reverse the order and
verify an abandoned destination cannot publish. Exercise repeated cleanup,
exactly-once capacity release and a late callback after path reuse.

### Integration D — Session-owned storage and termination (agreed)

[LoomspanSessionRunner.completeSession](../../../src/main/java/ai/loomspan/internal/core/LoomspanSessionRunner.java)
remains the single session completion point. Permanently end resource access
there before session trace finalization, even if the session never used
resources. Hand existing storage to asynchronous cleanup under 7A–7C.

**Rationale.** Published files outlive their producing mission so later
missions in the same session can use them. Today every session gets a
`ResourceInvocation` and the [VFS](../../../src/main/java/ai/loomspan/internal/vfs/SessionLocalVirtualFileSystem.java)
maintains an engine-wide identity map with revocation callbacks to remove
stores. The session already supplies both identity and an explicit end.
Attach a store lazily to that session and remove the extra authority,
listener and registry where practical. Keep storage mechanics in the VFS
and capacity accounting shared across the engine.

**Boundary.** Distinguish an unused session from an ended one without
allocating a store for either. Coordinate first attachment and admission
with completion so no late registration, creation, lookup or reopening can
succeed after cutoff. For example, recheck admission after a blocked host
filename lookup returns. Keep host code outside locks. Preserve Decision 4
and Integration C for publication already past final authorization.
Account for pending physical work before handing it off so cleanup cannot
delete its storage early. The last operation to finish can resume cleanup
without a second session lifecycle or a synchronous wait at completion.

**V1 limitation.** A stuck filesystem operation may delay reclamation of
the entire session store and keep its capacity charged. Accept that cost.
An idle application callback alone cannot hold storage under 7B.

**Verification.** Race termination against first use, delayed host metadata
and the last pending operation. Repeat completion and verify no resurrection
or double release. Check session isolation and shared capacity. Validation
and unused deferred admissions must avoid registration and content reads.
Host-only use needs no disk directory and leaves originals with the host.
Verify disk-backed cleanup separately, including delayed capacity release.

### Integration E — Preserve resource ownership across callers (agreed)

**Agreement.** Keep Java injection and `invocation.resources()` unchanged.
Supply a lightweight `SkillResources` object that captures the existing
mission and session when issued. A helper may use it without a thread
binding. Each operation checks that original owner even if the helper
now runs under another binding. Retaining the service cannot prolong access.

**Rationale and V1 cost.** [ExecutionCoordinator](../../../src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java)
already supplies every executor with a service. Accept that small allocation
on text-only calls. Supplying or fetching the service alone creates no
store, cleanup registration or lifecycle state. Lazy proxies, suppliers
and route-specific lifetimes would add coordination to save one object.
Actual managed work can start before application code asks for the service.

**Caller boundaries and verification.**

- **Java.** Exercise callable and executor roles. When the
  [Java binder](../../../src/main/java/ai/loomspan/internal/core/JavaResourceInputBinder.java)
  opens a reader on an ordinary Spring resource, track it even if no file
  is stored. Managed handles already track their readers. Preserve parameter
  stream closure on return and partial binding failure, including directly
  supplied stream parameters. A source supplied to resource creation stays
  caller-owned under 7A. Leave host originals intact.
- **Executors.** [DefaultRefResolver](../../../src/main/java/ai/loomspan/internal/vfs/DefaultRefResolver.java)
  prepares marked inputs before invocation. Test direct handles and
  transformed references, including registration of host inputs. Also
  call the service getter on a text-only invocation and verify no storage
  or tracking appears.
- **Sharing.** Publish from Java, end the producer and resolve its reference
  in another namespace in the same session. The consumer gets its own
  authorized view. Verify an unaffected parallel sibling remains usable.
  Reject expired, counterfeit and foreign handles even when passed through
  binding or transformation. Never extract a reference to bypass validation.
- **Models.** Exercise standard and step-loop media through actual model
  request preparation. The requesting mission owns its attachments across
  steps. A returning step worker cannot expire them. Ending the owning
  mission prevents new reads under Decision 5.
- **Failure.** Follow a cancellation through late I/O and cleanup failure.
  Preserve the original cause and trace identity through the existing
  failure path. No caller-specific failure recorder or second outcome.

### Checks against architectural drift

- **Unaffected execution.** Follow a text-only callable, an executor that
  never uses its supplied resource service, and step-loop failure recording.
  The executor currently receives a service unconditionally. Supplying it
  need not allocate a store or register stream cleanup. Verify entering
  and restoring a binding no longer creates resource authority or listeners.
- **Future change.** Walk a hypothetical new mission termination cause.
  If dispatchers, individual binders or the VFS must separately reproduce
  the eligibility decision, the parallel lifecycle still exists. A local
  flag that prevents a second close or discard serves a different purpose.
- **Tests and docs.** Find direct uses of `resourceAuthorities()`,
  `resourceLifetime()`, `requireResources()` and `new ResourceInvocation`
  in tests, including `ScopedStorageFixture`, `SharedJavaDiscoveryInvocationTest`
  and ordinary model output tests. Replace synthetic authority assumptions
  with behavioral coverage. Preserve the delayed-notification test's
  invariant even if its implementation-specific fixture disappears.
  Reconcile the [README](../../../README.md), API documentation, authoring
  guides and original design with the agreed limitations during implementation.
  Run the affected suites and `LoomspanPublicSurfaceArchitectureTest` after
  production type changes. The implementation of these decisions has not
  been tested. Earlier 40.6 experiment results do not verify this design.

## Decision 1 — Eliminate parallel mission authority (agreed)

`MissionLifecycle` is the sole authority for whether a mission and its
descendants may perform resource operations. It owns mission ancestry,
cancellation and closure. The resource subsystem may respond to those
decisions and manage invocation handles, streams and physical cleanup.
Remove the independent resource representation of mission ancestry and
revocation state. A future mission termination path should require one
authorization decision.

Prefer a narrow extension of the existing lifecycle if needed. Avoid
introducing another shared coordination mechanism solely to enforce
resource guarantees. Decisions 2–7C specify the selected boundaries.

[MissionLifecycle](../../../src/main/java/ai/loomspan/internal/core/MissionLifecycle.java)
already owns mission ancestry and cancellation. It also closes a separate
resource authority in `beginCancellation`, `frameworkCutoff` and `closeLocked`.
[ResourceInvocation](../../../src/main/java/ai/loomspan/internal/vfs/ResourceInvocation.java)
checks the resulting list of authorities and acquires their monitors during
`commitUnderAuthority`. A future cancellation path could stop a mission
while accidentally leaving a descendant authorized to publish. This is a
maintenance risk. The review found no demonstrated instance of that failure.

**Constraints on the design.** Checking before acquiring the registry
monitor leaves the race described in Decision 4, Option C.
`requireWritable` permits bookkeeping during
cancellation. `runWhileOpen` checks a stricter condition under ancestry locks,
but framework cutoff deliberately bypasses those locks so a blocked trace
write cannot hold up shutdown. No replacement has yet been verified against
all three constraints.

Use a child writer racing parent cancellation to evaluate the design. If
publication wins, another authorized invocation can read the completed file.
If cancellation wins, a callback that ignores interruption cannot publish.
Keep the original cancellation cause and failure identity visible in the
trace. Also check a normal producer return, a binding failure, a late child
scope, and shutdown with blocked I/O. Distinguish a real invocation exit
from an internal rebinding of the same execution.

## Decision 2 — Remove the second ambient context (agreed)

**Agreement.** Keep `ExecutionBindingScope.CURRENT` as the single ambient
execution context. Remove `RESOURCES` and its independent save, install,
close and restore sequence. Entering, nesting or leaving an execution
binding must not create or end resource access by itself. Resource-free
work incurs no resource registration or teardown just because it binds
an execution. Establish ownership where resources are actually used.
Keep explicit `SkillResources` injection and `invocation.resources()`.

**Why this matters.** At the reviewed commit,
[ExecutionBindingScope.scoped](../../../src/main/java/ai/loomspan/internal/core/ExecutionBindingScope.java)
collects authorities, registers revocation listeners and restores a second
thread-local for every binding. A text-only call binds at session entry,
mission dispatch and timed worker execution. Even
`StepLoopMissionExecutionEngine` rebinding a worker to record a failure
creates another lifetime. An unrelated change to binding boundaries can
therefore expire a handle while its mission is still working. The issue
is the extra execution rule every maintainer must remember.

**Alternatives considered.** Keeping both thread-locals preserves paired
restoration and makes every binding responsible for resource teardown.
Moving the same obligations into an `ExecutionBinding` field also fails
the decision. Avoid a replacement ambient holder or independent lifetime
policies in each dispatch route. Using the current binding to identify the
owner when obtaining access remains compatible with this decision.

**Internal behavior intentionally retired.** In
`SessionResourceLifecycleTest.nestedScopeExitRestoresParentAndExpiresChildView`,
the test enters the same binding twice. Exiting the inner scope alone
should no longer expire its view. Distinguish this from a real child
mission ending. Verify that the child's handles expire, the parent's
remain valid, and a later authorized consumer can resolve published
content independently. Exercise real mission boundaries where existing
tests use session-only binding exits to simulate producer return.

**Verification for future tickets.** Cover a resource-free call and
failure recording, Java binding failure after a reader opens, executor
result conversion, and attachment reuse in later steps of the requesting
model mission. Preserve access by concurrent helpers holding an authorized
handle without requiring an ambient binding on each helper thread (see
`BinaryResourceLifecycleIntegrationTest`). A helper cannot extend its
owner's lifetime. Review `DefaultRefResolver`, `SessionLocalVirtualFileSystem`,
`JavaResourceInputBinder` and `SkillMethodBeanPostProcessor` as consumers
of the current scope. Count any new coordination imposed on those paths.

## Decision 3 — Use mission work completion and cancellation (agreed)

**Agreement.** Eliminate independent invocation-level execution authority.
Associate handles, readers and writers with the mission that obtained them.
Keep published content session-owned. A later consumer obtains its own
handle. The VFS can track and close outstanding streams locally. Keep the
writer destination limited to its callback and close parameter streams on
binding failure or return. These local rules do not require another
execution lifecycle.

**Why the mission fits.** At the reviewed commit,
[ExecutionCoordinator.execute](../../../src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java)
creates a fresh mission per dispatch. A Java worker invokes one callable
or executor. Standard model work and step-loop work can make multiple
requests in the same mission. Both [MissionWorkExecutor](../../../src/main/java/ai/loomspan/internal/runtime/MissionWorkExecutor.java)
and [StepLoopMissionExecutionEngine](../../../src/main/java/ai/loomspan/internal/runtime/step/StepLoopMissionExecutionEngine.java)
already signal `MissionLifecycle.owningReturned()` in a worker `finally`.

**Agreed expiry.** End resource access when the mission's owning work
returns on success or failure (`MissionLifecycle.owningReturned()`).
Do not extend access through diagnostic recording or frame cleanup.
Application method return may precede result conversion, output
transformation and validation inside the worker. No independent expiry is
required at each method return or temporary rebinding. Cancellation,
ancestor cancellation, framework cutoff or session completion can end
authority earlier, even when a worker never returns. Preserve the existing
grace for diagnostic writes. Do not wait for physical cleanup.

**Alternative considered, not selected.** On ordinary completion
the coordinator closes the execution frame before `closeNow()`. On failure
it may first record the cause. A synchronous caller waiting for the result
cannot exploit this interval. A concurrent helper retaining `SkillResources`
could start a new creation after the worker returned, potentially claiming
a session path another branch needs. This is a possible consequence of
later expiry, not an observed defect. Delayed diagnostics could lengthen
the interval. Final closure would still precede return to the parent.

Integration B settles how to reuse the return signal within
`MissionLifecycle`. Preserve general mission writes and physical work
accounting. Do not add a second flag, deadline or termination protocol.
Changing expiry to `CLOSED` requires an explicit new decision.

**Verification.** Pause frame closure after worker success and failure.
Check a retained helper attempting a new operation at that point. Keep
this case distinct from a read or publication already underway. Verify
child expiry leaves parent and sibling access intact and cancellation
still revokes a blocked worker. Keep published content available through
an authorized consumer's own handle.

## Decision 4 — Atomic publication versus cancellation (Option B agreed)

**Agreement.** The VFS owns publication. Complete writing, close the
destination successfully and verify the file before attempting publication.
Under the existing session store monitor, obtain final authorization from
the existing mission authority and update the registry and ownership
records in the same critical section. The authorization decision determines
the winner. Claiming a path, starting a write or entering a callback confers
no right to publish. Partial and failed writes remain unavailable.

- If cancellation, ancestor cancellation, cutoff, owning work completion
  or session expiry has already ended access, reject publication. Discard
  incomplete content safely and retain charges until reclamation. A late
  callback or source cannot resume writing or obtain authorization.
- If final authorization succeeds first, publication may finish even if
  cancellation arrives before the registry update completes. Published
  content remains session-owned until cleanup. Only independently authorized
  consumers may resolve it. Cancellation does not roll back publication,
  restore producer access or turn a cancelled mission into a success.

**Rationale.** [SessionLocalVirtualFileSystem.create](../../../src/main/java/ai/loomspan/internal/vfs/SessionLocalVirtualFileSystem.java)
and lookup already serialize registry changes and observations on the
store monitor. Checking inside that boundary avoids authorizing a writer
that then waits for the store while cancellation or competing lookups
proceed. A fully published file can already survive producer cancellation
and cause a same-path retry to fail. Making cancellation wait for the
last registry instructions adds little practical value. A caller must not
infer from a cancelled mission that all its side effects were undone.

**Option A rejected.** The current session and invocation commits acquire
resource authority monitors through mission ancestry. Do not reproduce
that hierarchy, introduce another transaction protocol or require shutdown
to wait for storage or mission locks. Keep filesystem I/O and application
callbacks outside the registry critical section. The store monitor protects
registry observers only. Verify that the authorization check observes the
existing lifecycle decisions safely without lock inversion or waiting for
trace work. The design is agreed, its implementation remains unverified.

**Option C is a fallback requiring explicit reconsideration.** If checking
inside the registry boundary requires materially more shared coordination,
bring back the concrete obstacle before changing the contract. Option C
would check authorization immediately before acquiring the store monitor.
An authorized writer could then wait through cancellation and publish
afterward. Another authorized mission could observe absence after cancellation
and later find the file. A retry could encounter a path collision. This
would widen the race without permitting partial files or new authorization
after expiry. Do not adopt it automatically.

**Verification.** Pause a writer before final authorization, including while
waiting for the store, and cancel it. It must not publish. Pause it just
after authorization and cancel it. Publication may finish, and a concurrent
lookup must observe a coherent registry. Check same-path contention,
retained charges until deletion, parent cancellation, blocked callbacks,
cutoff without extra waits and preservation of the original failure identity.

## Decision 5 — Authorize each individual read (Option B agreed)

**Agreement.** Check mission authority and local stream availability
before admitting each managed read. An admitted read may finish and
deliver bytes after owning work returns, cancellation, ancestor
cancellation, framework cutoff or session expiry. Revocation prevents
new reads and opens immediately, even if physical closure is delayed.
Reject new skip, reset and availability operations on expired streams.
Always permit close. Let active I/O settle before physical closure where
necessary without adding a shutdown wait.

**Scope and V1 limitation.** An already admitted read can modify the
caller's buffer and return successfully after revocation. It may also
fail through ordinary I/O or interruption. A single large read could
deliver an entire document, and several readers could have outstanding
operations. There is no small byte bound. Starting `readAllBytes()` or
`transferTo()` does not authorize the remaining transfer. Check each
underlying read, including reads made to measure or hash host content.
Delivery does not renew access or authorize publication under Decision 4.

**Why Option A was rejected.** At the reviewed commit,
`ResourceInvocation.track` reads into a temporary array and uses
`commit` to order the copy into caller memory against revocation. The
incremental guarantee is an unchanged buffer when revocation wins after
an authorized read began. Applications already retain bytes delivered
before cancellation. This narrow timing guarantee does not justify
coordinating every delivery with mission transitions. Remove buffering
and synchronization used solely for that guarantee. The allocation and
copy are visible in source. Their performance impact has not been measured.

**Why Option C was rejected.** Checking only at stream open would let a
retained reader start further reads until physical closure. A blocked
close could then prolong access indefinitely. Per-read admission keeps
the logical boundary independent of cleanup.

**Verification for future tickets.** Revise
`SessionResourceLifecycleTest.blockedReaderCannotDeliverBytesAfterRevocation`.
Pause a delegate read, revoke access, then let the delegate supply bytes.
Exercise successful delivery to the original buffer, rejection of new
operations while the first is blocked, eventual close and independent
reader ownership. Check a multi-read transfer stops at the next admission
and ordinary I/O failure retains the cause. Update the earlier contract
and caller documentation with this explicit limitation during implementation.

## Decision 6 — Authorize metadata at entry and per read (Option B agreed)

**Agreement.** Require a valid handle and mission authorization when
requesting metadata. Return already-known values, including recorded
length and cached SHA-256, without a second authorization decision.
Measure host length on demand. For host length and uncached digest,
apply Decision 5 to each underlying read. Close the reader on success
or failure. Never cache a partial or failed computation. Preserve the
resource identity and underlying I/O cause on failure.

**V1 limitation.** An authorized request may return a complete result
after revocation. If an admitted read reports end-of-stream after
revocation, the measurement may finish. If another read is needed, it
must fail. A successfully computed digest may enter the registration's
thread-safe cache after the computing mission is cancelled. Another
authorized mission can reuse it while the registration exists. This
does not renew access, recreate an expired registration or extend session
lifetime. The host still owns the stability of its content.

**Rationale and alternatives.** At the reviewed commit,
[StoredResource](../../../src/main/java/ai/loomspan/internal/vfs/StoredResource.java)
uses entry checks for filename, reference and content type, but also
uses `invocation.commit` for lengths and digests. Option A would preserve
coordination between cancellation and delivery even for an immutable
recorded length. A correct digest describes the content independently of
the computing mission's outcome. Caching it grants no new authority and
requires no publication protocol. Option C would allow new requests on
expired handles, introducing a separate exception to handle expiry.
Keep one entry rule and ordinary registration-local cache synchronization.

**Verification.** Revisit
`SessionHostResourceTest.blockedMetadataCannotDeliverAfterRevocation`,
which blocks a read that ultimately returns end-of-stream. Distinguish
that case from a scan needing another read. Verify expired handles reject
new requests even on cache hits, successful digest reuse after producer
cancellation, retry after a failed digest, and no content reads for
recorded metadata. Update the contract and consumer documentation when
implementing this decision.

## Decision 7A — Best-effort physical stream closure (Option B agreed)

**Agreement.** When the owning mission loses access, request closure of
outstanding Framework-managed streams. Reject new operations immediately
under Decisions 3 and 5. The resource subsystem may track active delegate
operations and schedule physical closure asynchronously when safe. Mission
completion, cancellation and framework shutdown must not wait for this
cleanup. Keep application-supplied creation sources caller-owned. Close
readers Framework opened on host resources and preserve the originals.

**Scope.** This covers cleanup of outstanding streams. Normal successful
creation still requires the destination to close successfully before
publication under Decision 4. Keep ordinary explicit close and binding
failure cleanup. Physical closure alone does not decide whether a
destination is eligible for deletion.

**Rationale.** Option A would put a potentially blocked filesystem close
on the cancellation or shutdown path. Option C would wait until session
completion to request closure. A long-running planner could accumulate
abandoned readers from many finished children and exhaust file descriptors.
Option B keeps the engine responsible for the access decision and leaves
physical I/O bookkeeping in the resource subsystem. Avoid new execution
phases, stream monitors, deadlines, retry services or shutdown hooks.

**V1 limitation.** Streams and storage can remain allocated after logical
expiry. A permanently blocked operation or close may prevent reclamation
for the rest of the process lifetime. There is no cleanup time guarantee.
Cleanup failures must not replace the original mission result or cause.

**Verification.** Block one delegate close. Check that new operations
fail, another stream can close, and cancellation and shutdown remain
bounded. Release an active operation and verify closure happens once.
Cover ordinary return, binding failure, caller-owned sources and host
files. See `SessionResourceLifecycleTest.blockedCloseDoesNotDelayOtherStreamsOrLogicalRevocation`.

## Decision 7B — Reclaim abandoned destinations independently (Option B agreed)

**Agreement.** Make one best-effort attempt to reclaim an abandoned,
unpublished destination as soon as Framework-owned filesystem operations
safely permit. A writer blocked in application code or reading from a
caller-owned source must not by itself delay closing and discarding an
idle destination. Never close the supplied source. Respect an active
destination write, close or final verification. Preserve a publication
that already won under Decision 4.

**Ownership.** Use the local closure and I/O tracking from Decision 7A.
The VFS may track abandonment, physical close, finalization and whether
discard has already been scheduled. Keep deletion and accounting local.
No new mission transitions, independent authorization, deadlines, polling,
retry services or shutdown waits. The goal is to avoid additional engine
coordination. The exact representation of writer state remains open.

**Rationale.** Option A would rely on callback return and a `finally`
block. At the reviewed commit, `CountingDestination.scheduleDiscard`
can trigger cleanup independently. Discard completion calls `settled`,
and terminal cleanup waits for `Store.pending` to reach zero. Waiting
for one stuck callback could therefore retain the entire session's
storage and engine charges, affecting unrelated sessions. Option C would
promise immediate reclamation despite potentially blocked filesystem
operations. That timing guarantee does not justify more shared machinery.

**V1 limitation.** Revocation prevents new writes and new publication
authorization even when deletion is delayed. Decision 4 still governs a
publication already authorized. There is no deadline for reclamation. A stuck
operation or failed cleanup can leave storage allocated. Release path
claims and reservations only after successful reclamation. Keep
unreclaimed bytes charged and preserve the original mission outcome.
An immediate same-path retry can fail while cleanup is pending.

**Verification.** Block a callback and a caller-owned source separately.
Verify that an idle destination can be reclaimed before either returns.
Then block a destination write and verify close and deletion wait for
the operation to settle. Check exactly-once reclamation and accounting,
including close failure. Reuse a successfully reclaimed path and verify
the old callback cannot write, publish or delete the replacement. See
`SessionResourceLifecycleTest.blockedCallerSourceDoesNotPreventDestinationReclamation`,
`cancellationDiscardsIdleCallbackBeforeItReturns`,
`asynchronousCloseFailureStillDiscardsBeforeCallbackReturns` and
`cancellationWaitsForAdmittedWriteBeforeDiscard`.

## Decision 7C — Remove explicit discard of published resources (agreed)

**Agreement.** Remove [SessionLocalVirtualFileSystem.discard](../../../src/main/java/ai/loomspan/internal/vfs/SessionLocalVirtualFileSystem.java)
and synchronization used solely to arbitrate between explicit discard and
terminal cleanup. Review the per-entry `synchronized (owned)` and removal
check in `cleanup` for that purpose. Retain `discardIncomplete` under 7B.
Session completion owns one best-effort pass over published Framework files
on success, failure or cancellation, as soon as outstanding operations
safely permit. Remove host registrations without deleting host content.

**Rationale.** At the reviewed commit all nine calls are in
[SessionResourceCapacityTest](../../../src/test/java/ai/loomspan/internal/vfs/SessionResourceCapacityTest.java).
No production caller needs early deletion. Keeping it requires two paths
to agree on deletion and accounting. Reusing a published path during a
session would also raise questions about stale handles, open readers and
the meaning of an earlier reference. Do not move this unsupported behavior
into a test subclass or expose a replacement release operation.

**V1 limitation.** A published path stays claimed throughout its session,
even if the producer is cancelled or the last reader closes. Published
Framework files consume the applicable session budget for the session.
Engine capacity remains charged until successful deletion or verified
absence. Sessions may independently use the same path. Host registrations
still consume no storage slot or bytes. No result lease or post-session
lookup is introduced.

**Preserve cleanup boundaries.** Check ownership and filesystem containment
before deletion. Leave shared parents, other sessions, unrelated files,
link targets and traces alone. Release reclaimed capacity once. On deletion
failure warn, continue other entries, keep unreclaimed bytes charged for
the engine lifetime and preserve the primary outcome. No retained retry
list, second pass, startup scan or periodic sweep. Hosts own crash leftovers.

**Verification.** Replace the test calls with supported transitions.

- For exact limits, empty files and active writers, assert that successful
  publication retains the charge and slot. Use failed creation followed by
  successful cleanup to prove same-session path, slot and byte recovery.
- For shared engine capacity, end the owning session, observe completion
  of deletion and prove another session can spend the reclaimed capacity.
  Block terminal deletion and prove other sessions can use only the
  remaining balance without waiting on an accounting lock.
- For partial writes and failed deletion, retain measured unreclaimed
  charges and prove terminal cleanup never retries a failed discard.
  Preserve direct ledger tests for idempotent release and overflow.

## Separate PR 40.6 review — Java binding

**Architectural finding.** The largest recurring cost is moderate. Java
reference resolution now has a second caller during binding. Both callers
use the same VFS authority. PR 40.6 added no separate mission state,
cancellation policy, execution context, failure recorder or result path.
The earlier recommendation to narrow nested handles overstated the shared
cost of object construction.

**Recommendation.** Keep nested `SkillResource` support. Before 40.6
(`d487d01`), `SkillMethodBeanPostProcessor` already inspected DTO properties,
materialized nested leaves and manually rebuilt typed containers. PR 40.6
replaced those paths with [JavaResourceInputBinder](../../../src/main/java/ai/loomspan/internal/core/JavaResourceInputBinder.java).
It prepares live values as embedded tokens and lets Jackson construct the
objects. Dropping nested `SkillResource` alone leaves Spring `Resource`,
`InputStream` and `byte[]` conversion to maintain. A nested host file also
has no session reference a caller can supply before execution.

### Review the second resolution step

[ExecutionCoordinator](../../../src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java)
calls `RefResolver.resolveArguments` before invoking a Java method. A
marked reference becomes a managed handle. `bindLeaf` then calls
`SkillResources.resolve` on that handle, repeating registry lookup and
creating another view. This does not read the file twice.

The binder also recognizes strings with `startsWith("ref://")` while
`DefaultRefResolver.resolveArgument` already applies whole-string recognition.
If a future change alters accepted reference forms or error reporting,
maintainers must check both a schema-path failure during preparation and a
Java property-path failure during binding. No incorrect trace was observed.

Prefer keeping the coordinator's early check if that avoids starting an
expensive byte conversion before discovering an unavailable sibling.
Verify ownership, expiry and session identity at the boundary that accepts
caller handles. Check that root and child failures still identify the
field and cause. Keep explicit executor resolution. Removing the first
pass instead changes failure ordering and requires revisiting
`CapabilityExecutionRouterTest.javaCapabilityAcceptsDirectRefBackedObjectsThroughRootCoordinator`.
If avoiding the second check would require another trusted-input type,
execution flag or bypass for unchecked handles, keep the existing check.

### Include Java readers in the 40.3 review

`SkillMethodBeanPostProcessor.invokeSkillMethod` already closed parameter
streams in `finally`. That cannot revoke access while application code is
stuck. `JavaResourceInputBinder.open` uses the 40.3 tracker for readers it
opens from ordinary Spring resources. Managed handles already track their
readers. A caller-supplied raw stream takes a different ownership path.
Preserve binding-failure cleanup and cancellation coverage when changing
the 40.3 scope. Count the ambient authority problem once.

### Separate local and adjacent concerns

An ordinary DTO incurs type inspection in `findLeaves` and a possible
value walk in `needsTextMaterialization`. It gains no new execution
state or teardown from 40.6. The mapper used for embedded values is local
to binding. The 40.9 object admission mapper serves a separate purpose
before validation. Avoid building a general binding subsystem to optimize
these operations.

Implicit resource-to-text conversion predates 40.6. Generated string
fields have no resource marker. A public `SkillTemplate` probe rejected a
host resource there and kept a reference literal. Removing this internal
conversion would be local cleanup. Preserve coverage for nested bytes and
stream closure if changing tests that bypass admission.

The 40.8 change to [SkillInputValidator](../../../src/main/java/ai/loomspan/internal/runtime/input/SkillInputValidator.java)
calls `validateWrapping` for every marked Spring
resource. A public probe accepted a raw `InputStream` and rejected an
`InputStreamResource` for the same `InputStream` parameter, even though direct
stream binding needs no managed registration. The generated marker alone
does not distinguish these targets. Decide whether one-shot Spring adapters
are supported for direct consumption before changing validation. Retain
pre-execution rejection for managed wrapping and model attachments.

### Review evidence

At `aec0c97`, 54 focused tests passed on the checkout. Temporary variants
were compiled outside the repository. Results cover selected tests only.

| Experiment | Result |
| --- | --- |
| Use the application mapper directly on embedded tokens without the binding module | 32 passed, 5 failed, including nested managed handles and ordinary Spring resources. |
| Remove resource-to-text conversion only | 59 passed, 4 failed in `SkillMethodBeanPostProcessorTest` through direct internal invocation. This run included nine router tests. |
| Remove text conversion and bypass coordinator pre-resolution for Java methods | 50 passed, the same 4 failed. Router tests were excluded. This does not establish equivalent validation order or diagnostics. |

The 54-test selection covered `JavaResourceBindingTest`,
`SkillMethodBeanPostProcessorTest`, `CallableResourceIntegrationTest`,
`BinaryResourceAdmissionIntegrationTest`, `BinaryResourceWorkflowIntegrationTest`,
`SkillInputValidatorTest` and `LoomspanMethodInputSchemaGeneratorTest`.
The first experiment used the first five classes. No performance measurements
or full regression run were made.

## Verification references

These are starting points. Extend coverage for the agreed cases above.

- [BinaryResourceWorkflowIntegrationTest](../../../src/test/java/ai/loomspan/integration/BinaryResourceWorkflowIntegrationTest.java) exercises cross-namespace forwarding.
- [BinaryResourceIsolationIntegrationTest](../../../src/test/java/ai/loomspan/integration/BinaryResourceIsolationIntegrationTest.java) checks session isolation.
- [BinaryResourceModelWorkflowIntegrationTest](../../../src/test/java/ai/loomspan/integration/BinaryResourceModelWorkflowIntegrationTest.java) exercises media selection after planning.

- [MissionLifecycleTest](../../../src/test/java/ai/loomspan/internal/core/MissionLifecycleTest.java) covers ancestor cancellation, grace and cutoff.
- [SessionResourceLifecycleTest](../../../src/test/java/ai/loomspan/internal/vfs/SessionResourceLifecycleTest.java) covers publication races, nested scopes and delayed I/O.
- [BinaryResourceLifecycleIntegrationTest](../../../src/test/java/ai/loomspan/integration/BinaryResourceLifecycleIntegrationTest.java) exercises both Java roles under timeout and shutdown.
- [JavaResourceBindingTest](../../../src/test/java/ai/loomspan/internal/core/JavaResourceBindingTest.java) covers live nested handles, mapper behavior and reader cleanup.
