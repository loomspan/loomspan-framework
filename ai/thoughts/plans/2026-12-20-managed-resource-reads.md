# Managed Resource Reads Implementation Plan

## Overview

Authorize each managed operation before delegate I/O, allow admitted I/O to settle, and apply that rule to metadata. Verify mission ownership and session cleanup through Java and model workflows. Governing requirements: `ai/thoughts/tickets/loomspan-pr-40.12-managed-resource-reads.md`; research: `ai/thoughts/research/2026-12-20-managed-resource-reads.md`.

## Current State Analysis

`ResourceOwner.java:39` already combines original mission eligibility and local stream availability at operation entry. Its Access operation count and independent close scheduling protect physical settlement. `ResourceOwner.java:99` still allocates a scratch buffer and checks delivery authority after delegate read; skip, available and reset similarly recheck after I/O. `StoredResource.java:37` checks metadata entry but additionally checks cached delivery and final measurement/cache publication. These delivery checks implement the obsolete behavior.

`MissionLifecycle.resourcesEligible` owns eligibility, `LoomspanSession` owns cleanup inventory and terminal admission, and `SessionLocalVirtualFileSystem` owns session registrations, publication and physical capacity settlement. No replacement authority is necessary. The preceding plans record no deferred failure; their verification receipts are historical evidence, requiring fresh integrated verification here.

## Desired End State

An active owner and available stream admit each underlying operation. The delegate receives the original caller buffer, offset and length. An admitted operation may finish after expiry, including an entire document. The next operation fails without entering the delegate. Close remains available and waits for no external lifecycle transition; active operations settle before physical close. Different readers may proceed concurrently.

Metadata authorizes entry, returns known values without reading content, and scans through managed readers when needed. An admitted EOF completes a measurement after expiry; a scan requiring another read fails. Only a complete successful digest, including synchronous scan close, enters the registration-local volatile cache. An authorized consumer can reuse it; an expired handle cannot. Host length is measured on demand and hosts own content stability.

### Key discoveries

- `ResourceOwner.java:23`: Access is also used by destination bookkeeping; retain safe-close accounting while removing input delivery arbitration.
- `StoredResource.java:14`: views share descriptor identity and a volatile digest; concurrent complete scans need no mission lock or single-flight coordinator.
- `SessionResourceLifecycleTest.java:411` and `SessionHostResourceTest.java:156` explicitly assert obsolete post-read denial; replace those expectations.
- `SessionLocalVirtualFileSystem.resolve` validates source-handle authority and shared identity before consumer rebinding. Do not extract reference text to bypass that check.
- `SessionResourceStorageTest.java:185` and `:207` combine link-dependent assertions with other schedules, so a Windows privilege skip can hide independent coverage.

## What We're NOT Doing

No new API/SPI, resource authority, delivery coordinator, cleanup deadline, shutdown wait, binding lifetime, outcome recorder, one-shot adapter, resolver-policy redesign, separate review work, or Java-to-Go protocol change. No shims or migration machinery. No changes to unrelated untracked inputs, commits, push or sync in this stage.

## Skill-Authoring Documentation Impact

**Impact: Affected.** Authors need precise read, late EOF, cache and cleanup limitations.

- Update `agent-skills/loomspan-docs/references/skill-authoring/input-contracts.md`, `standard-schemas.md` and `executor-skills.md` where resource/attachment lifetime guidance applies; place the detailed Java stream contract in `references/java-api/java-skills.md` and link rather than duplicate it.
- Update the skill-authoring README coverage row to name focused read/cache and integrated model evidence. Preserve topic routing and the LLM-First Authoring Standard.
- Supporting evidence: ResourceOwner/StoredResource, JavaResourceInputBinder, DefaultMissionInputMaterializer, actual standard and step-loop request tests, and the focused tests in the testing plan.
- Drift classification: **aligned** for existing ownership/storage guidance. Precise admitted-read/late-EOF semantics are an explicit scoped addition; obsolete test expectations reflect the deliberately replaced behavior, not a competing requirement.
- Consumer README, SkillResource/SkillResources Javadocs and `ai/thoughts/future/binary-resources.md` must explain the same behavior. Inspect existing examples and amend examples that imply post-execution access or bounded delivery. All consumer text describes native present-tense behavior, with no ticket IDs, transition narrative or migration advice.

