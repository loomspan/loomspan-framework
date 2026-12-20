---
date: 2026-12-20T02:32:32-08:00
researcher: GPT-6
git_commit: 63b54022acc0debdc8c67cd676685197617b2a9c
branch: main
repository: loomspan-framework
topic: "Managed read admission, metadata and integrated resource lifetimes"
tags: [research, codebase, resources, lifecycle, vfs]
status: complete
last_updated: 2026-12-20
last_updated_by: GPT-6
---

# Research: Managed read admission and resource lifetimes

## Research Question

Map the existing implementation and verification relevant to the managed-read ticket, including its prerequisite mission ownership and session storage behavior. Governing requirements are in `ai/thoughts/tickets/loomspan-pr-40.12-managed-resource-reads.md` and decisions 5, 6, 7A and integration E in `ai/thoughts/future/binary-resource-simplifications.md`.

## Summary

MissionLifecycle already supplies the original owner's cross-thread eligibility decision. Session-local cleanup already tracks managed streams and destinations and asynchronously closes expired owners' resources. Managed reads still use temporary delivery buffers and post-I/O checks, while metadata still checks authority again on delivery and cache publication. These are the existing executable semantics that the ticket explicitly changes.

The preceding implementation plans report no deferred failures. Their remaining integration boundary is this ticket's read/metadata contract and the complete workflow verification. This research executes no test suites and does not independently reproduce those historical verification results.

## Detailed Findings

### Original ownership and terminal session admission

- `src/main/java/ai/loomspan/internal/core/MissionLifecycle.java:156`: `resourcesEligible()` traverses the original mission and its ancestors, reading owning-return, state, cancellation cause and framework cutoff without acquiring mission locks. It also checks session completion.
- `MissionLifecycle.java:194`: `owningReturned()` publishes owning return, requests session cleanup and signals existing lifecycle accounting. The return boundary includes framework work: `internal/runtime/MissionWorkExecutor.java:55` and `internal/runtime/step/StepLoopMissionExecutionEngine.java:255` signal return in their worker finally paths.
- `src/main/java/ai/loomspan/internal/core/LoomspanSession.java:39`: resource completion, cleanup inventory and the attached store live on the session. Registration records the real mission, checks for an expiry race and starts cleanup asynchronously when needed. Traversal snapshots the local inventory and starts a separate virtual thread per expired action.
- `LoomspanSession.java:84`: completion sets the permanent admission flag first, then asynchronously terminates existing storage and requests cleanup. No new store is needed for unused sessions.

### Managed stream implementation

- `src/main/java/ai/loomspan/internal/vfs/ResourceOwner.java:7`: owner captures only MissionContext; service use does not manufacture a separate lifetime. `requireActive()` delegates to the lifecycle.
- `ResourceOwner.java:23`: Access tracks local delegate-operation count, closing and scheduled-close flags. Entry checks eligibility and local closing state. Leave schedules a pending close once all admitted operations have settled.
- `ResourceOwner.java:54`: explicit close always remains available; when idle it closes synchronously, and while operations are active it requests deferred close. Scheduled expiry close runs on its own virtual thread. Removal of cleanup registration and after-close bookkeeping happen in finally.
- `ResourceOwner.java:80`: tracked readers check admission, read into a newly allocated scratch array, then call owner.commit before copying to the caller array. Single-byte reads use the bulk wrapper. Skip, availability and reset also recheck eligibility after delegate return. Reset has a synchronized wrapper. Bulk InputStream convenience operations inherit the per-read wrapper.
- Access bookkeeping is also used by CountingDestination. Its operation accounting participates in safe close and discard and is separate from temporary input delivery arbitration.

### Metadata, shared cache and identity

