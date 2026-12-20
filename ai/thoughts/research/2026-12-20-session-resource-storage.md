---
date: 2026-12-20T01:40:40-08:00
researcher: GPT-6
git_commit: ab47443ea3b995fb8bc7eb8c246b0f4a201d1d99
branch: main
repository: loomspan-framework
topic: "Session resource storage, publication and reclamation"
tags: [research, codebase, vfs, session-lifecycle, binary-resources]
status: complete
last_updated: 2026-12-20
last_updated_by: GPT-6
---

# Research: Session resource storage, publication and reclamation

**Date:** 2026-12-20T01:40:40-08:00
**Researcher:** GPT-6
**Git Commit:** ab47443ea3b995fb8bc7eb8c246b0f4a201d1d99
**Branch:** main
**Repository:** loomspan-framework

## Research Question

Map the checked-out implementation, contracts, tests and documentation for `ai/thoughts/tickets/loomspan-pr-40.11-session-resource-storage.md`. The governing ticket covers lazy session attachment, irreversible destination publication or abandonment, asynchronous physical reclamation and removal of published-file discard. It leaves input admission and binding policy unchanged; managed reader delivery and metadata simplification belong to 40.12.

## Summary

Mission resource authorization now comes from `MissionLifecycle.resourcesEligible()`, including session completion and ancestor expiry. Session-local cleanup notifications are asynchronous. `LoomspanSessionRunner.completeSession` already ends resource admission before trace finalization.

The VFS still owns an identity map from sessions to stores and registers a separate session-completion action. Creation closes and verifies its destination before publication, but registry mutation and destination outcome state use different monitors. Final mission authorization currently occurs both before and inside the store monitor; the destination can independently become abandoned between those operations. Physical operation accounting and asynchronous incomplete discard already exist.

Published-file discard has no production caller. The capacity tests use it for release transitions. Cleanup owns file identity and containment verification and retains engine charges on unreclaimed bytes. This research is descriptive; the ticket and accepted decisions govern the intended contract.

## Detailed Findings

### Mission eligibility and session admission

- `src/main/java/ai/loomspan/internal/core/MissionLifecycle.java:155` implements lock-free `resourcesEligible()`. It rejects completed sessions and walks original mission ancestry, rejecting owning return, non-OPEN state, primary cancellation cause or framework cutoff. It acquires no store or mission locks.
- `src/main/java/ai/loomspan/internal/vfs/ResourceOwner.java:9` captures an immutable mission. `requireActive()` delegates to that decision. `commit()` currently performs a check followed by the action; it is not an authorization transaction or lock.
- `src/main/java/ai/loomspan/internal/core/LoomspanSession.java:39` holds a volatile completed flag and a lazily allocated identity map of cleanup actions to mission owners. `withResources()` checks the flag before running its action without serializing it against completion.
- `registerResourceCleanup()` installs under the session monitor, then rechecks eligibility and schedules an already-expired action on a virtual thread. `requestResourceCleanup()` snapshots registrations asynchronously and dispatches eligible cleanup actions independently. These notifications do not decide logical eligibility.
- `LoomspanSession.java:73` sets completed permanently and requests cleanup; repeated completion can request notifications again. No attached store exists on the session at this revision.
- `src/main/java/ai/loomspan/internal/core/LoomspanSessionRunner.java:428` calls `session.completeResources()` before `finalizeSessionTrace()`. It preserves an existing failure when trace finalization also fails. This entry point does not create storage for unused sessions.

### Storage registry and registration

- `src/main/java/ai/loomspan/internal/vfs/SessionLocalVirtualFileSystem.java:21` owns a synchronized identity map. Each Store holds directory identities, an initialization monitor, pending count, terminal/cleanup flags, completion action, published map, path claims, owned entries and session capacity balance.
- `resources()` at line 74 constructs a service only. `InvocationSkillResources` captures VFS, session and original owner; operations retain that authority across helper threads. Resolve checks owner and session before accepting text or a framework handle.
- `register()` at line 85 validates host wrapping and calls host `getFilename()` before its session wrapper and store monitor. The late path then creates or obtains a Store, claims a generated identity, records an opener without reading content and observes completion. Host registrations create no physical directory and consume no ledger receipt.
- `VirtualFileSystem.validateWrapping()` rejects `InputStreamResource` subclasses and resources reporting open, with a field-specific validation issue. This is registration policy, distinct from content reads or storage ownership.
- Resolve at line 47 obtains a published entry under the store monitor, joins pending accounting through `withResources`, verifies framework file containment, checks the owner again and returns a fresh view. Resolve-handle checks registration and shared content identity to reject foreign or stale handles.
- First create at line 126 increments pending before initialization and completion observation. Store initialization and parent creation use `store.initialization`; file I/O occurs outside the registry monitor. Directory creation never adopts an existing session directory.

### Creation and destination outcomes

