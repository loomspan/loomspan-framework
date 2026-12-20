# Managed Resource Reads Testing Plan

## Change Summary

Managed operations authorize entry and permit admitted delegate completion after owner expiry. Metadata follows the same rule; successful complete digest results remain registration-local and reusable by authorized consumers. Verify the integrated mission/storage lifecycle and consumer limitations defined in `2026-12-20-managed-resource-reads.md` and the governing ticket.

## Impacted Areas

Production: ResourceOwner, StoredResource, their VFS registration/publication callers; original MissionLifecycle and LoomspanSession; JavaResourceInputBinder and method binding cleanup; DefaultMissionInputMaterializer; standard/step-loop mission execution and existing ExecutionStateService failure recording. No new production test seam is planned. A genuine integration gap is corrected within existing owners and requires the implementation plan's architectural check.

## Risk Assessment

- Removing post-read checks must not remove pre-operation admission, final publication eligibility, cleanup settlement or resource identity checks.
- EOF after expiry can complete metadata; data returned after expiry followed by another required read cannot. Close failure prevents a successful digest cache entry.
- Revocation cannot close an active delegate prematurely, serialize independent closes or impose a shutdown wait.
- Existing stream wrappers and inherited bulk methods must not bypass operation admission or reintroduce delivery checks.
- Application API behavior changes deliberately; signatures and supported allowlist remain. No SPI exists. Configuration, manifest selection and session-reference serialization remain protected. No cross-version store or Java-to-Go protocol is involved. Current-run failures retain identity/cause/trace fidelity. Obsolete internal delivery tests are replaced, not retained as compatibility paths.
- Host content stability is caller-owned. No test demands small delivery bounds, instant physical reclamation, delivery denial after admission or prevention of successful post-expiry cache publication.

## Existing Test Coverage

`internal/vfs/SessionResourceLifecycleTest` covers original ownership, blocked reader/close, publication races, delayed notification, independent consumers and destination settlement. Its blocked-reader assertion encodes obsolete delivery denial. `SessionHostResourceTest` covers metadata scans, cache reuse/retry, causes and host cleanup; late metadata currently rejects. `SessionResourceStorageTest` covers physical identity and links but skips link-containing methods when Windows cannot create symlinks. `SessionResourceCapacityTest` covers engine capacity. JavaResourceBindingTest and the callable/executor suites cover nested binding and stream ownership. BinaryResource workflow, admission, isolation, lifecycle and model suites provide real engine routes; source inventory alone does not establish every requested concurrency schedule.

All locations below are under `src/test/java/ai/loomspan/`.

## Bug Reproduction / Failing Test First

These are intentional behavior replacements, with source-established failures rather than a newly discovered defect.

1. Unit, `internal/vfs/SessionResourceLifecycleTest`: `admittedReadUsesCallerBufferAndCompletesAfterOwnerExpiry`. Delegate captures caller-array identity/offset/length, signals entry and blocks before modifying bytes. Cancel the owner, assert a separate new operation fails without delegate entry, then release the admitted read. Assert delegate saw the exact caller array and returns its byte count/data; await one close. Current implementation passes a scratch array and rejects delivery. Use a separate thread/future so cancellation and result are observed deterministically.
2. Parameterized unit, `internal/vfs/SessionHostResourceTest`: `admittedEofCompletesMetadataAfterOwnerExpiry` for length and digest. Delegate yields data while authorized, blocks an entered EOF read, then owner expires and EOF is released. Assert complete result and reader close. Current final commit rejects this result.

Run these before changing production and record actual red assertions. Gates/futures have bounded waits and finally release; no sleep-based ordering. Red failures must reflect intended contract differences, not Mockito attachment or fixture startup failure.

## Tests to Add/Update

### 1) Operation admission and independent settlement

- Type: unit; location: `internal/vfs/SessionResourceLifecycleTest`.
- Tests: `admittedReadUsesCallerBufferAndCompletesAfterOwnerExpiry`, `expiredReaderRejectsEveryNewOperation`, `bulkTransfersStopAtNextDeniedRead`, `independentReadersSettleAfterExpiry`, `blockedCloseDoesNotDelayOtherStreamsOrLogicalRevocation`.
- Proves: single-byte and bulk read/skip/available/reset reject before delegate entry after expiry or local close; admitted operations may finish; readAllBytes and transferTo deny the next read, retaining only already transferred output. Two readers can enter before expiry and settle independently; authorized sibling continues; active delegate is closed once after settlement. A blocked close never prevents unrelated close/cancellation/shutdown.
- Fixtures: real mission/session owner fixtures, custom InputStream counters, original nonzero-offset buffer, latches for entered operations/EOF/close and bounded futures. Use separate readers where needed; do not require thread safety for arbitrary concurrent reads on one stream.
- Mocks: none; test delegates supply ordinary I/O failure and interruption explicitly.
- Surface: Application API and internal settlement. Compatibility: deliberate removal of obsolete delivery denial; preserve entry authority and close behavior.

