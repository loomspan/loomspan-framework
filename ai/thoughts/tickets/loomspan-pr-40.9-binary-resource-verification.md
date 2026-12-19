# PR 40.9 — Verify binary resource workflows across the supported Framework surface

## Outcome

Finish PR 40 with one coherent, documented capability that works end to end in an embedded application and leaves no deferred integration or verification obligations.

## Requirements

- Close all recorded deferrals from 40.1–40.8. Supply missing evidence and fix in-scope defects. Verify public execution without relying on manually populated VFS files, private session access or application cleanup of Framework files.
- Exercise generation, forwarding, optional analysis and upload in one session across namespaces. Cover both Java roles, creation forms, direct and structured returns, nested binding, transforms and selective media. Show a durable provider key can reach the host while temporary references cannot retrieve bytes after completion.
- Verify SkillTemplate and AdmittedSkillInvocation including validation, deferred handoff and unused release. Ensure no premature registration, content reads or serialization of host bytes during recording. Confirm original host files survive every exit.
- Verify both roles under cancellation, leaked readers, blocked writers, concurrent consumers, delayed deletion and graceful shutdown. Confirm session isolation, path containment, shared roots, capacity recovery and retained charges for failed deletion using evidence from earlier gates where sufficient.
- Reconcile README, supported-surface tests, authoring guides, configuration examples, fixtures and diagnostics with the final contracts. Keep the public allowlist closed. Exclude provider implementations, Cloud provisioning and orphan recovery.
- Check the combined behavior of all three decisions across ticket boundaries. Nested Java objects retain live managed handles. A marked host file reaches model planning and child bindings as one stable reference without a read. Executor attachment declarations fail at definition compilation, including with input transforms. Verify that a reference from another session never retrieves its bytes even if the new session independently publishes the same path.

## Acceptance criteria

- [x] The complete workflow succeeds through supported application APIs. Parent and child model requests demonstrate independent media choices. Results preserve exact reference text or durable identifiers as intended.
- [x] Immediate and deferred entry points respect ownership and lifetime. No retained stream, handle or result gives post-session access, including when cleanup is delayed.
- [x] Storage, Java and model verification obligations are resolved. The final checkout builds and passes the Framework regression suite and LoomspanPublicSurfaceArchitectureTest. No intentional intermediate failures remain.
- [x] The same path can identify different content in separate sessions. Unknown references in fresh sessions fail. Retained handles cannot bypass expiry. A host receives an exact bare reference as text or a durable provider identifier without any Framework lookup or release API.
- [x] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

The final gate exists because declaration, admission, binding, delivery and cleanup span multiple commits. Check their interaction through the supported entry points. A local upload stand-in can demonstrate durable handoff without selecting an external provider or adding deployment infrastructure.

Requires 40.8 and all preceding local commits. This is the final PR 40 gate. Reuse reliable evidence from the storage and Java gates and cover outstanding interactions across them.

This is ticket 9 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** End-to-end assurance spans public contracts, isolation, concurrency, model delivery and serialized diagnostics.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check the earlier PR 40 plans and ticket execution notes for outstanding work. Recheck the combined checkout against all nine tickets, even if the last commit is small. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- This gate must leave the complete series green. Resolve any outstanding compilation failures and deferred checks before completion.


## Execution notes

Implementation and final verification are recorded in
`ai/thoughts/plans/2026-12-19-loomspan-pr-40.9-binary-resource-verification.md`
and its companion testing plan. The final clean package passed 2715 tests with
zero failures/errors and two inapplicable historical opt-in diagnostic skips;
all mandatory real-link checks executed without skips and all eight public
surface architecture tests passed. The final ledger closes the assigned
40.1–40.8 deferrals. Object admission preserves live Resource leaves and ordinary
configured mapper semantics. Public fixtures cover cross-namespace optional
analysis/upload, immediate/deferred ownership, actual standard/planning media,
session-relative text versus captured handles and both Java roles under
concurrent consumption and timeout/shutdown cutoff. No commit or sync performed.
Fresh independent pipeline review remains the next stage.
