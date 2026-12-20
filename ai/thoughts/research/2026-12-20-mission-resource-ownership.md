---
date: 2026-12-20T01:13:33-08:00
researcher: GPT-6
git_commit: aec0c97e5102857af8ea806150cc8530900d0934
branch: main
repository: loomspan-framework
topic: "Mission ownership and binary resource lifetime"
tags: [research, codebase, mission-lifecycle, binary-resources, vfs]
status: complete
last_updated: 2026-12-20
last_updated_by: GPT-6
---

# Research: Mission ownership and binary resource lifetime

**Date:** 2026-12-20T01:13:33-08:00
**Researcher:** GPT-6
**Git Commit:** aec0c97e5102857af8ea806150cc8530900d0934
**Branch:** main
**Repository:** loomspan-framework

## Research Question

Map current lifecycle authority, execution bindings, resource callers, storage, tests and documentation for `loomspan-pr-40.10-mission-resource-ownership.md`. The ticket governs removal of independent resource authority and binding lifetime, with session storage/publication and read-delivery integrations assigned to 40.11 and 40.12. This document describes the checkout; the ticket and agreed simplification decisions define the requested outcome.

## Summary

`MissionLifecycle` already owns immutable mission ancestry, cancellation observations, framework cutoff, owning-work return, parallel accounting and physical completion. Resources currently use a separate `ResourceInvocation` hierarchy assembled whenever `ExecutionBindingScope` installs a binding. The service captures this resource invocation, and handles, readers and destinations refer to it after leaving the supplying thread.

Every binding creates a resource invocation and subscriptions, even for text-only work; binding exit closes it. `owningReturned()` currently participates in physical accounting rather than resource eligibility. Session lifetime is another resource invocation. Outstanding resources are registered as invocation listeners rather than in a session-local owner inventory.

The standard worker and step-loop worker already signal owning return. Java result conversion and executor result publication run inside owning work, before that signal. Frame completion, diagnostic grace and physical retirement are separate existing boundaries.

## Detailed Findings

### Mission authority and completion

- `src/main/java/ai/loomspan/internal/core/MissionContext.java:27` holds final session and parent fields; construction rejects a parent from another session. `parent()` provides the existing ancestry.
- `src/main/java/ai/loomspan/internal/core/MissionLifecycle.java:38` has volatile lifecycle state, but also allocates a separate `resourceAuthority`; `resourceAuthorities()` builds a root-to-leaf list from the mission ancestry. Resources thus have a parallel hierarchy even though their ordering is derived from the real missions.
- `MissionLifecycle.java:148` implements `isCancelled()` by walking missions and reading atomic primary cancellation/framework cutoff state. Normal return does not fabricate cancellation. `state()` takes the mission lock; it is distinct from this nonblocking observation path.
- `MissionLifecycle.java:55` declares `owningReturned` as an ordinary boolean. `owningReturned()` at line 186 sets it under the existing lock, signals waiters and dispatches a ready physical-completion callback after unlock. It does not currently close resource authority.
- `beginCancellation()` at line 315 closes resource authority within its ancestry-locked action before publishing the primary cause and CANCELLING state, recording failure and signaling. `closeLocked()` at line 596 closes resource authority before CLOSED. `frameworkCutoff()` at line 562 also closes it before publishing the framework fence; its remaining signaling uses `tryLock` and concurrent future collections.
- `taskReturned()` at line 298 updates one admitted task, not the owning-work return flag. `allPhysicalWorkReturnedLocked()` at line 590 checks owning and started-task accounting. `onPhysicalCompletion()` at line 61 additionally requires CLOSED and serves generation retirement; it is not an owning-return notification.
- Existing cancellation write grace is 250 ms. `writableWhileLocked()` permits writes until CLOSED/framework cutoff, while new-work admission requires OPEN across ancestry. Resource expiry and diagnostic write admission are therefore separate concepts in the existing source.

### Binding and session allocation

- `src/main/java/ai/loomspan/internal/core/ExecutionBindingScope.java:11` declares CURRENT and RESOURCES thread locals. `requireResources(session)` checks the current session and returns RESOURCES.
- `scoped()` at line 65 creates a new authority list containing the session lifetime and every mission resource authority, creates `ResourceInvocation`, installs both holders, then closes resources on exit and restores both holders. Rebinding the same mission creates a different resource lifetime. Setup does not depend on resource use.
- `src/main/java/ai/loomspan/internal/core/LoomspanSession.java:39` eagerly allocates a session `ResourceInvocation`. `LoomspanSessionRunner.completeSession()` at line 428 closes it before finalizing the session trace. No lazy session store attachment exists here.
- Session-only bindings currently participate in resource setup too. `TestExecutionBindings` supplies session and mission fixtures; focused resource tests also directly instantiate and close resource invocations.