- `SessionLocalVirtualFileSystem.java:138` claims the relative path under the Store monitor, then claims a slot from the ledger outside that monitor. Named collisions fail; unnamed identities can be regenerated.
- It creates a new destination with `CREATE_NEW`, `WRITE` and `NOFOLLOW_LINKS`, captures ownership identity, constructs CountingDestination, and transfers pending responsibility to its discard/publication path.
- The callback runs in try-with-resources. `output.failure` prevents publication even when application code catches a write error. After normal close, `beginFinalization()` protects physical verification from incomplete discard. `beforePublication`, containment verification, file identity comparison and resource construction precede registry publication.
- At line 187 publication runs through session and owner wrappers, takes the Store monitor, checks owner activity again, calls destination `published()`, then records both published content and Owned receipt/path identity under that same Store monitor. The outer owner wrapper is an earlier additional eligibility check; it is not a lock held through publication.
- CountingDestination at line 461 tracks closed, physicallyClosed, abandoned, published, discardScheduled and finalizing state. Its state synchronization uses the destination monitor. `published()` rejects abandoned or not physically closed outputs, marks published, drops the discard callback and removes its owner cleanup notification.
- `abandon()` only changes an unpublished destination, requests physical close and schedules incomplete discard when physical closure has completed and finalization is idle. Thus a cleanup notification currently participates through a different monitor from the registry.
- Writes join `ResourceOwner.Access` before reservation and delegate writes. They check eligibility again afterward and then update digest/count. Flush similarly tracks physical work. A callback can remain blocked without counting as active delegate I/O.
- Before a CountingDestination exists, raw-open failure cleanup closes the raw stream asynchronously and discards the incomplete destination. Failed slot claim removes the path claim. Caller-provided input streams use `source.transferTo(destination)` and are never closed by this creation path.

### Physical closure and pending accounting

- `ResourceOwner.java:24` defines local Access bookkeeping: operation count, closing and scheduled flags. Entry checks authority and rejects closing streams. A close request waits only in local state for active operations to leave, then starts delegate close asynchronously.
- Explicit ordinary close may execute the delegate synchronously when idle. Asynchronous close reports IOException to its failure consumer and runs after-close in finally. CountingDestination records asynchronous close failure and its physical-close callback still enables safe discard.
- Incomplete discard executes once per destination through `discardScheduled`. Its completion settles Store.pending independently of callback return and invokes a package-local test hook. Finalization postpones discard until its local counter falls to zero.
- Framework-owned opened readers increment pending before physical open. Their wrapper settles pending once when closed; ResourceOwner tracking supplies mission-driven asynchronous close. Reader delivery buffering and post-read checks still exist and are assigned to 40.12.

### Reclamation, containment and accounting

- `SessionLocalVirtualFileSystem.java:226` observes session completion through a stored callback. Termination marks the store terminal; scheduling requires terminal, pending zero and cleanup not previously scheduled. Cleanup runs on a virtual thread.
- Cleanup snapshots owned entries, arbitrates entry removal under Store and Owned monitors, reclaims each independently and warns on IOException/RuntimeException. It then removes owned directories deepest first, clears all maps, removes the engine identity-map entry and unregisters the completion action.
- Reclaim verifies parent containment, path chain and ownership identity before deletion. Verified absence also counts as reclamation. It releases the ledger receipt only after deletion or verified absence.
- `discardIncomplete()` releases the path claim after successful reclaim. On failure it retains the claim, attempts to measure retained file size using matching ownership, reconciles reserved bytes downward and warns; it does not add the failed incomplete file to the owned publication map for terminal retry.
- Public internal `discard()` at line 325 explicitly reclaims one published owned file, serializes with terminal cleanup using Owned, then removes its publication and claim. `rg` finds all calls in `SessionResourceCapacityTest`; none in production.
- `src/main/java/ai/loomspan/internal/vfs/CapacityLedger.java:4` maintains engine bytes plus per-store bytes and slots. Claims reserve slots, writes reserve bytes before I/O, reconciliation only lowers reservation, release is idempotent, and overflow checks precede addition. No filesystem work occurs under its synchronized methods.
- Directory verification rejects symbolic links/other redirection, changed session-directory identity and real-path escapes. Shared namespace/root parents are not in the owned-directory deletion set.

## Tests, Fixtures and Verified Usage

- `SessionResourceLifecycleTest:90` pauses physical close or prepublication and cancels the mission or ends the session; its current assertions require no publication and one eventual delete.
- `SessionResourceLifecycleTest:212` blocks a caller-owned source and checks idle destination deletion while retaining caller source ownership.
- `SessionResourceLifecycleTest:309` establishes that a published resource remains resolvable by another invocation after producer cancellation.
- `SessionResourceLifecycleTest:330` exercises runner completion and bounded return while deletion blocks. Lines 363 and 387 cover unrelated content preservation and one failed terminal deletion without retry while another entry is reclaimed.
- `SessionResourceLifecycleTest:421` and shared helper at 439 distinguish blocked callbacks, failed asynchronous close and active delegate writes. The helper asserts close/delete once and same-path reuse while the stale callback is still outstanding.
- `SessionResourceCapacityTest:26` tests inclusive independent byte limits. Other methods cover empty slots, concurrent active writers, partial writes with failed deletion, overflow/idempotent ledger release, failed callback/source/flush/close cleanup and pending deletion without an accounting lock held across I/O. Existing published discard transitions are confined to this class.
- `SessionHostResourceTest:46` covers nonreading registration and lazy digest reuse; lines 192 and 212 cover terminal engine-capacity recovery and host-only cleanup without directories while preserving originals.
- `ScopedStorageFixture` and `TestExecutionBindings` supply internal test execution context; production services still capture original mission ownership.
- Related public workflows are covered by `BinaryResourceAdmissionIntegrationTest`, `BinaryResourceIsolationIntegrationTest`, `BinaryResourceWorkflowIntegrationTest` and `BinaryResourceLifecycleIntegrationTest`. No test execution was required or performed during this research.