- `src/main/java/ai/loomspan/internal/vfs/StoredResource.java:8`: the stored descriptor owns reference, filename, type, length and a volatile SHA-256 string. Views retain a separate original owner and share the registration's descriptor as their cache identity.
- `StoredResource.java:37`: digest authorizes entry, checks the shared volatile cache and rechecks via commit on cache hits. A miss opens a tracked reader, scans to EOF with try-with-resources and stores a successful digest inside a final owner.commit. IOException is wrapped with reference identity and its original cause.
- `StoredResource.java:57`: known stored length uses a delivery commit; host length is measured afresh with a tracked reader and final delivery commit. Host descriptors use negative length. Scans close their readers on success or failure. Existing digest code does not write the cache on incomplete scans or failed close.
- Filename, content type, reference, exists and readability check owner authority. Description exposes reference identity only. Filesystem, URL, URI and relative access are unavailable.
- `SessionLocalVirtualFileSystem.java:82`: direct-handle resolution calls the source handle's reference method and compares shared registration identity before creating the consumer-owned view. It does not treat an arbitrary matching reference string as proof of handle identity.
- `SessionLocalVirtualFileSystem.java:91`: registration validates repeatability, gets host filename outside store locks and then rechecks mission and session admission before installing a registration. Host streams open lazily through the source opener; host registrations create no owned file.
- `SessionLocalVirtualFileSystem.java:426`: owned-file readers increment pending before physical open and settle once on physical close. File verification preserves the registered filesystem identity. Host readers instead rely on owner tracking without a stored-file pending count.

### Publication and physical cleanup

- `SessionLocalVirtualFileSystem.java:125`: creation closes and verifies the destination before final authorization under the store monitor. Published descriptor and owned entry are installed together. Published paths remain claimed until session cleanup.
- `SessionLocalVirtualFileSystem.java:228`: settled pending work schedules one terminal pass once pending reaches zero. Cleanup reclaims owned entries independently, warns on failure, reconciles retained measured capacity and removes registry entries. Host originals are never included in owned deletion.
- `SessionLocalVirtualFileSystem.java:459`: CountingDestination distinguishes physical operations, close, finalization, abandonment and publication. Abandonment requests Access close and schedules incomplete discard only after physical close and finalization settle. A blocked application callback or caller creation source is not itself destination I/O.

### Java binding and model consumers

- `src/main/java/ai/loomspan/internal/core/JavaResourceInputBinder.java:109`: resource leaves resolve live managed handles and refs through RefResolver. InputStream parameters add both directly supplied streams and opened streams to the binding list. Resource/byte/text conversions retain ordinary type and mapper behavior.
- `JavaResourceInputBinder.java:140`: ordinary Spring readers opened under a binding are tracked under ResourceOwner even without a store. SkillResource readers are already managed and are not tracked a second time.
- `src/main/java/ai/loomspan/internal/core/SkillMethodBeanPostProcessor.java:324`: binding and method invocation share a finally closing the accumulated parameter streams, including partial binding failure. Close IOException is logged; it does not replace the method outcome.
- `src/main/java/ai/loomspan/internal/runtime/attachment/DefaultMissionInputMaterializer.java:140`: attachment materialization resolves handles using the argument resolver, validates wrapping, reads content to measure/hash with try-with-resources, then retains the Resource in LoomspanAttachment. Resource-marked forwarding and attachment-marked model media are distinct paths. The scan here is separate from StoredResource's metadata cache.
- `internal/runtime/step/StepLoopMissionExecutionEngine.java:675`: assigned-task failure recording uses the worker binding through the existing ExecutionStateService path. Timeout/interruption and step model failures use that same state service and lifecycle cancellation rather than a resource-specific outcome recorder.

### Focused tests and executable fixtures

- `src/test/java/ai/loomspan/internal/vfs/SessionResourceLifecycleTest.java:411`: blocked read currently asserts IOException and an unchanged caller buffer after expiry. This directly encodes the delivery rule being replaced. The neighboring blocked-close test verifies independent stream cleanup and immediate rejection of new operations.
- `src/test/java/ai/loomspan/internal/vfs/SessionHostResourceTest.java:156`: blocked metadata currently rejects even when the admitted delegate subsequently returns EOF. Other tests cover nonreading registration, shared successful digest, retry after failed scan, reference/cause identity and host-only terminal cleanup.
- SessionResourceLifecycleTest also covers delayed open, delayed cleanup notification, parent cancellation, publication winners, same-mission rebinding, source ownership, consumer independence and cleanup failures.
- JavaResourceBindingTest covers nested live leaves, partial binding cleanup, normal return, counterfeit/foreign/expired handles, cancellation and application mapper behavior.
- CallableResourceIntegrationTest, ExecutorResourceIntegrationTest, SharedJavaDiscoveryInvocationTest and ExecutorInputTransformIntegrationTest exercise Java roles, transformed references and conversion.
- BinaryResourceWorkflowIntegrationTest exercises cross-namespace reference workflows; BinaryResourceIsolationIntegrationTest exercises session isolation; BinaryResourceAdmissionIntegrationTest exercises deferred/nonreading admission. BinaryResourceLifecycleIntegrationTest exercises callable/executor timeout and shutdown. BinaryResourceModelWorkflowIntegrationTest captures actual planning/child media selection. ModelResourcePreparationIntegrationTest covers attachment preparation.
- Existing resource tests are the main fixtures; no external protocol fixture change is established by the read implementation. The Console REST/SSE/acquisition and consumed NDJSON boundary is not part of these resource paths.