### 2) Metadata and registration cache

- Type: unit; location: `internal/vfs/SessionHostResourceTest` and lifecycle fixture where consumer owners are created.
- Tests: `admittedEofCompletesMetadataAfterOwnerExpiry` (length/hash), `metadataScanRejectsNextReadAfterExpiry`, `completedDigestRemainsReusableByAuthorizedConsumer`, `expiredHandleCannotReadCachedMetadata`, `partialAndFailedDigestScansPermitAuthorizedRetry`, `knownMetadataDoesNotOpenContent`, `metadataFailuresKeepReferenceAndIoCause`.
- Proves: entry checks including cache hits; known stored length/hash/filename/type require no content open; host length rescans; late EOF yields complete length/hash; late data requiring another read fails with no cache. Authorized separate owner resolves published reference and reuses successful cache after computing-owner cancellation with opener count unchanged; original handle remains expired. Failed read and synchronous scan close cause no cache, close is attempted, successful retry yields exact SHA-256. Include complete scan followed by close failure and exceptional read retaining the same original cause in the chain and resource identity in diagnostic text.
- Fixtures: repeatable registered host, real independent missions, known small byte vectors, opener/read/close counters, gated EOF and gated data, deliberate IOException instances.
- Mocks: no runtime mocks; custom host delegates. Surface: Application API and internal cache. Compatibility: native entry authorization and successful cache semantics; no historical delivery assertion.

### 3) Java callable/executor binding and output

- Type: integration plus focused binding unit tests.
- Locations: `internal/core/JavaResourceBindingTest`, `internal/core/SharedJavaDiscoveryInvocationTest`, `integration/CallableResourceIntegrationTest`, `ExecutorResourceIntegrationTest`, `ExecutorInputTransformIntegrationTest`, `BinaryResourceLifecycleIntegrationTest`.
- Cases: both Java roles on return, partial binding failure, timeout and shutdown; ordinary Spring readers without any stored file and managed readers; direct supplied InputStream parameter closes; creation source remains open/caller-owned; no double physical close; host originals intact. Verify direct resource result, nested serialization and transformed refs/executor output conversion while owning framework work is still active.
- Fixtures: existing Spring test contexts, counters and gates; reuse tested manifests and application mapper fixtures. Mock external dependencies only as existing tests require.
- Surface: Application API, manifest behavior and internal cleanup. Preserve role schemas, transforms, selection and ordinary conversions; replace only obsolete read delivery expectations.

### 4) Published references, handle identity and isolation

- Type: integration; locations: `integration/BinaryResourceWorkflowIntegrationTest`, `BinaryResourceIsolationIntegrationTest`, `BinaryResourceAdmissionIntegrationTest`, executor transform and binding suites.
- Cases: Java producer publishes, returns, consumer in another namespace in same session resolves reference and reads with its own mission; parallel sibling remains usable. Expired original handle, counterfeit same-reference handle and foreign-session handle fail both binding and transform preparation without reference extraction bypass. Object/Map admission and deferred execution remain nonreading. Producer reference is observable after return while original producer service/handle expires.
- Fixtures: existing namespaces, real session identity, live Java handles, counterfeit SkillResource and real foreign session; count opens. Mocks: no VFS/lifecycle mocks.
- Surface: Application API, manifest and session-reference serialization. Preserve consumer authority/identity boundaries; no post-session access.

### 5) Actual model request ownership and step outcomes

- Type: integration; locations: `integration/BinaryResourceModelWorkflowIntegrationTest`, `internal/runtime/attachment/ModelResourcePreparationIntegrationTest`, and existing `internal/runtime/step/StepLoopMissionExecutionEngineTest` for focused outcome assertions.
- Cases: actual standard and step-loop ChatModel requests read selected media, not merely inspect attachment descriptors. Return assigned step workers and consume retained attachments in a later model step under the requester; expiry denies new media reads. Gate model/delegate I/O to expire the requester during an admitted operation, inject late I/O and cleanup failure, and assert one original outcome, original cancellation cause and trace/mission identity through the existing state service.
- Fixtures: existing fake ChatModel, actual request media streams, deterministic request/read/worker-return gates, captured canonical trace and state-service outcomes. No live provider calls, new failure recorder or mission lifetime.
- Surface: Application API/manifest media semantics and ephemeral diagnostics. Preserve current request selection and diagnostic fidelity; no content rewriting.

### 6) Integrated predecessor invariants and platform coverage

