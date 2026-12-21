# PR 40.14 — Bind and forward resource descriptors across skills and model attachments

## Outcome

A PostgreSQL-style producer returns unnamed bytes as a session reference and
separate metadata columns. Its output JSLT builds an invoice descriptor. A
model can select and forward the full object to an email skill without reading
the file, or a receiving model can explicitly request the PDF to extract the
outstanding balance. The consumer controls access to the bytes.

## Requirements

- Complete [PR 40.13](loomspan-pr-40.13-resolve-resource-descriptors.md)
  first. Reuse its explicit resolver, metadata rules and single Java binding
  point. Follow the [settled V1 design and examples](../future/resource-descriptors.md).
  Deliver admission and consumption together so every advertised input form
  works in the receiving path.
- Keep authored and generated `type: string` shorthand. Internally expand
  leaves marked `x-loomspan-resource: true` or `x-loomspan-attachment: true`
  to accept a bare reference or the same closed object with a required
  complete `$resource` string and optional string-or-null `filename` and
  `contentType`. Reject malformed descriptors. The markers are mutually
  exclusive. False behaves as omission. Executors reject attachment requests.
- Preserve requiredness and explicit nullability at each nested property,
  array item and typed map value. A null leaf never permits a null
  `$resource` inside an object. Apply `enum`, `minLength`, `maxLength` and
  `format` equally to the bare string and the inner reference. Applying an
  enum to the whole object would reject valid descriptors. Applying it only
  to bare strings would let descriptors bypass it. Keep literal JSON intact.
- Without input JSLT, marked executor inputs receive managed handles, including
  when only output JSLT is present. Before input JSLT, validate shape, metadata
  and session availability even for dropped fields. Give JSLT the original
  descriptor JSON. Deliver its result unchanged without reapplying the input
  schema or resolving renamed or duplicated fields. An executor can select
  a final value through `invocation.resources().resolve(value)`.
- Bind Java descriptors once in `JavaResourceInputBinder`. Deliver effective
  metadata on `SkillResource`, the effective filename on Spring `Resource`,
  and original content through `InputStream` and `byte[]` with existing cleanup.
  Forwarding the full object preserves overrides. Java can reconstruct the
  map from `reference()`, `getFilename()` and `contentType()`. Returning a
  handle alone publishes reference text. No automatic metadata propagation.
- Resource-only model inputs verify availability and metadata while retaining
  full JSON through planning and child bindings without opening a reader or
  sending media. Only an attachment request selects media. Preserve limits,
  provider restrictions, applicable type and signature checks and diagnostic
  fidelity. A metadata declaration proves nothing about the bytes.
- For both forms, pass the effective attachment filename explicitly through
  Spring AI's `Media` builder when available. Leave it unset for unnamed
  resources. The MIME type and resource overload generates a name even when
  the textual descriptor carries the correct filename. Respect provider rules.
  Keep the Spring AI upgrade separate.
- Provider schema copies must show both forms and their constraints, retain
  `$resource` and omit Loomspan annotations. Keep compact examples, verbose
  rules and typed map guidance consistent with both markers. Describe enum
  restrictions on the reference. Generated Java descriptions for all four
  binary targets must acknowledge both forms when descriptions are absent or
  blank. Preserve nonblank authored `@SkillParam` descriptions exactly.
  String-only guidance risks losing metadata during model forwarding.
- Update the README and Loomspan authoring skill following the design's
  documentation criteria. Lead with **Does the model need to read the file?**
  Explain the shorthand, include the three-row decision table and show two
  complete receiving skills using the same `invoice.pdf` descriptor. Explain
  who reads the bytes and what each model receives.
- Use standard JSLT and existing APIs. Exclude PostgreSQL or email extension
  changes, SQL policy, custom transforms, automatic output detection,
  descriptor-specific model instructions, new attachment configuration,
  content detection and media conversion.

## Acceptance criteria

- [x] Direct and child calls accept equivalent bare and descriptor references
  under both markers and reject the same constraint violations, including in
  mixed arrays and typed maps containing live resources. Nulls, unknown keys,
  false or conflicting markers, literal fields and executor attachment
  rejection follow the contract.
- [x] A producer, output transform and consumer exchange real session bytes.
  The same object remains JSON in a literal field and resolves at a marked
  field. Invalid metadata and unavailable references fail before input JSLT
  even when dropped. Renaming or duplicating a descriptor retains metadata.
  Selecting only `.document."$resource"` yields original metadata.
- [x] All four Java targets work at top level and nested positions with one
  resolution per selected input. Explicit map forwarding preserves metadata
  across repeated calls. Returning a handle retains bare reference behavior.
- [x] Ordinary and planned calls expose accurate provider schemas and
  consistent guidance, including defaults and exact authored descriptions.
  Resource-only planning and child forwarding preserve the descriptor with
  no reads or media until the selected consumer requests content.
- [x] Serialized OpenAI Responses file parts carry `invoice.pdf`, the expected
  MIME type and original bytes for both a named bare reference and an unnamed
  resource with a descriptor filename. Verify independently of the text
  shown to the model. Unnamed fallback and existing media checks still work.
- [x] Both documentation surfaces show full descriptor forwarding to an email
  skill that reads the bytes and an attachment model extracting the PDF
  balance. The supported Java surface remains unchanged and passes its
  architecture check.

## Accepted Architectural Complexity

- **Shared runtime cost** — Low while the following ownership boundaries hold.
- **Accepted** — Keep authored and generated canonical schemas unchanged in
  shape. Define one internal expansion of marked leaves for runtime validation
  and provider schemas. It owns both representations, the closed descriptor
  shape, reference constraints and nullability. Keep compact and verbose
  guidance concise and let the expanded schema describe the object. Do not
  add general union syntax, a union renderer or a second descriptor definition.
- **Architectural boundaries** — Delegate resource interpretation to
  [PR 40.13](loomspan-pr-40.13-resolve-resource-descriptors.md). Java binding
  converts the resolved handle. Untransformed executor input receives the
  handle. Reuse the same preparation behavior for input JSLT and resource-only
  model inputs to verify the resource and preserve its original JSON. Only
  attachment inputs materialize model media through the existing media path.
  Keep existing dispatch, lifecycle, cancellation, execution context, child
  input assembly, result publication, storage and accounting mechanisms.
  Forward metadata in JSON without cross-skill tracking.

## Execution profile

- **Recommended:** Full 6-Step Pipeline
- **Confidence:** high
- **Rationale:** This changes shared schema validation, serialized provider
  contracts and resource consumption across Java, executors and model calls.
- **Reassessment triggers:** none.

## Pipeline notes

Development is pre-deployment. Make breaking changes within scope and update
affected callers, fixtures and tests directly. Omit compatibility shims,
aliases and migrations. Document only the resulting behavior without migration
references or historical comparisons.

## Execution notes

Implementation preserves the accepted shared schema expansion, resolver, Java binder and media ownership boundaries. The unrelated developer change in ai/commands/review_ticket.md appeared during implementation and was preserved; it is outside this ticket's implementation scope. No commit or synchronization was performed by Step 5. Verification details and source/test evidence are recorded in the implementation plan.