## Contract and Compatibility Impact

| Surface | Impact and evidence | Treatment |
| --- | --- | --- |
| Application API | SkillResource stream and metadata behavior; SkillResources lifetime; closed architecture allowlist | Intentional behavioral replacement authorized by ticket; retain signatures and closed public surface |
| Supported SPI | None; internal public classes and Spring wiring create no SPI | Add none |
| Configuration and manifest contracts | Resource and attachment selection, root/capacity keys remain; consumer lifetime limitations clarified | Preserve syntax, selection, validation and documented configuration |
| Persisted or serialized contracts | Session references and result conversion remain; no durable or cross-version store | Preserve same-session identity and serialization; no migration |
| Ephemeral diagnostic formats | Late I/O and cleanup preserve resource identity, cause and original mission outcome/trace | Existing failure recorder and fidelity; no new schema or masking |
| Internal implementation | ResourceOwner commit helper, input delivery buffers/reset locking, StoredResource delivery gates | Remove obsolete machinery and update all repository callers atomically |

Evidence: README, SkillResource, SkillResources, LoomspanPublicSurfaceArchitectureTest and explicit ticket requirements. Protected consumers retain authority isolation, ordinary I/O causes, publication and cleanup semantics. Update VFS tests, binding/executor/model integrations and consumer guidance together. Public-surface delta: none. **No shim**: destructive changes are explicitly authorized. **Java-to-Go coordination: not required**, no adapter REST/SSE/acquisition/problem/NDJSON boundary changes. **Pipeline notes: aligned.**

## Implementation Approach

Use existing owners: original MissionLifecycle for authority, session for cleanup, Access for local physical operations, descriptor for successful digest cache. Read authorization is an entry decision, not an atomic fence against concurrent expiry. Keep publication authorization under the store's final decision; admitted delivery never grants publication rights. Independent completed scans may compute the same host digest concurrently; stable host content is the caller's responsibility.

## Phase 1: Managed operation admission and physical settlement

### Changes required

- `src/main/java/ai/loomspan/internal/vfs/ResourceOwner.java`: bulk read calls `delegate.read(bytes, offset, length)` directly between Access.enter and leave; single-byte read calls delegate.read directly under the same accounting. Remove scratch buffers and post-I/O checks from read/skip/available/reset. Remove reset synchronization used solely for delivery arbitration, including StoredResource's outer reset wrapper. Retain synchronized local Access state, availability checks and close-once settlement.
- Inventory all `ResourceOwner.commit`/Commit callers. Replace obsolete input and metadata uses. Remaining registration, resolve and destination calls in SessionLocalVirtualFileSystem.java:88, :103, :109 and :497 are entry/publication authorization, not input delivery arbitration: preserve their checks, either explicitly or through the existing helper. Remove Commit/commit only if those callers are rewritten coherently; do not require removal of useful entry authorization. Update its old lifecycle test to exercise entry admission rather than preserving a delivery API. Do not remove final creation/publication eligibility checks or destination settlement accounting.
- Replace obsolete blocked-read expectations and add deterministic gate-based schedules covering original-buffer identity, late success, denied next operations, concurrent readers and close-once behavior.

### Automated success criteria

- [x] Focused lifecycle and host suites pass using commands in the testing plan.
- [x] Blocked read receives original buffer and admitted result survives expiry; further operations never enter delegate.
- [x] Bulk convenience reads deny the next underlying read; active operations settle before close and blocked close cannot serialize other readers or lifecycle completion.
- [x] No scratch delivery buffer, post-I/O delivery authorization, or unused commit helper remains.

## Phase 2: Metadata entry, scans and successful cache

### Changes required

