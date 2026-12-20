# Session resource storage implementation plan

## Overview

Give destinations one irreversible publication or abandonment outcome and attach storage lazily to the session that owns its lifetime. Completion fences admission immediately; physical cleanup is asynchronous and engine capacity remains charged until verified reclamation. This is framework work because it owns authorization, filesystem isolation and shared quotas; producers and consumers need stable session path semantics without implementing orchestration.

## Current State and Evidence

- `LoomspanSession.java:39-73` owns completion and mission cleanup registrations but `withResources` is a check followed by an unprotected action.
- `LoomspanSessionRunner.java:428` already completes resources before finalizing traces. Preserve this ordering on every outcome.
- `SessionLocalVirtualFileSystem.java:21-35` holds the engine session identity map; lines 85-124 register host resources following host filename lookup; lines 126-223 create and publish destinations.
- Publication holds Store at line 187, while abandonment and physical finalization use CountingDestination's independent monitor at line 461 onward. A final eligibility decision must settle the logical outcome under Store.
- `ResourceOwner.Access` already tracks physical operations and schedules close without waiting for blocked delegates. `CapacityLedger` already reserves before I/O and releases idempotently without holding accounting locks over filesystem work.
- `SessionResourceCapacityTest` uses published discard at lines 36, 44, 68, 96, 145, 162 and 179. These tests and the unused production operation are removal targets, not protected consumer contracts.

## Desired End State and Scope

Session attachment and admission are irreversible and coordinated with completion. Destination logical state is pending, published or abandoned. Only pending can transition; publication records ownership and resource visibility together. Physical activity is independent of callback activity. An idle expired destination can close and reclaim while application code remains stuck. Published paths and slots remain claimed throughout the session.

Out of scope: binding/input admission policy, managed reader delivery/buffering and metadata changes owned by 40.12, durable lookup, result leases, cleanup deadlines, retry services, shutdown waits, startup adoption and sweeping. Blocked physical I/O may retain the entire store indefinitely. Failed deletion retains measured engine charges indefinitely. No 40.11 verification failure is assumed or intentionally deferred; 40.12 owns its separate delivery and metadata work, not failures introduced here.

## Contract and Compatibility Impact

| Surface | Impact and supporting evidence | Planned compatibility treatment |
| --- | --- | --- |
| Application API | SkillResources, SkillResource, ResourceWriter and the v1 invocation getter are allowlisted. Creation/resolution remain; publication winner and session lifetime become precise. | Preserve signatures and closed allowlist; update lifecycle Javadocs and public workflow tests. |
| Supported SPI | None; VFS hooks and Spring beans are internal/integration machinery. | No new extension point. |
| Configuration and manifest contracts | Resource directory and inclusive byte/slot budgets remain. Published lifetime affects capacity reuse. Wrapping and binding policy remain. | Atomic update of lifetime guidance and tests; no new keys or schema changes. |
| Persisted or serialized contracts | References are valid only inside the active session; no durable catalog exists. | No migration, lease or post-session reader. |
| Ephemeral diagnostic formats | Cleanup warnings and primary errors remain useful; trace completion ordering remains. No record schema change. | Preserve causes and content fidelity; no sensitivity classification. Existing journal projection exception remains untouched. |
| Internal or accidentally exposed implementation | Store map, destination synchronization, completion listener, discard and Owned coordination. | Replace/remove atomically with callers and tests. |

**Evidence of supported contracts:** architecture allowlist, API signatures, README and focused binary-resource integration tests; Java visibility alone is not evidence.

**Intentional compatibility changes:** remove internal published discard and require session-long path/slot lifetime, as explicitly authorized by the ticket. Existing applications have no supported release operation.

**In-repository consumers:** VFS entry points, session lifecycle, capacity/lifecycle/host tests, API Javadocs, README, Java skill and execution-limit guidance, binary-resource design.

**Public-surface delta:** none. Any internal attachment type remains under internal; API signatures expose no implementation types. **Shim decision: No shim.** The ticket explicitly permits destructive changes and there are no deployments. **Java-to-Go boundary coordination: Not applicable.** No REST, SSE, consumed NDJSON or compatibility marker changes. **Pipeline notes alignment: Aligned.** No push/sync; the orchestrator creates the ticket commit.

## Implementation Approach and Alternatives

Reuse the session completion flag, mission resourcesEligible decision, Store registry monitor, ResourceOwner.Access, pending-operation accounting and CapacityLedger. Move the store reference to the session as a typed internal attachment, constructed in memory only. Its backend reference supplies cleanup and ledger ownership; it is not a general mutable session bag. Remove the engine identity map and separate completion-listener registration. Keeping the map would retain duplicate ownership and no useful production lookup outside the session.

Use the session monitor only for attachment/first-admission coordination. Never acquire Store while holding it. Store admission increments pending under Store after checking session completion; operations arriving after completion are rejected. If completion follows that check, the admitted operation is counted before asynchronous cleanup can inspect Store. Completion marks the session permanently ended and snapshots the existing attachment under the session monitor, then requests termination asynchronously outside it. No store is allocated for unused or ended sessions. Terminal cleanup checks the session completion fact as well as local scheduling state when the last operation settles, so notification ordering cannot lose cleanup.