## Surface Classification and Wiring

| Category | Existing evidence and exposure |
| --- | --- |
| Application API | SkillResource, SkillResources and ResourceWriter in ai.loomspan.api, plus the exact allowlisted v1 executor handoff. SkillResource extends Spring Resource and exposes reference/type/hash; requirements change behavior without requiring a new public type. LoomspanPublicSurfaceArchitectureTest is the executable allowlist. |
| Supported SPI | None established. VFS, resolver interfaces, public internal constructors and Spring wiring do not establish an application replacement contract. |
| Configuration and manifest contracts | Existing resource capacity and root settings; x-loomspan-resource and x-loomspan-attachment selection remain relevant. Read admission does not introduce syntax or configuration. |
| Persisted or serialized contracts | Session ref text and resource serialization are existing observable inputs/results; no new durable resource store or post-session resolution is present. |
| Ephemeral diagnostic formats | Resource failures retain reference identity and I/O causes; execution failure recording remains in ExecutionStateService. No independent cleanup outcome recorder exists. |
| Internal or accidentally exposed implementation | ResourceOwner, Access, StoredResource, SessionLocalVirtualFileSystem.Store, binder, resolver and lifecycle decomposition. Public modifiers and existing constructors here do not create supported API. |

## Documentation and Drift Classification

The in-checkout `agent-skills/loomspan-docs/SKILL.md` is version-aligned with this checkout and routes resource guidance to `references/java-api/java-skills.md`, `references/skill-authoring/input-contracts.md` and `standard-schemas.md`. The source-verification protocol and authoring coverage index were consulted after the production inventory.

Classification: **aligned** for existing mission authority, asynchronous session reclamation, binding cleanup and host ownership. Current guidance does not specify the ticket's precise late read/EOF/cache semantics; that is an explicit ticket-scoped documentation addition rather than evidence of a new unresolved behavioral choice. Relevant consumer surfaces are README's resource sections, SkillResource/SkillResources API documentation, Java skills guidance, authoring resource/attachment topics and `ai/thoughts/future/binary-resources.md`. These require the agreed native present-tense consumer limitations; historical audit artifacts remain separate.

## Architecture Documentation

Authority resides in the original MissionLifecycle. The session owns registration and cleanup inventory. Local Access state protects safe physical settlement; it does not decide mission eligibility. The store monitor settles publication versus abandonment. Capacity remains engine-wide. Retained reference text can be resolved by another authorized mission within the same session, while a retained expired handle still carries its original authority.

## Historical Context and Related Research

- `ai/thoughts/research/2026-12-20-mission-resource-ownership.md` maps removal of parallel resource authority.
- `ai/thoughts/research/2026-12-20-session-resource-storage.md` maps lazy session storage and publication.
- `ai/thoughts/plans/2026-12-20-mission-resource-ownership.md` records no deferred delivery assertion failures from its implementation; metadata/read simplification remains assigned to the current ticket.
- `ai/thoughts/plans/2026-12-20-session-resource-storage.md:135` records focused and full verification passing with explicit Mockito javaagent, with Windows symbolic-link privilege skips. It records no deferred failure. These are historical receipts, not checks run by this research.

## Research Method and Metadata

Read-only source searches and focused file reads used Windows-native PowerShell and rg. Running `C:/Program Files/Git/bin/bash.exe ai/scripts/spec_metadata.sh` failed before script execution with MSYS NtCreateDirectoryObject access denial. Equivalent metadata was collected with native git and Get-Date: commit 63b54022acc0debdc8c67cd676685197617b2a9c, main, loomspan-framework, 2026-12-20T02:32:32-08:00. No thoughts status identity was available; researcher is GPT-6. Initial checkout contained only the untracked current ticket. No commit or synchronization was performed.

## Open Questions

No developer decision remains. Planning must enumerate concrete late-EOF, partial-scan, cached-hit authorization, original-buffer, bulk-transfer and concurrent reader schedules alongside the integrated Java/model workflows; the existing assertions above describe the old executable delivery behavior and do not establish coverage of those requested semantics.
