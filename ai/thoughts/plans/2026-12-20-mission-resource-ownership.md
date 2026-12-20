# Mission resource ownership implementation plan

## Overview

Make the original mission the authority for resource operations. Binding installs execution identity only; asynchronous cleanup follows authority loss and does not determine it. This is the Full 6-Step Pipeline plan for ticket 40.10.

## Current State Analysis

`ExecutionBindingScope.java:11,65` maintains a second thread local, constructs resource ancestry and revokes resources on every scope exit. `MissionLifecycle.java:38,55,186` already owns ancestry and owning-return accounting but also maintains a parallel resource authority. `ResourceInvocation.java:8` combines authority, subscriptions, commit monitors and delegate accounting. `LoomspanSession.java:39` owns another invocation authority. `LoomspanSessionRunner.java:428` expires it before diagnostic finalization.

`InvocationSkillResources` captures an invocation, and `StoredResource`, the VFS destinations and `JavaResourceInputBinder` consume it. The standard worker and step-loop worker already signal owning return. Java application return precedes framework result conversion; replacing that boundary with method return would be incorrect. See the research artifact for the source/test inventory.

## Desired End State

Every operation consults its captured mission lifecycle, including real ancestry and session completion. A returned owning worker cannot start resource operations even if diagnostics or notification are blocked. A nested binding of the same mission has no lifetime effect. Cleanup examines only outstanding resources of that session, asks their owners about eligibility and closes/abandons expired entries independently of callbacks. Published content survives producer expiry for another authorized same-session consumer.

### Key discoveries

- `MissionLifecycle.isCancelled()` already observes ancestry without mission locks; resource eligibility additionally needs the existing owning-return state and terminal lifecycle state.
- `owningReturned()` and `taskReturned()` serve different accounting roles; only the former ends the owner's ordinary resource access.
- `ResourceInvocation.Access` already supplies physical operation accounting and asynchronous close; retain that responsibility locally while removing its authority model.
- `JavaResourceInputBinder` opens host readers before service retrieval. These readers must enter the same session-local owner inventory.

## What We're NOT Doing

No new API/SPI, thread local, dispatch-specific lifetime, per-ancestor subscription, polling, ancestry index, cleanup deadline or engine completion block. No Java binding-policy or one-shot adapter change. Store attachment, unified publication/abandonment outcome and explicit discard removal belong to 40.11. Read/metadata delivery simplification belongs to 40.12.

## Skill-Authoring Documentation Impact

**Impact: Affected.** Authors must know that the original mission governs retained services, handles and readers across threads, and that owning work includes framework conversion after the Java method returns.

- Update `README.md`, public resource Javadocs and v1 resource getter documentation, `agent-skills/loomspan-docs/references/java-api/java-skills.md`, both knowledge-set README resource coverage rows, and `references/skill-authoring/{executor-skills,input-contracts,standard-schemas}.md`.
- Update affected examples only where they imply binding-exit expiry; preserve supported injection and callback usage. Update `ai/thoughts/future/binary-resources.md` resource ownership sections.
- Supporting evidence: `MissionLifecycleTest`, `SessionResourceLifecycleTest`, `InvocationSkillResourcesTest`, callable/executor integration tests and binary model workflow tests.
- Coverage table update: required because ownership and expiry coverage changes. Keep existing provider limitations.
- LLM-first usability: use one owner term, explain expiry and helper behavior locally, route adjacent binding/schema details rather than duplicating them. Product prose uses native present tense without ticket references, comparisons, delivery promises or migration recipes.
- Drift classification: **aligned** for current captured helper use and binding-scoped fixtures; the ticket deliberately replaces that expiry boundary. The checked-out skill matches the source revision. Future documentation describes only verified implemented behavior.

## Contract and Compatibility Impact