Do not turn `withResources` into a lock around arbitrary actions. Host validation, filename lookup, stream open/read/write/close, verification, accounting and application callbacks stay outside lifecycle and registry locks. Recheck eligibility after host work and inside Store before mutation. Host-only attachment does not initialize directories or reserve ledger capacity.

At publication, complete successful close and verification first, then take Store, reject abandoned, and invoke the original mission eligibility decision (which includes session completion). If it succeeds, record published outcome, resource and ownership before unlocking without another eligibility veto. Expiry while waiting for Store loses; expiry after successful final authorization does not roll publication back. Abandonment obtains the same Store monitor and affects pending only. Expiry notification remains asynchronous, so cancellation and cutoff never wait for Store. No mission lock, lock hierarchy or authorization transaction is introduced.

Physical operation state remains local. Arrange destination bookkeeping so delegate work is counted before handoff and relinquished only after physical return, including raw opening, write/flush, close and final verification. A callback or caller-source wait is not physical destination work. Close failure disqualifies publication but does not prevent safe discard once physical close returns. Run close/discard scheduling and notification removal after registry unlock; never hold Store across cleanup or ledger work. A stale callback sees abandoned/closed state and cannot reserve bytes, publish or clear a replacement claim. Settling claims uses destination identity, not path alone.

## Phase 1: Session attachment and admission

Change `LoomspanSession`, `SessionLocalVirtualFileSystem` and necessary internal collaborators. Introduce the typed session attachment, remove `stores` and `observeCompletion`/Store.completion, and route existing lookup/registration/create/reopen admission through the coordinated attachment. Preserve mission cleanup registrations for streams. Retain completion-before-trace in the runner. Add deterministic first-use, late-host-result, unused-session and repeated-completion tests.

Automated success: affected session/host/lifecycle tests pass; delayed host filename lookup never blocks completion and cannot register afterward; no allocation for service retrieval, validation, unused deferred inputs or completed sessions; host-only originals survive without a disk directory.

## Phase 2: Irreversible destination outcomes and physical cleanup

Change `SessionLocalVirtualFileSystem.CountingDestination` and reuse/refine `ResourceOwner.Access` only as needed for local physical safety. Move logical publication/abandonment to Store. Remove final authorization wrappers that add an earlier substitute check or a later veto. Keep successful closure and final verification prerequisites, track last-operation cleanup and exactly-once settlement. Extend lifecycle tests around authorization and blocked callback/source/write/close/verification.

Automated success: both sides of final authorization and Store waiting are tested, parent expiry wins even with notification delayed, cancellation/cutoff return while publication is paused, stale writers cannot affect reused paths, and each physical close/delete/release occurs at most once.

## Phase 3: Session-long published ownership and terminal accounting

Remove published `discard` and coordination solely for that operation (including Owned monitor arbitration); keep incomplete discard. Rewrite all capacity tests around failed creation cleanup or session completion. One terminal pass processes owned entries independently once pending reaches zero. Drop host registrations, delete only verified owned files/directories, preserve shared/pre-existing parents, other sessions, unrelated files, link targets and traces. Never enqueue failed incomplete deletion for terminal retry. Reconcile measurable retained bytes after partial failure; release claims/receipts only on successful reclaim/verified absence. Run no disk work under registry/accounting locks.

Automated success: inclusive independent quotas, empty and active slots, session-long published retention, same-path reuse after incomplete reclaim, failed deletion measured charges, ledger overflow/idempotence, terminal capacity recovery and nonblocking accounting all pass.

## Phase 4: Native documentation and regression verification

Update README resource section, `src/main/java/ai/loomspan/api/SkillResources.java`, `SkillResource.java` and `ResourceWriter.java` lifecycle Javadocs as applicable, `agent-skills/loomspan-docs/references/java-api/java-skills.md`, `references/skill-authoring/execution-limits.md`, skill-authoring README coverage, and `ai/thoughts/future/binary-resources.md`. Explain final-authorization winner, published session lifetime, immediate fencing and asynchronous/failed reclamation in present tense. No ticket references, change narrative, migration recipes or unsupported release operation in product docs. Examples retain supported create/resolve usage; update only examples whose lifetime assumptions conflict.

**Skill-Authoring Documentation Impact: Affected.** The checked-out loomspan-docs router is version-aligned. Existing ownership, host exemptions and quota rules are aligned with executable evidence. The precise publication winner is new ticket intent, not an unrelated defect. The execution-limits phrase “Successful discard releases capacity” needs narrowing to incomplete discard and terminal reclamation (documentation drift against the target). Evidence for winner/path lifetime comes from Phase 2 lifecycle tests; budget/reclamation claims from Phase 3 capacity tests; host/no-read claims from host and admission tests. Update coverage anchors after those tests exist and apply the README LLM-First Authoring Standard. No unresolved semantic drift remains.

## Testing Strategy and Success Criteria

Use the companion testing plan for deterministic latch schedules and exact assertions. Run Windows-native repository wrapper commands from the root:

