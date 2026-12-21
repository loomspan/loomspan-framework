# PR 40.13 — Resolve session resource descriptors with consumer-specific metadata

## Outcome

A producer may know a file's name and MIME type only after creating the bytes.
Let an executor use ordinary JSLT to pair an existing session reference with
that metadata. A consumer can explicitly resolve the JSON through
`SkillResources.resolve(Object)` and read the original content under the
supplied name without changing what other consumers see.

## Requirements

- Follow the [settled V1 design](../future/resource-descriptors.md). This is
  the first of two tickets. Deliver explicit resolution, generic executor
  traversal and the Java binding change here. Leave automatic descriptor
  admission at marked leaves, model behavior and the full authoring examples
  to [PR 40.14](loomspan-pr-40.14-bind-resource-descriptors.md).
- Accept a closed JSON object such as
  `{"$resource":"ref://report","filename":"invoice.pdf","contentType":"application/pdf"}`.
  Require only `$resource`, a complete reference string. Reject unknown keys
  and absent, null, malformed or nested references. Optional metadata accepts
  strings or null. Null and omission both mean unspecified. Identify the
  offending property on invalid metadata.
- Use the supplied filename, then the original, then null. Preserve valid
  names exactly. Reject blank descriptor names, `.`, `..`, either path
  separator and control characters. Names never select storage paths.
- An explicit descriptor MIME type wins, including `application/octet-stream`.
  Parse it with Spring Core `MimeTypeUtils` as at creation. Reject malformed
  types and wildcard types or subtypes. Otherwise retain a specific original
  type even when the filename disagrees. For an absent or octet-stream
  original, use `URLConnection.guessContentTypeFromName` on the effective
  filename with octet-stream fallback. Treat declared and inferred stored
  octet-stream identically. Do not inspect bytes or track provenance.
- Reuse session reference parsing and authority checks. Preserve identity,
  length, digest, repeatable independent reads, cancellation and lifetime.
  Describing or forwarding a resource must not open a reader, copy bytes,
  register another resource, charge storage again or mutate shared metadata.
  A read-only view is one option. Explicitly resolving a live handle retains
  its effective metadata after ownership checks. Resolving its reference
  string returns the original metadata.
- During generic executor traversal, keep any object containing a `$resource`
  key opaque, including malformed objects. Preserve all its contents without
  validation or inner reference resolution. Continue recursive bare reference
  resolution elsewhere in untransformed generic input. Keep transformed
  input JSON. Never scan producer output for descriptors.
- Retain Java schema validation. Resolve each Java skill resource input once
  in `JavaResourceInputBinder`, including nested inputs. Pass original Java
  arguments through `ExecutionCoordinator` without preliminary resolution.
  Keep executor preparation and model materialization separate. Preserve
  typed conversion, authority checks and binder-owned stream cleanup.
- Document explicit resolution, generic traversal and handle versus reference
  behavior in the README and Loomspan authoring skill. Keep the existing
  supported Java API. No new helper API, SPI, custom JSLT function, output
  annotation, extension-specific mapping or serializer.

## Acceptance criteria

- [ ] An executor output transform pairs unnamed session bytes with row
  metadata. A generic consumer receives the intact object and can resolve it
  explicitly. Malformed objects remain untouched until selected. Sibling bare
  references and ordinary business JSON retain their intended behavior.
- [ ] A reference-only descriptor works. Null metadata, zero bytes, duplicate
  display names, conflicting extensions, inferred PDF and explicit octet-stream
  follow the rules above. Invalid shape, names and types fail diagnostically.
- [ ] Two views can describe the same content independently without reads or
  extra storage at resolution. Re-resolving a live view preserves overrides.
  Bare references, direct Java handle results and nested `@JsonValue` results
  retain reference semantics. Readers, digest, length and original metadata
  remain correct. Foreign, expired and counterfeit handles fail, and session
  isolation and cancellation still hold.
- [ ] Direct and child Java calls resolve each selected input once. Streams
  close on success and when a later reference fails after an earlier stream
  opens. Binding failure prevents the skill method from running.
- [ ] Supported documentation accurately describes the delivered behavior
  and the public surface architecture check passes without new API.

## Accepted Architectural Complexity

- **Shared runtime cost** — Low. Descriptor interpretation stays within the
  existing resource service. Java binding removes a duplicate resolution.
- **Accepted** — The resolver behind `SkillResources.resolve(Object)` owns
  descriptor interpretation, metadata validation and precedence, reference
  resolution and handle creation for explicit callers and PR 40.14 consumers.
  Generic traversal only recognizes the reserved key to preserve opaque JSON.
- **Architectural boundaries** — Keep authorization, identity, lifetime and
  storage accounting with the existing session and VFS owners. Use
  `JavaResourceInputBinder` as the sole Java input resolution point. Keep
  stream cleanup in the existing Java invocation scope.
- **V1 limitations** — An earlier stream may open before a later reference
  fails. The invocation closes the stream and skips the skill method.

## Execution profile

- **Recommended:** Full 6-Step Pipeline
- **Confidence:** high
- **Rationale:** This changes the public resolution contract and touches
  invocation authority, reader lifetime and Java binding.
- **Reassessment triggers:** none.

## Pipeline notes

Development is pre-deployment. Breaking changes within scope are expected.
Replace superseded paths and update affected callers and tests directly.
The change in Java failure timing is intentional. An earlier stream may open
before a later unavailable reference fails. Do not add compatibility shims,
aliases or migrations. Document only current behavior without migration
references or historical comparisons.