- `src/main/java/ai/loomspan/internal/vfs/StoredResource.java`: retain metadata entry checks, return known length/cache directly, scan through managed streams, return final measured length and publish completed digest without final eligibility checks. Preserve try-with-resources and current exception identity/cause context. Do not cache incomplete scans or synchronous scan close failures. Asynchronous expiry cleanup failure does not retract a completed result. Retain volatile registration-local cache; do not resurrect registration on cache hit.
- `SessionHostResourceTest` and applicable lifecycle tests: replace late-EOF denial with successful completion; independently test another-read denial, successful cache reuse by another authorized owner after computing-owner cancellation, denied expired cache hits, failed/partial scan retry, known metadata without reads, and I/O/close causes.

### Automated success criteria

- [x] Digest and length late-EOF schedules pass; partial scans fail and retry successfully under another owner.
- [x] Successful digest cache survives original-owner cancellation but never grants expired handle access.
- [x] Reader close executes on every scan path; failure identity and original causes remain inspectable.

## Phase 3: Integrated ownership, cleanup and consumer contract

### Changes required

- Audit existing Java, executor, publication, admission, isolation and lifecycle tests listed in the testing plan against every ticket acceptance criterion; retain sufficient existing evidence and add only missing schedules.
- Prove actual standard and step-loop model requests consume media while the requesting mission owns it; complete step worker return and consume attachments in a later step. Model fakes must actually read request media. Exercise expiry, late read/cleanup failure and existing failure recording with one outcome/cause/trace identity. Use current lifecycle/state-service paths if a genuine gap requires a production correction; do not add parallel authority or recording.
- Verify Java cross-namespace reference reuse after producer return, independent sibling authority, stream parameter cleanup on partial bind/return, creation-source ownership, direct-handle checks, transformed refs and executor output conversion.
- Audit predecessor acceptance together: resource-free laziness, delayed notification, publication races, session isolation, shared capacity, blocked I/O and terminal cleanup.
- Make link-independent assertions run independently of unsupported symbolic-link setup. For feasible native Windows directory-link coverage, use test-scoped junctions only when filesystem identity/containment behavior is equivalent, with explicit capability detection and safe cleanup; do not claim a junction proves final-file symlink rejection. Prefer running real symlink tests on available Linux-native storage/toolchain. Record exact skips and residual risk if that environment is unavailable; do not weaken production checks or request system privilege/configuration changes.
- Update the consumer docs enumerated above in this phase. No change history in those documents.

### Automated success criteria

- [x] Each ticket and predecessor integrated acceptance criterion maps to executed tests; no deferred implementation failure remains.
- [x] Targeted integration, public-surface architecture and complete `verify` pass with frozen sources.
- [x] Platform-specific skipped schedules are identified precisely; independent containment/replacement assertions still execute, with genuine link schedules run where feasible.
- [x] Consumer docs and design agree, README coverage reflects evidence, all changed guidance has focused executable support.

## Testing Strategy

Use deterministic latch/future schedules and real mission/session fixtures. Detailed tests and commands are in `2026-12-20-managed-resource-reads-testing.md`. First demonstrate the intentional behavioral red tests, then focused unit suites, integrated Java/model workflow suites, architecture test and full Maven verification. No external provider or new production test hook is required.

## Performance Considerations

Direct buffer delivery removes an allocation and copy per bulk operation. Retain short local accounting locks; never hold them across delegate I/O. Duplicate successful metadata scans are acceptable; no cache lock spans I/O. Blocked read/close may retain resources indefinitely by contract.

## Migration Notes

No deployments or migration requirements. Apply code, tests and documentation atomically without compatibility paths. Orchestrator owns the single local ticket commit; no synchronization.

## References

- Ticket and research listed in Overview.
- `ai/thoughts/future/binary-resource-simplifications.md`, decisions 5, 6, 7A and integration E.
- `ai/thoughts/plans/2026-12-20-mission-resource-ownership.md` and `2026-12-20-session-resource-storage.md`.
- `ai/thoughts/framework-feature-design-lens.md` and `ai/commands/shared/loomspan-docs-protocol.md`.