| Surface | Impact and evidence | Treatment |
| --- | --- | --- |
| Application API | Allowlisted `SkillResources`, `SkillResource`, `ResourceWriter`, v1 invocation getter; ownership behavior changes | Preserve signatures, injection, getter, session isolation and callback-only output; document approved expiry change |
| Supported SPI | None; closed architecture allowlist | Add none |
| Configuration and manifests | Resource properties, schemas and transforms are unaffected | Preserve |
| Persisted or serialized contracts | Reference strings, converted results and attachments remain unchanged | Preserve syntax and result conversion |
| Ephemeral diagnostics | Existing cancellation grace, failure recording and physical retirement remain separate | Preserve current diagnostics and content fidelity |
| Internal implementation | Binding resource holder, invocation authority and direct-authority fixtures | Remove/update atomically; public modifiers do not protect them |

Evidence: repository API policy, `LoomspanPublicSurfaceArchitectureTest`, public resource integration tests, ticket decisions 1–3 and integrations A/B/E. In-repository consumers include resolver/VFS/handles, Java binder, lifecycle/session completion, test fixtures and routed documentation. Public-surface delta: none. **Shim decision: No shim**, as explicitly authorized. **Java-to-Go coordination: Not required**; no REST/SSE/acquisition/problem/NDJSON contract changes. **Pipeline notes alignment: Aligned** with destructive internal removal and sequential local commits; orchestrator owns commits and no sync occurs.

## Implementation Approach

Reuse mission lifecycle observation rather than introducing a replacement authority object. Retain only local physical I/O state. Use a lazy, session-owned outstanding-resource inventory independent of VFS store creation, so ordinary host binding readers can register without creating storage. Session completion must remain observable even if no inventory/store has ever existed; replace the current session authority with a narrow permanent session completion observation at the existing completion boundary. This is the minimum session cutoff prerequisite required here, not the storage attachment refactor assigned to 40.11. Do not treat trace finalization or a nullable store as proof of completion.

Alternative choices—leaving the binding authority, checking ambient identity on each operation, waiting for physical completion, or subscribing every ancestor—violate explicit decisions. Leaving the implementation unchanged retains the same-mission nested-scope defect and duplicate authority.

## Phase 1: Sole lifecycle decision and session notification

### Changes required

- In `MissionLifecycle`, make existing `owningReturned` cross-thread visible, preserve locked writes/signaling and expose a nonblocking resource-eligibility decision. Use real mission ancestry and already-published cancellation/cutoff/closed state; no duplicated mission expiration flag. Session completion is also denied. Do not reuse diagnostic-write admission.
- Remove mission resource authorities and ancestry copies. Existing transition paths publish loss of eligibility before requesting asynchronous session traversal, outside mission locks. Cancellation must become visible before potentially blocked failure recording. Framework cutoff must retain its lock-independent path.
- Add lazy session-local outstanding-reader/destination registration. Each entry carries the original owner and local close/abandon action, not revocation state. Snapshot under the inventory monitor; invoke cleanup requests outside it on asynchronous work. No cross-session search. Repeated requests are safe and siblings may be revisited.
- A registration race either appears in the snapshot or detects owner expiry after insertion and requests its own cleanup. Remove entries when physical work settles; do not retain completed resources indefinitely.
- At the existing `LoomspanSessionRunner.completeSession` boundary publish permanent session completion before requesting cleanup and before trace finalization. Remove session `ResourceInvocation` authority and adapt existing terminal store notification directly; retain current store ownership until 40.11.
- Preserve both engines' existing owning-return signals, generation retirement callback, task counters, grace, drain and cutoff. Do not add engine-specific resource cleanup finally blocks.

### Automated success criteria

- [x] Lifecycle tests prove immediate rejection with delayed traversal/trace work, correct owning-return vs task-return behavior and bounded cutoff with occupied locks.
- [x] Session lifecycle tests prove lazy registration, registration-race cleanup and sibling isolation.
- [x] Existing physical retirement/grace tests remain valid.

