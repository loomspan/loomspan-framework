# Session resource storage testing plan

## Change Summary

Session-owned lazy storage, irreversible publication/abandonment under Store, asynchronous safe incomplete reclamation and session-long published capacity replace the engine store registry and published-file discard. Production machinery required for verification is limited to package-local no-op hooks at final authorization boundaries and physical-operation completion if existing I/O seams cannot express those schedules. Hooks do not supply authority, alter production scheduling or execute application callbacks; they remain internal test seams.

## Impacted Areas

`LoomspanSession`, `LoomspanSessionRunner`, `SessionLocalVirtualFileSystem`, `ResourceOwner.Access`, `CapacityLedger`, storage unit tests and existing public binary-resource integration tests. Use `ScopedStorageFixture` and `TestExecutionBindings` for original mission identity; use real temporary files and fake delegate streams with latches for physical work. Use real parent/child lifecycle cancellation, not thread-local replacement authority.

## Risk Assessment

Highest risks are admission after completion, an abandonment race reversing authorization, deletion while destination I/O is active, double settlement, stale writers removing replacement claims and accounting under filesystem locks. Protected paths: allowlisted public create/resolve/read signatures, captured original mission ownership, host wrapping/binding policy, inclusive budgets and isolation. Intentionally obsolete paths: published discard, engine map ownership, separate terminal listener and their tests. No historical trace fixtures or old/new dual behavior. Managed reader delivery/buffering and metadata simplification remain 40.12 scope; retain their current unaffected tests rather than requiring that future behavior here.

## Existing Test Coverage

`SessionResourceLifecycleTest` already blocks close, prepublication, callbacks, caller source and active writes; checks producer cancellation, bounded runner return, unrelated files and failed cleanup. `SessionResourceCapacityTest` covers exact limits, slots, active writers, partial writes, cleanup failures, overflow and idempotence; replace its discard transitions. `SessionHostResourceTest` covers nonreading registration, terminal engine recovery and no-directory host use. `BinaryResourceAdmissionIntegrationTest`, `BinaryResourceIsolationIntegrationTest`, `BinaryResourceWorkflowIntegrationTest` and `BinaryResourceLifecycleIntegrationTest` protect supported public workflows. Gaps are precise authorization winner, waiting for Store, completion versus first attachment/late host result/last physical operation, and session-long published charges.

## Bug Reproduction / Failing Test First

Add `authorizationWinsBeforeCancellationNotification` to `SessionResourceLifecycleTest` (unit with real local storage). Create with a child owner; pause immediately after its successful final eligibility decision while still inside Store and before registry update. Cancel the parent, allow the asynchronous abandonment notification to run or wait for Store, then resume publication. Assert one coherent published/owned entry, no incomplete deletion or released charge, creator has no restored authority and another active session mission can resolve the published content. On the current implementation, abandonment uses the destination monitor independently and can mark abandoned during the Store-held authorization gap, preventing publication. Use a package-local hook if needed; first confirm the failing assertion against the uncorrected synchronization. Timeout is a watchdog only, never the evidence for event ordering.

Also reproduce late-host admission with a host Resource whose getFilename blocks. Complete the session, release filename and assert registration rejection without registration/read/directory creation. Current `withResources` plus registry mutation is not an atomic admission fence; schedule a second pause before registry mutation if required to expose the gap reliably.

## Tests to Add/Update

### 1) Session attachment and completion races

- Type/location: unit, `SessionHostResourceTest`, `SessionResourceLifecycleTest`, and `LoomspanSessionTest` where direct attachment assertions are necessary.
- Proves: first registration/create versus completion yields only admitted-and-cleaned or rejected outcomes; no resurrection; repeated completion schedules/releases once. Lookup and reopen after completion fail. Last physical settlement concurrent with completion starts exactly one cleanup pass. Unused session/service/validation/deferred input remains storage-free; host-only use does not touch disk.
- Fixtures: latches around first admission, blocking host filename resource, read/open counters and cleanup completion hook. No sleeps or live external service.
- Surface: Application API, configuration behavior and internal implementation. Preserve public semantics; remove obsolete map/listener assertions.

### 2) Publication winner and ownership coherence

- Type/location: unit, `SessionResourceLifecycleTest`.
- Proves: cancel parent before final authorization (including while child waits for Store) prevents publication even when cleanup notification is deliberately delayed. Cancel immediately after successful authorization and before map updates permits publication. Both races leave logical access expired and mission cancellation unchanged. Simultaneous lookup never sees resource without ownership; abandonment does not release winning capacity; named retry remains claimed. Partial/failed/abandoned output cannot resolve.
- Fixtures: existing beforePublication and narrowly scoped before/after final-authorization hooks; capture Store monitor for waiting schedule through package-local test support if necessary. Pause abandonment notification outside Store to demonstrate authority independence. Count destination deletion and later capacity reuse through supported creation/session completion.
- Run cancellation/cutoff on another future while publication is paused and assert its completion before releasing publication, then release in finally. Avoid awaiting cleanup under a monitor it needs.
- Surface: current Application API behavior and internal authorization. No mission lock protocol or new authority.

### 3) Safe physical reclamation and stale callback fencing

- Type/location: parameterized unit, `SessionResourceLifecycleTest`.
- Proves: blocked callback and blocked caller source allow idle destination close/delete before callback/source returns, including delegate close throwing. Never close creation source. Active delegate write/flush/close/final verification postpones discard until that physical action returns. Repeated expiry notifications close, delete and settle once. After successful incomplete reclaim, same path is reusable while stale callback remains blocked; resume stale callback, catch its errors deliberately and attempt write/flush/close/return. It cannot publish, reserve replacement bytes or remove replacement path/claim.
- Fixtures: FilterOutputStream delegates and caller InputStream with latches, exact close/delete counters, ownership identity and temporary files; latch final verification through an internal hook if needed.
- Surface: internal lifecycle, public source ownership. Preserve existing reader tests without broadening to 40.12 delivery semantics.

