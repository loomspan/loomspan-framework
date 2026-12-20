# PR 40.7 — Resolve resource inputs consistently across schemas and executor transforms

## Outcome

Let the receiving contract distinguish a file from identical literal text, even when JSLT rearranges the input. Close the Java and schema verification gate.

## Requirements

- Replace x-loomspan-runtime-ref-capable with x-loomspan-resource across authored and generated inputs. Reject the retired spelling. Allow boolean metadata only on input string leaves including nullable ones. Output references are strings. Generate true for SkillResource, Resource, InputStream and byte[]. Preserve requiredness, nullability, nested properties, array items, map values and conservative dispatch eligibility.
- Every non-null marked JSON value must be a complete well-formed ref:// string. Verify live session availability before use even when a transform drops the field. Identify the failing path. Preserve direct Java inputs and repeatability checks. Unmarked, false and open fields in explicit contracts retain literal text unless attachment handling applies. Generic untransformed executor inputs recursively resolve complete references only.
- Without input transforms, bind marked executor references and repeatable host resources to managed handles. For direct and child input transforms validate assembled business input first. During authorized execution register marked host files without reading them and substitute UUID strings in a detached input. Keep verified references unchanged. Reject remaining live handles before JSLT, including generic or unmarked host inputs. Never serialize host bytes into traces or transform input.
- Run JSLT once. Deliver its JSON object unchanged and let the executor explicitly resolve selected values. Matching by value would corrupt identical captions. Output-only transforms preserve automatic input binding. Output JSLT requires exactly one JSON value, including a quoted reference or structured result.
- Complete deferred public Java, executor and binding checks from 40.5–40.6.
- Keep marked resource and attachment shapes ineligible for automatic dispatch even when wholly bound. Preserve child binding projection and validate the assembled receiving contract. Reject plain JSON strings even for marked byte arrays. Remove inline string suggestions from generated guidance. Preserve supported direct Java byte arrays. Register marked host resources before JSON compatibility checks. Reject any remaining live input handles on the transformed route. Never resolve generic references before JSLT.

## Acceptance criteria

- [ ] The same reference binds as a document and remains text as a caption, including via child_result at the whole result or a nested field. The retired annotation fails compilation. Plain or malformed marked JSON values fail validation and unavailable references fail during authorized execution. Missing and nullable inputs retain declared semantics.
- [ ] One executor consumes both automatic and transformed inputs. A transformed host file can move to a new field without opening or mutating the source. Generic child references reach JSLT as strings. Unmarked live handles fail JSON admission on the transformed route. Output transforms reject bare text.
- [ ] The Java gate demonstrates public creation, return conversion, injection, nested typed binding, explicit resolution, lifetime enforcement and input validation for both roles. Resolve outstanding defects from these checks here.
- [ ] `child_result` with `path: ""` transfers a bare reference and `path: /document` selects a structured one. An unknown marked value fails even if JSLT drops it. A renamed document and identical caption remain strings after JSLT. Explicit resolution opens only the selected value. Transform failure leaves host contents intact. Fully bound resource contracts retain model dispatch.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

The receiving schema expresses intent only before JSLT. Transforms can rename, duplicate or drop fields, so applying the old schema to transformed output or inferring intent from equal strings is unsafe. `resolve(Object)` lets a single executor accept a bound handle or transformed string without knowing which route supplied it.

Requires 40.6. This ticket owns the shared annotation contract and Java execution routes. 40.8 owns model availability checks, attachment declarations and delivery. 40.9 verifies the complete workflow.

This is ticket 7 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Changes authored and generated schemas, transform admission and executor behavior.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. Close Java and schema verification here. Model integration continues in 40.8–40.9. Treat unrelated regressions separately.