### Resource invocation, readers and destinations

- `src/main/java/ai/loomspan/internal/vfs/ResourceInvocation.java:8` combines a volatile revoked flag, copied authorities, revocation listeners, recursive checks, recursive monitor acquisition for `commit()`, reader wrapping and physical operation accounting.
- Construction subscribes to each authority. `close()` marks revoked under its monitor, snapshots listeners, unsubscribes ancestry and executes notifications synchronously outside that invocation monitor. Recursive checks can reject a child before its own listener has run.
- `Access` counts delegate operations and schedules close on a virtual thread once closing is requested and operations reach zero. Explicit ordinary close can execute synchronously when idle. Registration checks expiry after installing a listener, so a delegate opened late receives a close request rather than usable access.
- `track()` authorizes each operation, reads into scratch memory and checks `commit()` before copying bytes to the caller. Skip/available/reset also check after delegate completion. This is the current read-delivery contract, with simplification work assigned to 40.12.
- `src/main/java/ai/loomspan/internal/vfs/StoredResource.java:18` builds views with captured invocation ownership and shared content/digest state. Metadata methods check captured authority; digest/length completion currently uses invocation commit. Opening delegates goes through `invocation.track()`. Identity-only descriptions and unsupported file/URI operations are separate from content admission.
- `SessionLocalVirtualFileSystem.CountingDestination` at line 461 keeps an invocation, `Access`, a revocation callback, callback closure, physical closure, finalization, abandonment and publication state. It registers both physical-close and abandon actions with the invocation. Finalization uses authority commit and destination synchronization. Writer writes/flushes authorize through the captured invocation; a callback-retained writer rejects writes after close.
- These registrations are per invocation. There is no session-local collection of owner-associated outstanding readers and destinations and no lifecycle-triggered session traversal in the checkout.

### Services and callers

- `src/main/java/ai/loomspan/internal/vfs/InvocationSkillResources.java:7` is a lightweight service holding VFS, session and resource invocation. Construction creates no store. Operations retain captured authority across threads, independent of subsequent ambient binding. Resolve also checks the session lifetime.
- `src/main/java/ai/loomspan/internal/vfs/DefaultRefResolver.java:18` supplies this service using `ExecutionBindingScope.requireResources(session)`. It prepares executor resource inputs before application invocation, including host registration and marked transformed references. Retrieving the service does not allocate storage, but the enclosing binding already allocates authority/subscriptions.
- `src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java:172` submits Java work through `MissionWorkExecutor`. Executor input preparation, transform, invocation, diagnostic closure and `publishExecutorResult()` all run within its work lambda. Every executor receives `refResolver.resources(session)` even for text-only input.
- `src/main/java/ai/loomspan/api/extensions/v1/SkillExecutorInvocation.java:58` returns a previously supplied service; the getter introduces no registration.
- `src/main/java/ai/loomspan/internal/core/SkillMethodBeanPostProcessor.java:358` injects `SkillResources` into callable Java methods, excluding it from business argument binding. Its invocation wrapper closes opened parameter streams in finally, including binding failure.
- `src/main/java/ai/loomspan/internal/core/JavaResourceInputBinder.java:140` opens ordinary host resources and wraps them with the ambient resource invocation even when no service was requested and no file was stored. Managed handles already track readers. Direct supplied stream parameters join the parameter cleanup list. These paths establish why tracking includes work before service retrieval.
- `src/main/java/ai/loomspan/internal/core/JavaSkillInvoker.java:22` invokes the application method and then converts direct resources to references or serializes structured results. Return from the application method therefore precedes return from owning work.
- `src/main/java/ai/loomspan/internal/runtime/MissionWorkExecutor.java:46` installs the captured binding and calls `owningReturned()` in worker finally. `src/main/java/ai/loomspan/internal/runtime/step/StepLoopMissionExecutionEngine.java:255` supplies the matching return signal for the step-loop engine. Standard execution uses the shared worker. Scope teardown happens after the owning-return finally in these workers.

### Storage boundary and subsequent-ticket scope

