# PR 40.8 — Forward references and deliver explicitly requested model attachments

## Outcome

Let a planner route a large file without reading it while a child can independently request the file as model media.

## Requirements

- For x-loomspan-resource true on a model input, verify active session availability before any model call. Register repeatable direct host files once per marked field during authorized execution only. Use the same full reference string in planning, later steps and child bindings without changing caller input, reading content or sending media. Apply this even when attachment lists are empty. Ordinary unmarked strings stay literal.
- Define x-loomspan-attachment as boolean on model input string leaves including nullable ones. False means omitted. Respect nested properties, arrays, maps, optional omission and allowed nulls. Reject object declarations and remove media_type and allowed_content_types. At schema compilation reject both flags true with the field path and both names. Reject attachment true anywhere on executor inputs at definition compilation, including transformed executors. Point authors to x-loomspan-resource because executors receive no Framework model media.
- For attachment true, resolve a reference or accept a repeatable direct Spring resource. Require readability and enforce loomspan.session.attachments.max-size independently of storage. Use recorded contentType() for managed resources, including explicit MIME overrides, and filename inference with octet-stream fallback for ordinary sources. Send MIME and resource to Spring AI. Preserve actual type in descriptors and traces.
- Remove media categories, MIME allowlists, single-allowed-type fallback and image signature checks across runtime, diagnostics and fixtures. Consumers own format policy. Surface provider failures normally. Preserve media for subsequent requests of the requesting skill only.
- Preserve a supplied marked reference unchanged. For a host file substitute the full `ref://<uuid>` in the execution input used by both model rendering and child bindings. Never register during validation or deferred admission. Reject known single-use wrapping inputs with `SkillInputValidationException` and an actionable field path before model work. Apply boolean flag rules consistently to schema compilation, traversal, binding projection and dispatch eligibility.

## Acceptance criteria

- [ ] Standard and planning execution validate marked inputs before model work. A host file reaches the planner and bound upload child through one stable reference with no content read until consumed. Unknown marked references fail before any request.
- [ ] Nested, nullable, omitted and false flags behave consistently. Invalid combinations, attachment objects and executor attachment requests fail with actionable diagnostics. Dispatch eligibility treats false as absent.
- [ ] Only the requesting skill receives media. Parent requests remain reference-only after an analysis child. Explicit MIME parameters, misleading filenames, unknown extensions and unnamed sources retain the intended type.
- [ ] Oversized, unreadable and single-use attachments fail before delivery. Large resources still transfer through ordinary skill calls. Descriptors, traces and fixtures reflect the effective MIME contract.
- [ ] Both flags false, either alone, explicit false beside true and separate flags on different model fields compile. A nested executor attachment true fails with its field path and resource alternative even with JSLT. A direct host file in a reference-only planner produces no media in initial or later requests. A child requesting the same reference as media receives its recorded type.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

Execution type alone cannot tell coordination from analysis. Repeating a large attachment on every planning step consumes context and cost. Check the no-attachment path in `StepLoopMissionExecutionEngine.planningInput`, which can otherwise reuse the original host object. Only an explicit attachment requests media. MIME metadata describes content without proving its format. An upload can accept any file while a format-specific consumer can validate it.

Requires the 40.7 Java and schema gate. Cover both standard and planning paths. 40.9 owns outstanding cross-workflow tests and final regression verification.

This is ticket 8 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Changes model requests, schema compatibility, traces and child input propagation.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.9 owns the final integration gate. Treat unrelated regressions separately.
