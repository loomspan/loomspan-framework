# PR 40.2 — Enforce operator resource budgets during streaming writes

## Outcome

Let embedded hosts independently bound file size, session use and total engine storage even when producers run concurrently or cannot predict their output size.

## Requirements

- Bind `loomspan.resources.directory` with default `${java.io.tmpdir}/loomspan-vfs`. Bind `max-resource-size`, `max-session-size` and `max-engine-size` as Spring DataSize values and `max-resources-per-session` as a count under the same prefix. Omitted or zero limits are independently unlimited. Reject negatives at startup with the setting name. Only operators control these settings.
- Reserve a slot before creation, including empty files. Reserve bytes before accepting each write through either creation form. Enforce all positive limits inclusively across active writes, branches, retries and sessions sharing an engine. Identify the violated setting and value. A caught write failure must still prevent publication.
- Charge only Framework-created storage, including explicit copies. Exclude host registrations, repeated reads, other engines and prior processes. Keep model attachment limits independent.
- Roll back failed writes after cleanup. Release successfully deleted content exactly once. Retain unreclaimed bytes against the engine for its remaining lifetime without tracking failed paths for retry.
- Bind through `LoomspanProperties`. Neither skill YAML nor executor configuration can override a budget. A lower aggregate limit still applies when the individual limit is higher. Count incomplete writes and storage pending deletion. Release the failed write’s slot, path and byte reservations only after cleanup succeeds.

## Acceptance criteria

- [ ] Defaults, independent overrides, invalid settings and operator-only control behave as specified.
- [ ] Exact limits succeed. One extra byte or slot fails without partial publication or damage to existing files, including empty files and unknown-length streams.
- [ ] Concurrent writes cannot overspend a shared balance. Deletion restores only reclaimed capacity, even across sessions. Reads and sharing incur no extra charge.
- [ ] A file can exceed the attachment limit while remaining available for ordinary skill consumption.
- [ ] Child skills and retries share their root session budget. Competing sessions in the same engine share the engine budget even before close. Independent engines sharing a directory do not charge one another.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

Checking only at close lets an unbounded stream fill the volume. Slots also bound empty files. Hosts choose their own budgets and manage physical capacity across engines. Cloud provisioning, finite deployment overrides and crash recovery belong outside Framework. Unlimited budgets must never block startup or execution.

Requires 40.1. Supply accounting for the cleanup path owned by 40.3. Verify the combined behavior including host exemptions at 40.4. Model delivery is checked in 40.8–40.9.

This is ticket 2 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Concurrent reservations and deletion accounting affect the entire engine.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.4 owns the storage gate. Treat unrelated regressions separately.