- `src/main/java/ai/loomspan/internal/vfs/SessionLocalVirtualFileSystem.java:21` keeps an engine-wide identity map of sessions to stores. The store holds publication/ownership maps, pending operations, terminal state, initialization synchronization and capacity balance.
- Resolve at line 47 accepts a captured invocation, admits temporary pending work through session authority and returns a view. `resolveHandle()` at line 76 verifies shared content identity and both old/new captured authorities. Host registration at line 86 records repeatable host input without copying bytes.
- `resources()` at line 73 only creates a service. `create()` at line 123 creates a store on actual use and subscribes terminal cleanup to session lifetime. Storage directory initialization remains lazy relative to host registration.
- Publication currently nests session/invocation authority commits outside a store-synchronized registry update. Abandonment/publication outcome state additionally synchronizes the destination. Ticket 40.11 governs the agreed single store-monitor outcome and session attachment; 40.10 still must retain immediate authorization fencing while replacing authority mechanics.
- Terminal cleanup marks the store terminal and schedules cleanup only when pending physical operations reach zero. Physical reader closure and destination completion settle pending work. Published content is session-owned and accessible through another valid view; expiry of a producer view does not erase published content.
- `discard()` currently explicitly removes published owned files. Its removal is assigned to subsequent storage work, alongside publication/reclamation decisions; it is not evidence of a public supported API.

## Tests, Fixtures and Verified Repository Usage

| Current executable anchor | What the source asserts |
| --- | --- |
| `SessionResourceLifecycleTest:26`, `sharedAuthorityFencesPublicationWhileRevocationNotificationsAreStillRunning` | Direct manufactured authority hierarchy rejects a child check/commit while a parent notification blocks. This assertion is explicitly carried into real mission ownership by the ticket. |
| `SessionResourceLifecycleTest:109`, `nestedScopeExitRestoresParentAndExpiresChildView` | Nested binding of the SAME mission expires the inner view while the outer remains usable; this is a current fixture expectation superseded by the ticket. |
| `SessionResourceLifecycleTest:51` | Cancellation during open, close or prepublication prevents publication and eventually closes/deletes once. |
| `SessionResourceLifecycleTest:208` | In-flight reader delivery is suppressed after revocation; 40.12 owns the agreed delivery-contract work. |
| `SessionResourceLifecycleTest:243`, `:376`, `:386` | Blocking one physical close does not delay other streams; idle callback cancellation reclaims destinations; admitted write activity delays safe discard. |
| `SessionResourceLifecycleTest:264`, `:481`, `:494` | Another invocation can read published content; completed session rejects retained binding use; producer view expiry preserves consumer access. |
| `InvocationSkillResourcesTest:12` | Service use from a helper, retained writer rejection, independent readers, caller-owned source, foreign/expired handle rejection; fixtures create authorities explicitly. |
| `JavaResourceBindingTest`, `CallableResourceIntegrationTest` | Callable service injection, nested typed resource binding, parameter cleanup and Java result forms. |
| `ExecutorResourceIntegrationTest`, `ExecutorInputTransformIntegrationTest`, `SharedJavaDiscoveryInvocationTest` | Executor service delivery, preparation and transformed reference handoff, common Java conversion. |
| `BinaryResourceLifecycleIntegrationTest`, `BinaryResourceModelWorkflowIntegrationTest`, `BinaryResourceWorkflowIntegrationTest` | Both Java roles, cancellation/shutdown and actual model attachment workflows. |
| `MissionLifecycleTest`, `FrameworkExecutionLifecycleTest` | Existing cancellation grace, ancestry write fencing, deadlines, blocked trace/shutdown paths and retained generation retirement until started work returns. |
| `TestExecutionBindings`, `TestLoomspanSessions` | Shared test construction; binding exit and direct resource-authority closure are existing fixture mechanisms. |

No tests are executed in this research step. These entries describe inspected sources and assertions, not passing verification claims.

## Contract and Exposure Inventory

