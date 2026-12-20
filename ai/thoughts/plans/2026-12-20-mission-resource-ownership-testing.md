# Mission resource ownership testing plan

## Change Summary

Resource operations capture their original mission and consult its lifecycle. Binding no longer creates or revokes resource authority. Session-local asynchronous traversal requests physical cleanup after eligibility ends. This is the testing companion to `2026-12-20-mission-resource-ownership.md`, Full 6-Step Pipeline step 3.

## Impacted Areas

`MissionLifecycle`, `ExecutionBindingScope`, session completion, `DefaultRefResolver`, Java parameter binding, lightweight service, stored handles, managed readers/destinations and VFS publication authorization. Standard and step-loop engines retain their existing owning-return signals. Shared fixtures must use real missions.

## Risk Assessment

- Eligibility must end before cleanup notification, trace recording or frame completion; cleanup cannot be an authority.
- Holding a store monitor must never wait for mission ancestry locks. Framework cutoff must work with occupied mission locks.
- Registration/open can race expiry; a missed traversal must not leave a usable delegate or an idle destination indefinitely unnotified.
- Child expiry must spare parents/siblings, while ancestor cancellation denies descendants immediately.
- Physical close, operation accounting and generation retirement must remain independent of logical resource expiry.
- Protected paths: supported injection/getter signatures, Java result/reference conversion, session isolation, callback output, host ownership, configuration/schema behavior and diagnostic grace. No supported SPI exists. Reference syntax and Java-to-Go protocols do not change.
- Intentionally removed paths: manufactured resource authorities, binding-exit expiration and authority-monitor locking. No compatibility fixture or alias preserves them.

## Existing Test Coverage

`SessionResourceLifecycleTest` covers delayed notifications, publication races, nested scopes, reader delivery, idle reclamation and independent close. Its same-mission inner-scope expiry expectation is intentionally replaced. `InvocationSkillResourcesTest` covers helpers, retained output, independent readers and foreign/expired handles. `JavaResourceBindingTest` and callable integration cover nested live inputs and cleanup. Executor and binary workflow suites cover result conversion, transform handoff, attachment consumption, timeout and shutdown. `MissionLifecycleTest` and `FrameworkExecutionLifecycleTest` cover grace, cutoff, task accounting and retirement.

Gaps: real mission ownership in resource fixtures, success/failure owning-return before frame cleanup, zero binding resource work, delayed traversal with real parent cancellation and registration during expiry. Source inspection establishes current pre-fix behavior; this planning stage executes no tests.

## Bug Reproduction / Failing Test First

Type: unit. Location: `src/test/java/ai/loomspan/internal/vfs/SessionResourceLifecycleTest.java`.

Add `sameMissionRebindingPreservesResourceView`: create a real mission binding, obtain a handle inside a nested installation of that exact binding, exit only the nested scope and read metadata/open a reader while the owning work is still active. Assert success; then call `owningReturned()` and assert rejection. Current code reliably fails the first assertion because `ExecutionBindingScope.scoped` closes the inner `ResourceInvocation`.

Record the red command/output before implementation where practical. This is an approved behavior change, not preservation of the obsolete fixture expectation.

## Tests to Add/Update

Use the existing test conventions, temporary directories and test session builders. All concurrency tests use latches/barriers and bounded completion assertions, not sleeps to establish ordering. Use custom test streams/destinations and cleanup scheduling seams only where deterministic coordination needs them. Production changes for testability are limited to package-local injection of asynchronous scheduling/final-authorization pause points; no public API, new lifetime or dispatcher is permitted.

### 1) Owning lifecycle observation

- Type/location: unit, `src/test/java/ai/loomspan/internal/core/MissionLifecycleTest.java`.
- Names/behavior: `owningReturnEndsResourceAccessBeforeFrameCleanup` (success and failure); `taskReturnDoesNotEndParentResourceAccess`; `resourceEligibilityDoesNotWaitForAncestryLocks`; `diagnosticGraceDoesNotExtendResourceAccess`.
- Fixtures: real mission tree, existing admitted tasks, controlled trace/failure recorder and occupied lock. No lifecycle mock.
- Assert existing owning-return publication ends resource access without changing `isCancelled()` on success; cancellation/cutoff and terminal closure reject appropriately; diagnostics can still complete under existing grace; physical retirement still waits for all started work.
- Surface: internal lifecycle and current-run diagnostics. Compatibility: approved ownership change, protected accounting/diagnostics.

### 2) Binding and service laziness