## Phase 2: Captured owners across all resource callers

### Changes required

- `ExecutionBindingScope`: remove `RESOURCES`, `requireResources` and setup/teardown. Keep only CURRENT installation/restoration and session nesting validation.
- `DefaultRefResolver`, `InvocationSkillResources`, VFS and `StoredResource`: pass/capture session and real mission. Supply the lightweight service without allocation of storage, inventory or lifetime; reject resource acquisition without a mission rather than manufacturing an owner for session-only bindings.
- Resource operations retain their original owner independent of the calling thread. Same-session reference resolution creates the requesting mission's own view; foreign and expired input handles remain rejected according to the current acceptance policy.
- Move delegate operation counters and exactly-once close bookkeeping out of `ResourceInvocation` into local managed I/O implementation. Register readers/destinations on actual use, including ordinary host readers opened by `JavaResourceInputBinder`. Late delegate open must close without handing usable access to the caller.
- Replace authority `commit` nesting with lifecycle authorization at the actual operation/final-publication boundary. In particular, check the captured mission inside the existing store publication monitor immediately before publication. An owner already expired before that check cannot publish even while notification is blocked. This necessary fence is in scope; full single-outcome store arbitration belongs to 40.11.
- Preserve current scratch-buffer/post-read and metadata completion behavior where feasible while replacing authority calls with lifecycle observations. Do not recreate authority monitors to promise read-delivery atomicity; 40.12 owns the definitive delivery contract.
- Delete `ResourceInvocation` and migrate every production/test caller. Fixtures create real parent/child/sibling missions and explicitly signal owning return or cancellation; scope exit is never simulated completion. Preserve callback writer closure and Java parameter cleanup.

### Automated success criteria

- [x] No resource authority holder/hierarchy/commit monitor remains, and bindings have no resource registration or teardown.
- [x] Resource suites cover captured helper access, idle cleanup, late open, repeated notification, child/parent/sibling behavior and publication fencing.
- [x] Callable/executor conversion and model attachment paths retain access for all owning work.
- [x] `LoomspanPublicSurfaceArchitectureTest` passes after production type changes.

## Phase 3: Native documentation and scoped verification

Update the documentation inventory above alongside the behavior and test evidence. Run the dedicated testing plan's affected suites and API architecture test. Record actual commands, failures and limitations in implementation execution notes. Keep unrelated regressions distinct. Do not claim unrun checks passed.

### Automated success criteria

- [x] Every changed authoring claim maps to focused source/test evidence; coverage rows accurately state current scope.
- [x] Documentation no longer describes same-mission binding exit as expiry or introduces a future-ticket promise.
- [x] Required affected suites execute and scoped failures are explained precisely.

## Testing Strategy

Use latch-controlled real mission fixtures for lifecycle/notification races, then public callable/executor and model workflow integration tests. See `2026-12-20-mission-resource-ownership-testing.md` for cases, commands and exit criteria. No production test hook may introduce a new authority or general event dispatcher; package-local test seams may delay cleanup scheduling or final authorization only.

## Performance Considerations

Text-only work and unused service retrieval allocate no resource inventory/store and perform no binding resource teardown. Session traversal is proportional to outstanding managed operations and may revisit siblings. Do not add deduplication machinery solely to avoid this accepted cost. Physical close can lag indefinitely; no shutdown wait is added.

## Migration Notes and Integration Boundaries

No migration or compatibility layer. Preserve supplied untracked inputs. The orchestrator creates the ticket's local commit.

- 40.11 owns moving the VFS store from its engine map onto the session, unifying publication/abandonment and reclamation accounting, and removing explicit published discard. Keep existing storage tests executable here; no preauthorized failure for storage isolation/capacity. Retain the immediate real-owner publication fence as a passing cross-ticket invariant.
- 40.12 owns entry/per-read admission semantics, metadata completion/cache simplification and final end-to-end integration. If authority removal makes an old strict post-revocation delivery assertion impossible without recreating removed locks, document the exact affected assertion and evidence as deferred to 40.12. Do not blanket-disable resource suites or defer operation-entry rejection, owner expiry or cleanup races.
- No expected failure is asserted in advance. Any intermediate failure/unrun check must be individually recorded with cause and owning ticket; unrelated regressions remain defects of this work.

