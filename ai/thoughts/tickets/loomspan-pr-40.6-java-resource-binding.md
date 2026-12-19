# PR 40.6 — Bind resources to Java skill parameters, records and DTOs

## Outcome

Let ordinary Java skills generate and consume resources while keeping business inputs strongly typed, including documents grouped with related fields.

## Requirements

- Inject invocation-scoped SkillResources into @SkillMethod and exclude only that service from business inputs. SkillResource is a real business input. Recognize SkillResource, Spring Resource, InputStream and byte[] as resource leaves in generated schemas. Use the existing generated marker mechanism for this step. 40.7 owns the single coordinated rename to `x-loomspan-resource` and enforcement across all schema consumers.
- For session references support all four target types. Wrap repeatable direct host resources for SkillResource with pre-execution validation. Preserve ordinary supported direct Java inputs and stream bindings. Track Framework-opened readers through binding failure, invocation return, exception and cancellation.
- Support live SkillResource values inside records, DTOs, arrays, collections and string-keyed maps, including nested combinations. Preserve application property naming and conversion of ordinary values. Construct typed objects without reading or serializing managed handles. Jackson @JsonValue emits a string and cannot reconstruct invocation authority during whole-object conversion.
- Use the shared creation, lookup and result behavior from 40.5. Keep the access model invocation-scoped with no public session service or extension SPI.
- Apply the same ownership checks to nested and top-level handles. For direct host files validate repeatability without reading before invoking application code. Register only during authorized execution. Never treat an expired or foreign SkillResource as an ordinary host resource. Ordinary byte or stream consumption can read content. Binding a managed handle must not.

## Acceptance criteria

- [ ] A generating skill exposes only business parameters and can return a handle directly or within a structured result. A consuming skill receives the same content through each supported leaf type.
- [ ] A record containing a key and document and a DTO with nested collections of resource-valued maps receive usable live handles from references and host files. Custom naming works. Binding a handle opens no stream and never serializes it.
- [ ] Known one-shot wrapping inputs fail before user code with the field path and alternative. Ordinary supported direct inputs remain usable. Retained handles and Framework readers expire on every exit path.
- [ ] An injected service and a business `SkillResource` can coexist. Only the latter appears in the generated input schema. A consumer can open its own reader after producer return, and neither object can grant access after the consumer exits.
- [ ] Affected Loomspan documentation describes the supported behavior and examples in present tense without change history.

## Context

The schema generator discovers resource leaves inside records. Existing record coverage that converts resources into byte arrays does not establish handle preservation. A record such as `UploadRequest(String key, SkillResource document)` must receive the same usable resource authority as separate parameters. This applies even inside a DTO containing a list of records with resource-valued maps.

Requires 40.5. Own Java declaration and binding behavior here. 40.7 completes strict schema semantics and verifies both Java roles together. Avoid a temporary marker alias.

This is ticket 6 of 9 for GitHub PR 40. Read [Session-scoped binary resources](../future/binary-resources.md) for the binding V1 contracts, rationale and verification examples. This ticket defines which part to deliver. Resolve routine details using Framework conventions. A missing detail or different existing behavior alone does not reopen a decision. Work in numeric order with one local commit per ticket. Do not push or sync between tickets.

## Execution profile

- **Recommended:** Full 5-Step Pipeline
- **Confidence:** high
- **Rationale:** Reflection, generated contracts, application mapper behavior and reader lifetimes interact across nested types.
- **Reassessment triggers:** Reassess scope if checkout evidence conflicts with a settled contract or a prerequisite is missing. Obtain agreement before changing the contract.

## Pipeline notes

- Check prior PR 40 plans or ticket execution notes for work assigned here. Tests may be grouped at the named gates. Carry deferred callers, fixtures, tests and build repairs into the owning ticket through the implementation plan (ticket execution notes if no plan). Identify the exact outstanding obligation and ticket number so it survives a fresh session. Run `LoomspanPublicSurfaceArchitectureTest` after production type changes. Record blocked checks as unrun and repeat them when unblocked.
- Loomspan is in development with no deployments. Destructive changes within this scope are expected and authorized. Replace or remove obsolete APIs, schemas, configuration, code, fixtures and tests directly. No compatibility shims, aliases for retired names, legacy paths or deprecation periods.
- Update affected README sections, Loomspan authoring guides and examples as native feature documentation. Omit migration notes, before-and-after comparisons, implementation narratives and references to tickets or rollout stages.
- Intermediate local commits may leave partial integration or a broken build where the ticket boundary warrants it. Avoid temporary workarounds. Record each expected failure or unrun check, its reason and its owning follow-up ticket. 40.7 owns the Java and schema gate. Treat unrelated regressions separately.