- Type/location: unit, `SessionResourceLifecycleTest`, `InvocationSkillResourcesTest`, `src/test/java/ai/loomspan/internal/core/TestExecutionBindings.java`.
- Names/behavior: `sameMissionRebindingPreservesResourceView`; `unusedServiceDoesNotInitializeResources`; `resourceFreeBindingDoesNotInstallResourceState`.
- Fixtures: real mission, session-only binding for ordinary non-resource setup, resource directory that stays absent and inspection of lazy inventory/store attachment. No allocation profiler is required: focused state assertions plus source inspection of the binding establish no setup/teardown.
- Verify text-only callable/executor and step-loop failure recording leave resource state absent. Service supply and repeated getter calls alone have no registration/lifetime effects. A session-only binding must not manufacture mission authorization for resource use.
- Surface: internal implementation and Application API retrieval. Compatibility: preserve injection/getter, remove binding lifetime.

### 3) Original owner across threads and real mission tree

- Type/location: unit, `SessionResourceLifecycleTest` and `InvocationSkillResourcesTest`.
- Names/behavior: `retainedHelpersUseOriginalMission`; `childReturnSparesParentAndSibling`; `lateBindingCannotRestoreExpiredOwner`.
- Fixtures: parent, actual child and sibling with one session, unbound helper and helper under another live binding. No authority mock.
- Check service methods, handle content/metadata, reader operations and retained writer against original owner. Pause frame cleanup after success/failure and delay traversal: every new operation must reject immediately. Explicitly return a child mission rather than leaving its scope; parent/sibling continue. Expired producer handle rejects, while another valid mission resolves published reference text with its own view.
- Surface: Application API behavior backed by internal fixtures. Compatibility: approved expiry semantics; preserve session isolation and published-content availability.

### 4) Notification, publication fence and registration races

- Type/location: unit, `SessionResourceLifecycleTest`.
- Names/behavior: `parentCancellationFencesPublicationBeforeTraversal`; `expiryReclaimsIdleDescendantAndSparesSibling`; `lateOpenedReaderClosesWithoutUsableAccess`; `registrationRacingExpiryRequestsCleanup`; `repeatedTraversalClosesOnce`.
- Fixtures: real mission ancestry, paused cleanup scheduler, child writer paused before final authorization, idle callback/source, blocked delegate open and counted close/delete/settlement actions.
- Cancel parent while traversal is paused. Assert descendants cannot start operations or publish after final authorization resumes; unrelated sibling still works. Release traversal and assert idle descendant cleanup occurs before callback return. Race insertion/open before and after traversal snapshot and check exactly-once closure/settlement. One blocked close cannot prevent a second resource's cleanup or bounded cancellation/shutdown.
- Surface: internal implementation with observable resource authorization. Compatibility: preserve immediate fence across 40.11; do not require a cleanup-time guarantee or prohibit harmless sibling revisits.

### 5) Session completion and physical ownership

- Type/location: unit, `SessionResourceLifecycleTest`, `SessionHostResourceTest`, `SessionResourceStorageTest`, `SessionResourceCapacityTest`, `JavaResourceBindingTest`.
- Names/behavior: `sessionCompletionRejectsLateFirstResourceUse`; `completionDoesNotWaitForBlockedClose`; `hostReaderBeforeServiceRetrievalUsesMissionOwner`.
- Fixtures: completed session that never initialized resources, captured late binding/service, blocked managed close/write, counted host source and destination.
- Verify permanent terminal rejection even without a prior inventory/store; terminal notification precedes trace finalization. Framework-opened readers register and close, parameter streams still close on binding failure/return, application-supplied creation sources stay caller-owned. Retained output rejects beyond callback. Preserve capacity/containment/foreign-session behavior and primary failure on cleanup errors.
- Surface: Application API ownership and internal storage; configuration/serialized references unchanged. Compatibility: preserve these paths. Full attachment/publication/reclamation refactor remains 40.11.

### 6) Public execution and both engines

- Type/location: integration, existing `CallableResourceIntegrationTest`, `ExecutorResourceIntegrationTest`, `ExecutorInputTransformIntegrationTest`, `SharedJavaDiscoveryInvocationTest`, `BinaryResourceLifecycleIntegrationTest`, `BinaryResourceModelWorkflowIntegrationTest`, `BinaryResourceWorkflowIntegrationTest`; regression `FrameworkExecutionLifecycleTest` and `StepLoopMissionExecutionEngineTest`.
- Behavior: both Java roles retain service access through framework result conversion and executor transform/validation. Standard and step-loop missions retain parent attachments across subsequent model requests and individual parallel-task return. Timeout/shutdown reject late operations while retaining grace, drain, cutoff and retirement semantics.
- Fixtures: existing public skill methods, manifests, model request-capturing fakes and engine harnesses; no hosted provider credentials/network required.
- Surface: Application API, serialized results/attachments and ephemeral diagnostics. Compatibility: preserve all except explicitly approved expiry boundary. No changes to schema/manifest or cross-component protocol fixtures are required.