## Implementation evidence

The implementation uses the existing mission lifecycle, session cleanup inventory and
local Access accounting. Read/skip/available/reset delivery checks and scratch
buffers are absent; VFS registration and final publication authorization remain.
The Commit helper remains in use for VFS entry authorization. No public signature,
SPI, configuration, serialized reference or Java-to-Go protocol changes apply.
Documentation classification is **aligned** with the ticket's explicit admitted-I/O
and metadata semantics. Consumer guidance describes present behavior.

Acceptance evidence mapping:

| Requirement | Executable evidence |
| --- | --- |
| Original buffer, late completion, independent physical settlement, sibling authority | SessionResourceLifecycleTest#admittedReadUsesCallerBufferAndCompletesAfterOwnerExpiry, #independentReadersSettleAfterExpiry, #blockedCloseDoesNotDelayOtherStreamsOrLogicalRevocation |
| Bulk convenience operations deny the next read | SessionResourceLifecycleTest#bulkTransfersStopAtNextDeniedRead (readAllBytes and transferTo) |
| Late EOF, denied next scan read, authorized retry/cache reuse and expired cache denial | SessionHostResourceTest#admittedEofCompletesMetadataAfterOwnerExpiry, #metadataScanRejectsNextReadAfterExpiryAndPermitsRetry, #completedDigestRemainsReusableByAuthorizedConsumer (cancellation inside admitted EOF) |
| Known metadata, nonreading registration, failure identity/cause and failed-close retry | SessionHostResourceTest#registrationIsNonreadingAndSharesLazySuccessfulDigest, #failedDigestClosesAndRetriesWithoutCachingFailure, #lazyFailuresRetainReferenceAndOriginalCauseAndPermitRetry; SessionResourceStorageTest#encodingAndMetadataAndCallerOwnership |
| Callable/executor binding, transforms, output and lifecycle | JavaResourceBindingTest, SharedJavaDiscoveryInvocationTest, CallableResourceIntegrationTest, ExecutorResourceIntegrationTest, ExecutorInputTransformIntegrationTest, BinaryResourceLifecycleIntegrationTest |
| Published reference reuse, isolation and nonreading admission | BinaryResourceWorkflowIntegrationTest, BinaryResourceIsolationIntegrationTest, BinaryResourceAdmissionIntegrationTest, SessionResourceLifecycleTest#producerExpiryPreservesConsumerAccess |
| Actual standard/step request bytes and expiry | ModelResourcePreparationIntegrationTest#bothEnginesReadRequestMediaUnderRequestingMission reads a registered handle in each request and denies retained access at session completion; BinaryResourceModelWorkflowIntegrationTest verifies encoded bytes in public provider requests |
| Media after step worker return and original failure recording | StepLoopMissionExecutionEngineTest#stepLoopSendsAttachmentMediaOnExecutionSteps uses a sequence fake that reads media on every request, including the request following tool return; the child uses MissionWorkExecutor and is expired before the later request; ModelResourcePreparationIntegrationTest#lateMediaIoAndCloseFailurePreserveOriginalCancellationAndTrace exercises admitted media I/O failure, cleanup failure and original cancellation/trace identity under both engines |
| Integrated original authority/storage/capacity and containment | InvocationSkillResourcesTest, MissionLifecycleTest, LoomspanSessionTest, SessionResourceLifecycleTest, SessionResourceCapacityTest, SessionResourceStorageTest, including link-independent #replacedPublishedFileCannotOpen and #replacedParentDirectoryCannotGrantAccess |
| Closed supported API | LoomspanPublicSurfaceArchitectureTest with unchanged allowlists |