## References

- Ticket: `ai/thoughts/tickets/loomspan-pr-40.10-mission-resource-ownership.md`
- Research: `ai/thoughts/research/2026-12-20-mission-resource-ownership.md`
- Governing decisions: `ai/thoughts/future/binary-resource-simplifications.md`, decisions 1–3 and integrations A/B/E
- Design lens: `ai/thoughts/framework-feature-design-lens.md`

## Implementation execution notes

MissionLifecycle is the sole mission eligibility authority. ResourceOwner captures only the original MissionContext and retains managed delegate bookkeeping; it has no expiry flag, ancestry copy, subscription list or authority monitor. The session lazily records outstanding cleanup actions with their real mission owners, and its permanent completion observation fences even a first resource operation after completion. Store completion notification is registered after pending-operation admission so terminal cleanup cannot run ahead of that admission. Storage remains in the engine map; attachment and outcome/reclamation redesign remain within the existing 40.11 boundary.

Bindings install only CURRENT. Real mission fixtures explicitly signal owning return. Documentation uses mission ownership consistently, including resource topic anchors and coverage rows. Documentation drift classification: aligned with the implemented lifecycle decision and focused evidence. No supported API signature, reference syntax, configuration or Java-to-Go protocol changes are present. No deferred implementation failures or strict post-revocation delivery assertion failures are identified for 40.11 or 40.12.

Verification:

- Baseline red: `./mvnw.cmd -Dtest=SessionResourceLifecycleTest#sameMissionRebindingPreservesResourceView test` fails with `IOException: Resource invocation has expired` at the retained same-mission view read.
- Final pass: `./mvnw.cmd "-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar" "-Dtest=MissionLifecycleTest,FrameworkExecutionLifecycleTest,SessionResourceLifecycleTest,InvocationSkillResourcesTest,SessionHostResourceTest,SessionResourceStorageTest,SessionResourceCapacityTest,JavaResourceBindingTest,LoomspanPublicSurfaceArchitectureTest,CallableResourceIntegrationTest,ExecutorResourceIntegrationTest,ExecutorInputTransformIntegrationTest,SharedJavaDiscoveryInvocationTest,BinaryResourceAdmissionIntegrationTest,BinaryResourceIsolationIntegrationTest,BinaryResourceLifecycleIntegrationTest,BinaryResourceWorkflowIntegrationTest,BinaryResourceModelWorkflowIntegrationTest,StepLoopMissionExecutionEngineTest" test` — 306 tests, zero failures, zero errors, two platform skips. Production and all tests compile; the architecture selection passes all eight checks.
- Focused final-fixture pass: `./mvnw.cmd "-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar" "-Dtest=SessionResourceLifecycleTest,InvocationSkillResourcesTest" test` — 28 tests pass.
- `git diff --check` passes.

The default test invocation cannot initialize Mockito's self-attaching agent in this sandbox. Explicit use of the existing Mockito JAR as a Java agent resolves that environment failure without a build configuration change. Intermediate incremental runs report missing production classes and numbered anonymous test classes; rebuilding and rerunning with source edits stopped resolves those failures. No such failure occurs in final verification.

`SessionResourceStorageTest#namespaceSessionAndFinalLinksCannotGrantAccess` and `SessionResourceStorageTest#filesystemLinksAreRejectedAtCreationAndRead` are not executed: Windows reports that the required link-creation privilege is absent. Their existing assumptions skip them. The filesystem-link containment boundary is not reverified here; other containment/storage tests pass. No optional manual check is a completion gate.