### 7) Architecture and documentation evidence

- Type/location: architecture, `src/test/java/ai/loomspan/architecture/LoomspanPublicSurfaceArchitectureTest.java`; source/document inspection.
- Assert the existing closed allowlist passes with no internal type leakage, added SPI or supported API expansion. Do not add tests of obsolete internal constructors.
- Claims map: captured helper ownership and fresh resolution → cases 3/4; owning-work vs method-return boundary → cases 1/6; callback-only output and caller-owned sources → case 5; service laziness → case 2. Apply this map to public Javadocs, README, Java API resource topic and skill-authoring resource sections/coverage rows.
- Drift: current documentation is aligned with the starting implementation; replace approved obsolete expiry prose with tested mission behavior. Use source/test anchors and present-tense descriptions, no tracking references or speculative future contract.

## How to Run

Windows-native repository commands, Java 21+ and Maven 3.9+ as required by `pom.xml`. Use the wrapper; quote comma-separated Surefire selections in PowerShell.

1. Red test: `./mvnw.cmd -Dtest=SessionResourceLifecycleTest#sameMissionRebindingPreservesResourceView test`
2. Lifecycle/resource units: `./mvnw.cmd "-Dtest=MissionLifecycleTest,FrameworkExecutionLifecycleTest,SessionResourceLifecycleTest,InvocationSkillResourcesTest,SessionHostResourceTest,SessionResourceStorageTest,SessionResourceCapacityTest,JavaResourceBindingTest" test`
3. Public workflows/engines: `./mvnw.cmd "-Dtest=CallableResourceIntegrationTest,ExecutorResourceIntegrationTest,ExecutorInputTransformIntegrationTest,SharedJavaDiscoveryInvocationTest,BinaryResourceAdmissionIntegrationTest,BinaryResourceIsolationIntegrationTest,BinaryResourceLifecycleIntegrationTest,BinaryResourceWorkflowIntegrationTest,BinaryResourceModelWorkflowIntegrationTest,StepLoopMissionExecutionEngineTest" test`
4. Required boundary: `./mvnw.cmd -Dtest=LoomspanPublicSurfaceArchitectureTest test`
5. Compile changed production/test types independently if a test-run environment failure obscures compilation: `./mvnw.cmd -DskipTests test-compile`
6. Whitespace/change check: `git diff --check`

Run the affected selections once after final relevant edits; rerun failed or changed cases as needed. No full unrelated suite is a required exit gate. Record actual environment/tool failures without reporting a pass. No checks have been executed in this planning stage.

## Exit Criteria

- [x] Red test demonstrates current nested-scope failure before the fix, or implementation notes state why baseline execution was unavailable.
- [x] Cases 1–6 cover owner expiry, delayed cleanup, final authorization and racing registration with real missions and deterministic ordering.
- [x] Required affected suites and architecture test run; passing and failed/unrun checks are reported accurately.
- [x] Old authorities, subscriptions, authority monitors and binding resource lifetime are removed without shims or a replacement ambient holder.
- [x] Public signatures, injection/getter, results/reference syntax, isolation, host ownership, parameter cleanup, diagnostic grace and retirement remain protected.
- [x] Documentation and coverage rows state only behavior established by focused evidence.
- [x] The publication fence case passes in this ticket and remains a required invariant for 40.11. Failure cannot be deferred as storage work.
- [x] Any strict post-revocation read/metadata assertion affected by removed authority locks is individually recorded for 40.12 with exact observed failure and reason. Full store attachment/outcome/reclamation changes remain assigned to 40.11. No advance waiver covers unrelated regression or operation-entry rejection.
- [x] Cleanup delay, sibling revisits and lack of reclamation deadline remain accepted limitations; tests do not demand new machinery to remove them.

## Optional Developer Checks

None. Local model fakes and controlled I/O cover the changed contracts; hosted provider performance is outside scope and is not a completion gate.

## Execution evidence

The implementation plan's Implementation execution notes contain the exact baseline, affected-suite, architecture, focused rerun and whitespace commands. Final affected verification reports 306 tests with no failures or errors and two existing Windows link-privilege skips. The final lifecycle/service rerun reports 28 passing tests. No expected integration failure or post-revocation delivery assertion is deferred to a subsequent ticket. Link containment remains unverified by the two skipped cases named in those notes.