| Category | Existing exposure and evidence |
| --- | --- |
| Application API | `SkillResources`, `SkillResource`, `ResourceWriter`, v1 `SkillExecutorInvocation` and its `resources()` getter are deliberately allowlisted in `src/test/java/ai/loomspan/architecture/LoomspanPublicSurfaceArchitectureTest.java`. Their signatures and consumer behavior are protected; ticket intent retains injection/getter and closes API expansion. |
| Supported SPI | No supported SPI exists. Public internal constructors/interfaces and VFS/resolver types are implementation details under repository policy. |
| Configuration and manifest contracts | `LoomspanProperties.Resources` and auto-configuration provide directory/capacity properties; resource schema annotations and executor transforms route input preparation. The ticket leaves unrelated admission and Java binding policy unchanged. |
| Persisted or serialized contracts | Resource reference strings, converted Java results and model attachments cross serialization boundaries. No new schema or protocol marker is specified by this lifecycle ticket. Source inspection identifies no Console REST/SSE/acquisition/problem/NDJSON structural change in the requested ownership integration. |
| Ephemeral diagnostic formats | Mission failure recording and executor diagnostics use existing write-grace/cleanup paths. Resource-free failure recording currently encounters binding setup. Diagnostic fidelity and existing recording lifetime are retained requirements. |
| Internal or accidentally exposed implementation | `MissionLifecycle`, `ExecutionBindingScope`, `ResourceInvocation`, VFS, resolver interfaces, service implementation, stored views and their constructors are internal despite public modifiers. Existing tests demonstrate behavior, not supported extension contracts. |

`LoomspanAutoConfiguration.java:256` wires the internal VFS from resource properties and line 265 wires `DefaultRefResolver`; the resource bean definitions do not establish an application bean replacement contract. Resource tests call internal constructors directly; supported consumer integration tests exercise injection and the v1 getter. No compatibility shim is authorized for removed internal authority machinery. This is an explicit ticket/user decision, rather than an inference from technical exposure.

## Documentation and Skill Assessment

The checkout's `agent-skills/loomspan-docs/SKILL.md` is consulted as the documentation router after production-path research. Its Java API index, skill-authoring index, source-verification protocol and `references/java-api/java-skills.md` establish resource author-facing coverage. The bundled skill and source share this checkout, with no installed-version mismatch used for claims.

Drift classification: **aligned** for the current documented captured helper-thread service, caller-owned source, callback-only output, expiry at invocation scope and fresh same-session resolution. Current binding-scoped behavior has direct test coverage. The ticket deliberately changes the owner/expiry boundary; this research does not classify that approved change as an unexplained framework defect.

Author-facing impact exists because authors need to know the original mission governs retained services/handles and owning-work return can follow application method return. Current coverage locations include `README.md:303`, public resource Javadocs, Java API `java-skills.md:340`, the invocation-resource rows of both knowledge-set indexes, and resource sections of `skill-authoring/executor-skills.md`, `input-contracts.md`, and `standard-schemas.md`. The ticket explicitly includes the binary-resource design document. Native present-tense product descriptions are required; tracking and deferred integration notes belong under `ai/thoughts`.

## Architecture Documentation

The existing architecture separates execution identity, mission state, branch diagnostics, physical accounting and session storage, but binding constructs an additional resource lifetime and authority chain. Captured services already support non-ambient use. Managed physical work uses per-delegate operation counters and virtual-thread closure; session terminal deletion waits on pending work. Those facts locate the mechanisms involved in the agreed lifecycle integration without requiring a new public extension surface.

## Historical Context and Related Research

- `ai/thoughts/future/binary-resource-simplifications.md`: decisions 1–3 and integrations A/B/E explicitly govern this ticket; they reuse mission ownership and existing return signaling, remove binding lifetime, and permit asynchronous session traversal that revisits siblings.
- `ai/thoughts/future/binary-resources.md`: original design and documentation target; superseded lifecycle portions do not override agreed simplifications.
- `ai/thoughts/tickets/loomspan-pr-40.3-resource-lifecycle.md` and `loomspan-pr-40.9-binary-resource-verification.md`: earlier expectations referenced by the ticket; the explicit supersession applies only to agreed areas.
- `loomspan-pr-40.11-session-resource-storage.md` and `loomspan-pr-40.12-managed-resource-reads.md`: subsequent ownership boundaries for lazy session store/publication/reclamation and read/metadata delivery.

The starting checkout has four untracked supplied artifacts: the simplification document and tickets 40.10–40.12. They are inputs to preserve. No production changes or unrelated tracked edits exist at research start.

## Metadata Collection

`bash ai/scripts/spec_metadata.sh` is attempted with the Windows bash shim and fails with `Bash/E_ACCESSDENIED`. The Git for Windows Bash alternative also fails during MSYS named-object initialization with `0xC0000022`. Metadata above is collected through native `git rev-parse HEAD`, `git branch --show-current`, `Get-Date -Format o` and the workspace path. This environmental limitation does not prevent source research; no build or test result is inferred.

## Open Questions

No developer decision remains for the researched scope. The planning step must explicitly allocate any temporary integration breakage to 40.11/40.12 and distinguish the required 40.10 immediate-authorization invariant from those later physical publication and delivery contracts. No future implementation choice is presented here as current behavior.
