# PR 40.3 — Revoke resource access at invocation and session boundaries

## Outcome

Keep published files available to later skills while ensuring a finished or cancelled invocation cannot continue using its handles, readers or writers.

## Requirements

- Apply existing mission cancellation and shutdown deadlines. Track readers including those opened during parameter binding. On return, failure or cancellation, revoke invocation authority and close outstanding readers independently of other invocations. End all session access at logical completion even when physical cleanup is delayed.
- Coordinate cancellation with publication. Revoke writes, close Framework destinations and discard incomplete content. A late source or callback cannot resume or publish even if it ignores interruption or catches an error. Never close a caller-supplied creation source. A publication that wins the race remains session-owned.
- On session success, failure or cancellation make one best-effort cleanup pass as soon as outstanding filesystem operations safely permit. Delete only owned content inside the session boundary without following links outside it. Leave shared parents, unrelated sessions and traces alone. Warn and continue on deletion failures, preserve the invocation outcome and retain unreclaimed charges.
- Respect graceful shutdown and cutoff even for blocked I/O. Add no stream monitor, independent timeout, shutdown hook, extra wait, retry, startup scan or periodic sweep. Hosts manage crash leftovers. Keep results free of leases and post-session lookup.
- Use `MissionLifecycle` and `MissionWorkExecutor` for cancellation and shutdown authority and `LoomspanSessionRunner` for session completion. Allow admitted work to finish during graceful shutdown, then revoke at cutoff. Separate immediate loss of access from potentially slow stream closure and deletion. Do not retain failed paths for later work.

## Acceptance criteria

- [ ] Retained handles and streams expire on their own invocation boundary. Another invocation retains independent access to published content until its authority ends.
- [ ] Both cancellation race outcomes preserve publication rules. A blocked copy or callback cannot extend shutdown, write after revocation or publish late.
- [ ] All session outcomes revoke access immediately and trigger bounded cleanup. Failed deletion preserves the original outcome and charge without a second attempt.
- [ ] Two engines sharing a root leave each other's files, pre-existing directories, link targets and trace data untouched.
- [ ] Even with physical close or deletion blocked, expired handles cannot open readers, retained streams cannot read or write and a late callback cannot publish. A successful creation remains resolvable through another invocation’s own handle until session completion.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

Application code can ignore interruption and a filesystem can block. Tying revocation to physical return would prolong authority beyond the execution deadline. Applications keep any bytes already copied out through authorized reads.

Requires 40.1–40.2. Integrate with the existing mission lifecycle and session completion path. 40.4 verifies the internal lifecycle. 40.5–40.6 attach the Java roles and 40.9 checks both publicly.

This is ticket 3 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Cancellation, shutdown and physical reclamation have distinct timing and concurrency requirements.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.4 owns the storage gate. Treat unrelated regressions separately.