### 4) Capacity through supported transitions

- Type/location: unit, `SessionResourceCapacityTest`; keep direct ledger overflow/idempotence tests.
- Proves: inclusive per-resource/session/engine limits and empty slots; active writers reserve slots/bytes; publishing retains charges after producer cancellation and last reader close; repeated same-session creation cannot reuse published path or exhausted slots. End session, await verified cleanup and use a new session to prove engine recovery. In-session failed creation with successful cleanup restores same path, slot and bytes. Failed partial deletion retains measured actual bytes and is never retried at terminal cleanup; toggle failure off before session completion and assert delete count still one.
- Rewrite every `vfs.discard` call; no replacement release helper or reflection-based release. For failed-write recovery use separate fixtures/scenarios to prove empty-slot reuse and full-byte reuse without freeing published empty files.
- Fixtures: current capacity fixture, temporary files, failing partial delegate, close and deletion seams, latches for actual reclamation rather than arbitrary polling.
- Surface: configuration budgets/internal ledger. Intentional removal of published release, no compatibility fallback.

### 5) Terminal deletion and isolation

- Type/location: unit, `SessionResourceLifecycleTest`, `SessionResourceCapacityTest`, `SessionHostResourceTest`.
- Proves: success/failure/cancellation all fence immediately and asynchronously reclaim after pending work. Pause terminal delete; another session can allocate only remaining engine capacity and never waits for an accounting lock. Release delete then prove capacity reuse. Identical relative paths in separate sessions do not conflict. Two engines sharing a root do not adopt/delete each other's storage, shared parents, pre-existing directories, unrelated files, link targets or traces. One deletion failure warns and continues to later entries, preserves original invocation result/cause and retains engine charges. No terminal retry for incomplete discard failure.
- Fixtures: sentinel trees, owned identity replacement, link fixtures where supported, captured logger/primary exception, blocked deletion. Platform-specific link inability is reported explicitly; use existing containment tests as complementary evidence, never silently pass a skipped boundary.
- Surface: host configuration, ephemeral diagnostics, internal isolation. Preserve exact diagnostic causes/content; do not introduce sanitization.

### 6) Public and documentation boundaries

- Type/location: existing public binary-resource suites and `LoomspanPublicSurfaceArchitectureTest`.
- Proves: callable/executor create/resolve composition, cross-session and foreign-handle rejection, nonreading deferred admission, shutdown cutoff and no internal types/new SPI in public signatures. No Java-to-Go boundary or compatibility marker changes.
- Documentation evidence: winner tests support Java skills and API lifecycle claims; capacity/terminal tests support execution-limits and README lifetime/reclamation claims; host/admission tests support lazy/nonreading claims. Update the skill-authoring README coverage anchors to actual test names. Guidance is version-aligned; current ownership/quota claims are aligned, broad discard wording needs narrowing to the implemented incomplete/terminal paths. No prose-only tests.

## How to Run

From the Windows repository root with the repository Java toolchain and Maven wrapper:

1. `./mvnw.cmd "-Dtest=LoomspanSessionTest,MissionLifecycleTest,SessionResourceLifecycleTest,SessionResourceCapacityTest,SessionHostResourceTest,InvocationSkillResourcesTest,LoomspanPublicSurfaceArchitectureTest" test`
2. `./mvnw.cmd "-Dtest=BinaryResourceAdmissionIntegrationTest,BinaryResourceIsolationIntegrationTest,BinaryResourceWorkflowIntegrationTest,BinaryResourceLifecycleIntegrationTest,ExecutorResourceIntegrationTest,CallableResourceIntegrationTest,JavaResourceBindingTest" test`
3. `./mvnw.cmd verify`
4. `rg -n 'vfs\.discard\(|public void discard\(' src/main src/test` must find no published-release operation or callers. Incomplete discard remains allowed.

No hosted provider credentials are required by these local deterministic cases. Use existing Maven configuration rather than inventing profiles. Record an unavailable toolchain/dependency or unrelated regression with command and actual outcome; do not mark an unrun suite passed. This planning stage runs no tests and makes no verification claim.

## Exit Criteria

- [x] Demonstrate the authorization-race red test on old synchronization, then pass it with corrected implementation.
- [x] All acceptance criteria map to the cases above and affected suites plus architecture and verify pass.
- [x] Cleanup assertions await specific physical completion; tests fail on lost cleanup/double release without relying on sleep timing.
- [x] Protected public paths and policy remain; obsolete published release/map/listener machinery and old expectations are absent.
- [x] Documentation states only tested current semantics in present tense, with no ticket/change references or migration guidance.
- [x] Any environment block, expected failure or deferred integration is recorded with its owning scope; none is assumed in advance.

No optional developer observation is required for correctness. Indefinitely blocked physical I/O and engine-lifetime failed-deletion charges are accepted limitations, not missing tests or remediation gates.

## Executed verification

Final affected/architecture run: 140 tests, zero failures/errors, two explicit
Windows link-privilege skips. Public binary integration/lifecycle/architecture:
54 tests, zero failures/errors/skips. Final full verify: 2,726 tests, zero
failures/errors, three explicit link-privilege skips (`SessionResourceStorageTest`
and `StartupSkillPathTest`). Symbolic-link schedules remain platform-unexecuted;
containment, identity replacement and non-adoption tests pass. The independent
abandonment-monitor reconstruction fails the authorized-winner regression, and
restored Store arbitration passes both final focused and full verification.