Red verification ran before production edits using the explicit Mockito agent.
The late-EOF length/digest tests failed with resource-owner expiry; the buffer test
failed on delegate array identity. The corrected final buffer gate exposes that
identity failure directly rather than timing out before delegate admission.
Intermediate fixture compilation/assertion errors were corrected; the final focused
run passes 210 tests with zero failures/errors and two native-Windows link skips.
The first full run executes 2733 tests with one fixture assertion failure in the
publication success branch; that assertion is restored to its original expectation.
Final full verification runs after the additional independent-reader test.

### Linux-native link verification and reproduction

Ubuntu has Java/Maven on its native PATH and ext4 `/tmp`. An isolated snapshot at
`/tmp/loomspan-managed-reads-20261220` runs:

```bash
cd /tmp/loomspan-managed-reads-20261220
./mvnw -Dtest=SessionResourceStorageTest,StartupSkillPathTest test
```

Result: BUILD SUCCESS; 41 tests, zero failures/errors, one skip. All 13 storage tests
execute, including namespace/session/final symlinks and intermediate directory links.
The sole Linux skip is
`StartupSkillPathTest.literalLookupChecksActualFilenameOnCaseInsensitiveFilesystem`
because ext4 is case-sensitive. Native Windows skips
`SessionResourceStorageTest.namespaceSessionAndFinalLinksCannotGrantAccess`,
`filesystemLinksAreRejectedAtCreationAndRead` and
`StartupSkillPathTest.literalSymlinkKeepsItsLogicalFilename`; the Linux run covers
these genuine link schedules. The Windows run covers case-insensitive lookup.
No junction is presented as proof of final-file symlink behavior.

For Step 6, create a fresh ext4 snapshot from Windows using Ubuntu bash (WSL calls
require sandbox escalation in this environment; no privilege/configuration changes
are needed). The project-local JSLT dependency is already in the Linux Maven cache;
the copy commands below make setup reproducible if needed:

```bash
mkdir -p /tmp/loomspan-managed-reads-review
# Run the next command from Ubuntu; source is the Windows-hosted checkout.
tar -C /mnt/c/opendev/code/loomspan-framework --exclude=.git --exclude=target -cf - . | tar -C /tmp/loomspan-managed-reads-review -xf -
mkdir -p /home/mgiacomi/.m2/repository/ai/loomspan/thirdparty/jslt/0.1.15-jackson3-cf30e6d
cp /mnt/c/Users/mgiacomi/.m2/repository/ai/loomspan/thirdparty/jslt/0.1.15-jackson3-cf30e6d/*.jar /mnt/c/Users/mgiacomi/.m2/repository/ai/loomspan/thirdparty/jslt/0.1.15-jackson3-cf30e6d/*.pom /home/mgiacomi/.m2/repository/ai/loomspan/thirdparty/jslt/0.1.15-jackson3-cf30e6d/
cd /tmp/loomspan-managed-reads-review
./mvnw -Dtest=SessionResourceStorageTest,StartupSkillPathTest test
```

The implementation snapshot and its empty failed-setup directory are removed after
exact-path verification. No workspace inputs or Git data are removed. Reproduction
should use an unused task-owned path and remove that verified snapshot afterward.

### Final verification

Final production and test sources are frozen throughout both successful runs:

```powershell
./mvnw.cmd '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar' '-Dtest=SessionResourceLifecycleTest,SessionHostResourceTest,SessionResourceStorageTest,ModelResourcePreparationIntegrationTest,StepLoopMissionExecutionEngineTest,LoomspanPublicSurfaceArchitectureTest' test
./mvnw.cmd '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar' verify
git diff --check
```

Focused: PASS, 210 tests, zero failures/errors, two Windows symbolic-link skips.
Full verify: PASS, 2734 tests, zero failures/errors, three Windows symbolic-link skips;
Maven packaging succeeds. Linux-native verification above covers all three skipped
link schedules; Windows covers the ext4 case-insensitive lookup skip. No residual
missing-link coverage remains for the selected storage/path suites. Diff whitespace
check passes. Post-verification edits only normalize documentation spacing, narrow a
cross-reference to managed media, and record checklists/results; code and tests are
unchanged. No commit, push or sync occurs in this step.