## Surface Inventory and Architecture Documentation

| Category | Existing exposure and evidence |
| --- | --- |
| Application API | `SkillResources`, `SkillResource`, `ResourceWriter` and executor invocation's resources getter are allowlisted by `LoomspanPublicSurfaceArchitectureTest`. They expose creation/resolution and content access, with no supported discard or registration operation. |
| Supported SPI | None. Internal VFS interfaces, constructors and overridable package-local I/O test seams do not establish an SPI. |
| Configuration and manifest contracts | `loomspan.resources.directory`, independent byte limits and slot limit are host configuration. Input resource/attachment schema markers, wrapping validation and binding remain outside this ticket's policy changes. |
| Persisted or serialized contracts | Session references are textual identities valid in an active session, without a durable file lookup or result lease. No durable resource index is implemented. |
| Ephemeral diagnostic formats | Resource failure messages and warning logs expose useful identities/causes. Trace finalization follows logical resource completion; no Console REST/SSE or NDJSON format change is specified by this storage work. |
| Internal or accidentally exposed implementation | VFS, Store, Owned, ResourceOwner, CapacityLedger, lifecycle callbacks, public constructors and discard are implementation machinery. Public Java modifiers do not make these supported consumer contracts. |

`LoomspanAutoConfiguration.java:256` builds one VFS bean from host resource settings and injects it into resolver consumers. Its Spring bean visibility is integration machinery rather than supported replacement API. Engine capacity is consequently shared by sessions using that backend, not by independent backend instances sharing a filesystem root.

## Documentation Evidence and Drift Classification

The in-repository `agent-skills/loomspan-docs/SKILL.md` was used as the documentation router after source inventory. Its skill-authoring and java-api indices and source-verification protocol were consulted, followed by execution-limits and the Java skills binary resource guidance. These documents come from the same checkout; no installed external revision was substituted.

**Aligned:** README binary-resource guidance and `references/java-api/java-skills.md` describe captured mission ownership, lazy storage-free service retrieval, session-scoped reference availability, nonreading host preparation and caller-owned sources. `references/skill-authoring/execution-limits.md` matches inclusive accounting, host exemptions, pre-write reservations, asynchronous cleanup, failed deletion charges and preservation of unrelated entries.

**Documentation coverage boundary:** Existing guidance does not specify the ticket's precise single-monitor final-authorization winner, immutable publication versus abandonment outcome, or published path/slot lifetime without explicit discard. This is the requested behavior transition, not evidence of an unrelated framework defect. Resource-authoring impact exists because publication races and capacity/path lifetime are observable to producers and subsequent consumers. Native behavior guidance is present in README, the Java API topic, execution-limits, API Javadocs and `ai/thoughts/future/binary-resources.md`; the ticket requires coherent updates without migration narrative or ticket references.

## Historical Context and Related Research

- `ai/thoughts/future/binary-resource-simplifications.md` decisions 4 and 7A–7C govern the accepted publication winner, physical close, idle abandoned reclamation and published-discard removal. These are requirements rather than claims that every transition is implemented today.
- `ai/thoughts/research/2026-12-20-mission-resource-ownership.md` records the preceding revision before removal of ResourceInvocation/ResourceAuthority. Its old authority descriptions are historical; current executable evidence is ResourceOwner and MissionLifecycle.
- The 40.11 and 40.12 ticket files were already untracked on entry and are preserved. This step changes only this research artifact. No commit or sync is authorized for this step.

## Open Questions

No developer decision is required: the ticket explicitly defines the concurrency winner and accepted limitations. Planning must choose the concrete session attachment representation and local physical-state representation within those boundaries, and map deterministic tests to final authorization while waiting on the Store monitor, late host filename results, repeated completion and terminal last-operation races. Managed reader delivery and metadata expectations remain owned by 40.12.

## Research Execution Notes

The required metadata script was attempted with `C:/Program Files/Git/bin/bash.exe ai/scripts/spec_metadata.sh`; Git Bash failed to initialize its MSYS named object with access denied. Native PowerShell `Get-Date -Format o`, `git rev-parse HEAD` and `git branch --show-current` supplied the actual metadata above. The repository name follows the checkout directory. Source and test inspection remained read-only.