- [x] `./mvnw.cmd "-Dtest=LoomspanSessionTest,MissionLifecycleTest,SessionResourceLifecycleTest,SessionResourceCapacityTest,SessionHostResourceTest,InvocationSkillResourcesTest,LoomspanPublicSurfaceArchitectureTest" test`
- [x] `./mvnw.cmd "-Dtest=BinaryResourceAdmissionIntegrationTest,BinaryResourceIsolationIntegrationTest,BinaryResourceWorkflowIntegrationTest,BinaryResourceLifecycleIntegrationTest,ExecutorResourceIntegrationTest,CallableResourceIntegrationTest,JavaResourceBindingTest" test`
- [x] `./mvnw.cmd verify`
- [x] All acceptance scenarios have executable evidence, documentation claims match tests/source, obsolete published discard and its callers are absent, and no unsupported API/SPI is introduced.

No benchmark or manual completion gate is needed. Cleanup latency is not bounded; deterministic blocked-I/O schedules test nonblocking logical completion without inventing a deadline.

## Performance, Migration and Handoff

Session-local attachment removes engine registry retention; no per-stream monitor thread/service is added. Virtual-thread best-effort close and cleanup reuse current mechanisms. One blocked physical operation can intentionally retain storage and charges indefinitely. No migration or shims. Preserve pre-existing untracked tickets/research. This stage writes plans only and neither commits nor syncs.

## References

- Ticket: `ai/thoughts/tickets/loomspan-pr-40.11-session-resource-storage.md`
- Research: `ai/thoughts/research/2026-12-20-session-resource-storage.md`
- Decisions: `ai/thoughts/future/binary-resource-simplifications.md` decisions 4 and 7A–7C
- Companion: `2026-12-20-session-resource-storage-testing.md`

## Implementation evidence

The session owns one typed backend-bound Store attachment. Existing-store lookup
returns no registration for a foreign backend, preserving foreign-handle rejection
without sharing another engine's registry. Session completion snapshots its attachment
and schedules termination outside the session monitor; last-operation settlement also
consults the permanent session completion fact. Stream cleanup registrations remain.

Destination logical and physical bookkeeping uses Store, with physical delegate work,
notification removal and cleanup scheduling outside that monitor. Final eligibility is
checked once inside Store after verification, without an outer authorization wrapper.
Terminal cleanup reconciles retained bytes after a measurable partial deletion failure.
The regression `failedTerminalDeleteRetainsOnlyMeasuredBytes` protects that accounting.

`finalAuthorizationDeterminesPublicationWinner` uses a child producer and parent
cancellation. Its no-op abandonment-entry seam captures the cleanup notification
thread, and the test observes that thread blocked on Store before releasing the
publication hook. A reconstruction changing abandonment back to its independent
monitor fails the authorized-winner case with `Destination is unavailable for
publication`; the final Store synchronization is restored afterward. This replaces
an insufficient initial schedule which allowed notification to arrive after publication.
No historical synchronization variant or reproduction fixture remains in the source.

Documentation drift in the broad discard-capacity wording is corrected to incomplete
discard and terminal reclamation. README, API Javadocs, Java skills, execution limits
and the binary-resource design state current publication and session ownership semantics;
the documentation router is the checked-out version. No public signature changes,
compatibility shims, new SPI or Java-to-Go protocol changes are introduced.

Final reclamation review also handles an IOException reported after the delegate has
already removed a file: parent containment and verified absence permit receipt release.
`verifiedAbsenceReleasesCapacityAfterDeleteReportsFailure` covers this branch.
Failed-write reservation tests admit and reclaim a deliberately failed empty creation
before publishing a full-budget replacement in the same session, proving both slot
and byte recovery without releasing any published resource.

## Verification outcome

All commands use the Windows wrapper with
`-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar`.
The prescribed focused suites pass; the final focused run also includes
`SessionResourceStorageTest` and runs 140 tests with zero failures/errors and two
explicit Windows symbolic-link privilege skips. Public binary integration plus
lifecycle/architecture suites pass 54 tests without skips. Final frozen-source
`./mvnw.cmd verify` passes 2,726 tests with zero failures/errors and three skips:
two in `SessionResourceStorageTest` and one in `StartupSkillPathTest`, all because
the Windows environment cannot create symbolic links. Existing containment,
replacement identity and directory-adoption checks pass as complementary evidence;
the skipped link schedules are not claimed as executed.

Storage fixtures use distinct session objects for separate backends. Same-ID foreign
session objects still exercise refusal to adopt existing directories. A first full run
exposed those obsolete cross-backend fixture assumptions; edits during that run also
allowed workspace compilation to invalidate anonymous-class outputs. Final affected
and full verification run with sources frozen, and both pass. No failure is deferred.

`cancellationWhileWaitingForStorePreventsPublication` holds Store until the child
writer is observably blocked acquiring it, then cancels its parent before releasing
the monitor. It protects the final eligibility check independently of notification
arrival. No published discard operation/caller or engine store registry remains.
No commit or sync is performed. Pre-existing ticket and research inputs remain intact.
