# PR 40.4 — Register host-owned Spring resources and verify session storage

## Outcome

Let a session share a repeatable host file without copying it, charging for its storage or taking ownership of the original. Close the first verification gate for 40.1–40.4.

## Requirements

- Register host resources during authorized execution only. Validation, deferred preparation and release of unused admission must neither allocate references nor read bytes. The host keeps content stable and available through execution or admission release and supplies independent streams starting at byte zero.
- Reject known single-use sources including InputStreamResource and resources reporting isOpen() when wrapping is required. Use SkillInputValidationException before application execution with the field path, reason and a repeatable alternative. Never probe streams. Preserve ordinary direct Java bindings and explicit copies.
- Atomically register under a UUID alone in the shared path namespace, retrying UUID collisions. Retain the supplied filename including null and use filename MIME inference with octet-stream fallback. Allocate no file or slot. Share registration through the session with separate invocation handles.
- Track readers including metadata reads. Obtain length on demand and cache only a successful SHA-256 per registration. Preserve the resource identity and I/O cause on later failure. Keep file, location and relative lookup unavailable. Remove registrations and close Framework readers without touching host originals.
- Complete deferred internal verification of path identity, atomic storage, capacity, lifecycle and cleanup from 40.1–40.3.
- Use the same registration rules for direct `SkillResource` business inputs and marked executor and model fields, including transformed executor inputs. Leave ordinary direct bindings alone when a managed handle is unnecessary. Never rewrap an expired or foreign Framework handle as host content. A wrapper is a read-only view of a host-maintained source. Do not promise a snapshot.

## Acceptance criteria

- [ ] Two same-named files and an unnamed file retain independent references, correct metadata and original content with no storage charge. An explicit copy incurs normal charges.
- [ ] Admission and registration require no content reads. Known single-use sources fail with actionable diagnostics. Failed digest reads close streams and permit retry. Successful digests are shared.
- [ ] Producer expiry leaves registration available to later consumers. Completion, failure, cancellation and shutdown preserve host files and revoke readers.
- [ ] The internal storage gate demonstrates isolation, collision handling, concurrent limits, late writer revocation, shutdown deadlines and deletion failure accounting. Resolve outstanding defects in these contracts here.
- [ ] References contain only `ref://` and the UUID. Only the host filename informs type inference. Neither the basename nor the host directory enters the reference. A custom source that fails after admission reports the affected resource and original I/O cause. Validation and unused deferred admission leave no registration.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

UUID-only paths avoid basename collisions and disclosure of host directories. A host length check can consume an entire stream, and `isOpen() == false` cannot prove repeatability. Defer that I/O until requested. Cache successful digests across readers because the host commits to stable contents.

Requires 40.1–40.3. Establish internal wrapping and validation behavior. Wire each public receiving route in 40.5–40.8. Reserve end-to-end admission and model checks for 40.9.

This is ticket 4 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Host ownership, deferred admission, resource lifetime and concurrent storage guarantees meet here.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. Close internal storage verification here. Public integration continues in 40.5–40.9. Treat unrelated regressions separately.