- Type: unit/integration; locations: `internal/vfs/InvocationSkillResourcesTest`, `SessionResourceLifecycleTest`, `SessionResourceStorageTest`, `SessionResourceCapacityTest`, `internal/core/MissionLifecycleTest`, `LoomspanSessionTest`, plus binary integration suites.
- Map and execute existing tests for resource-free calls producing no storage/cleanup registration; original authority despite delayed notification or changed thread binding; parent expiry; terminal no-store admission; publication races; failed destination reclamation; engine-wide retained capacity; same-session namespace paths, isolation, blocked source/write/read/close and independent terminal passes. Add gaps only; do not mirror implementations with redundant tests.
- Split symlink capability-dependent schedules from link-independent replacement/containment assertions so unsupported symlinks cannot abort unrelated evidence. Attempt actual symlink coverage in an available Linux-native test environment; on native Windows test-scoped directory junctions may supplement containment only when semantically valid. Preserve real final-file symlink tests and explicit capability skips. Do not enable Developer Mode, grant privileges, or use WSL links on a Windows-backed path as proof of Linux symlink semantics. If no capable environment exists, record exact test names/skips and residual missing-link coverage alongside passing containment/identity tests.
- Surface: internal storage and protected authority/capacity boundaries. No weakened security assertion or broad caught test failure masquerading as capability skip.

### 7) Closed API and consumer claims

- Type: architecture plus evidence audit; location: existing `LoomspanPublicSurfaceArchitectureTest`.
- Proves: no new public top-level API, internal/autoconfigure type leak or accidental SPI. Retain existing exact allowlists.
- Map docs: java-skills/SkillResource/README read limits to group 1; input-contracts/standard-schemas metadata and media claims to groups 2 and 5; executor-skills and SkillResources ownership to groups 3/4; binary-resources cleanup/capacity design to group 6. Update the authoring README evidence row. Present tense native guidance, no historical comparisons or ticket IDs. No prose-only tests.

## How to Run

Windows-native wrapper; Java 21+, Maven wrapper dependencies and existing test resources. Sources remain frozen for each verification run. Explicit Mockito agent is needed in the current Windows environment; use the installed version from the predecessor run, verifying the file exists before invocation. Do not change build policy merely to bypass local attach restrictions.

```powershell
$resourceTestAgent = '-DargLine=-javaagent:C:/Users/mgiacomi/.m2/repository/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar'
./mvnw.cmd $resourceTestAgent '-Dtest=SessionResourceLifecycleTest,SessionHostResourceTest' test
./mvnw.cmd $resourceTestAgent '-Dtest=SessionResourceStorageTest,SessionResourceCapacityTest,InvocationSkillResourcesTest,MissionLifecycleTest,LoomspanSessionTest,JavaResourceBindingTest,SharedJavaDiscoveryInvocationTest' test
./mvnw.cmd $resourceTestAgent '-Dtest=CallableResourceIntegrationTest,ExecutorResourceIntegrationTest,ExecutorInputTransformIntegrationTest,BinaryResourceWorkflowIntegrationTest,BinaryResourceIsolationIntegrationTest,BinaryResourceAdmissionIntegrationTest,BinaryResourceLifecycleIntegrationTest,BinaryResourceModelWorkflowIntegrationTest,ModelResourcePreparationIntegrationTest,StepLoopMissionExecutionEngineTest,LoomspanPublicSurfaceArchitectureTest' test
./mvnw.cmd $resourceTestAgent verify
 git diff --check
```

Red test selectors use the final current-behavior names in groups 1 and 2 and the same wrapper/agent. Record exact commands/results. If a Linux-native copy/toolchain is available, run `./mvnw -Dtest=SessionResourceStorageTest,StartupSkillPathTest test` there with any required local agent and record its exact location/environment; do not assume historical Windows skips are passes. No sync or committed environment-specific configuration is required.

## Exit Criteria

- [x] Contract red tests fail on old production for intended reasons and pass after implementation.
- [x] Each ticket acceptance item has fresh executed evidence, including predecessor integration; no deferred breakage remains.
- [x] Focused, integration, architecture and full verification pass with frozen final sources; exact skips and environmental limits are reported honestly.
- [x] Admitted read/EOF/cache behavior, next-read denial, original buffer, close-once and blocked independent cleanup are deterministic.
- [x] No obsolete delivery checks, scratch-copy delivery, unused helper, fallback or parallel resource authority remains; creation publication eligibility remains intact.
- [x] Protected authority, configuration, session identity, output conversion and current-run trace paths pass.
- [x] Updated consumer claims have focused evidence and native present-tense wording; authoring coverage is accurate.
- [x] Link-independent assertions execute even on incapable Windows systems; actual link schedules execute where feasible and any residual risk is explicit.

Optional developer checks: none. All correctness expectations have automated test designs. Platform skips are disclosed verification limitations, not implied passes or requirements to alter the user's machine.
