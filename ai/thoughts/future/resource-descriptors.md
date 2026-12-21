# Resource descriptors

## How to resume

Use the Windows checkout at `C:\opendev\code\loomspan-framework`.
Read the repository guidance and this file. The session resource implementation
is in place. **V1 design is complete. Descriptor support remains a proposed
Framework enhancement.** The four original design decisions, five review
refinements and authoring documentation requirements are settled. There are
no open V1 decisions.

### Reviewing V1 in a fresh context

Review the agreed workflow for contradictions, missing behavior that would
block a stated use case, and material implementation risks. Check claims
against the current code and tests. Distinguish the existing resource
implementation from the proposed descriptor support. A code path that needs
to change to support descriptors is expected.

Treat the V1 scope, syntax, precedence, forwarding rules and model behavior
below as settled. Design preferences and possible future conveniences are
outside this review. Provider schema compatibility and the application of
existing attachment checks are verification tasks. If concrete evidence
conflicts with an agreement, cite the evidence, show the affected workflow
and explain the tradeoffs. Discuss one such conflict at a time and obtain
agreement before changing the design. A review with no findings is valid.

For implementation planning, fill in routine details from code and tests.
Framework is in development with no deployments to migrate. Make breaking changes when they
simplify the design, update affected callers and tests directly, omit shims and
migrations, and document the resulting behavior without historical comparisons.

## Settled design

**V1 scope.** Cover the workflow where a producer creates session bytes, an
author constructs a descriptor in JSLT and a consumer resolves it with the
supplied metadata. Preserve existing Framework behavior elsewhere wherever
possible. Defer conveniences and additional features until concrete use cases
justify them.

A producer can describe existing session bytes with a filename and content
type, even when those values become known only after resource creation.
Combine an explicit **`$resource` property on the producing side** with
**explicit resource consumption on the receiving side**.

- Keep bare `ref://` strings for ordinary resource exchange. The descriptor
  is an additional JSON representation. Its `$resource` value is a complete
  reference to an existing resource in the active session. The metadata
  properties are `filename` and `contentType`.
- Use ordinary JSON construction in standard JSLT. No custom function,
  output annotation, new expression language or extra transformation phase
  is needed. The producer creates a JSON object. Only the underlying
  producer of the bytes calls the resource creation API.
- The receiving contract must request a resource. Extend the
  `x-loomspan-resource` contract for that purpose. A consumer explicitly
  resolving a selected value through `SkillResources.resolve(Object)` also
  expresses intent. Plain business JSON remains data even when it contains
  the exact same fields. Never scan all output objects for descriptors.
- Give a resource consumer a `SkillResource` exposing the applicable metadata
  and the original bytes. Preserve reference identity, byte count, digest
  and lifetime. No copying, second VFS registration, mutation of the original
  resource or change visible to other consumers. A lightweight read-only view
  is a possible implementation.
- The descriptor conveys no extra authority. Use Framework's existing reference
  parsing, session checks and resource lifetime rules. Keep filenames descriptive
  and separate from storage paths. A descriptor cannot grant access to a file,
  URL, another session or expired content.

### Receiving schema and descriptor shape

- Keep `type: string` with `x-loomspan-resource: true` as the shorthand for
  either a bare reference or a descriptor. Framework expands the marked leaf
  internally for validation. Use the same rule for authored and generated Java
  input schemas, including nested properties, array items and typed map values.
  Each selected value is one resource. Preserve requiredness and allow a null
  value only when the leaf explicitly permits null. The shorthand deliberately
  keeps authors from having to spell out a union or repeat the descriptor
  schema. A false marker behaves as omission.
- For both resource and attachment markers, apply the same string constraints
  (`enum`, `minLength`, `maxLength`, `format`) to the bare reference and
  the descriptor's `$resource` string in validation and provider schemas.
  An outer scalar enum would reject every descriptor. Applying it only to
  the bare string would let a descriptor bypass it. For example, with
  `enum: ["ref://accepted"]`, reject both `"ref://other"` and
  `{"$resource":"ref://other"}`. A nullable leaf still requires a non-null
  reference inside any supplied descriptor.
- A descriptor is a closed object. Require `$resource` alone and accept only
  a complete reference string there. Reject missing, null, malformed or nested
  references and unknown properties at resource consumption. The optional
  `filename` and `contentType` each accept a string or null. Omission and null
  both mean unspecified. A descriptor with just `$resource` is valid.
- Under explicit schemas, ordinary literal fields retain JSON unchanged.
  Generic executor traversal treats any object containing a `$resource` key
  as opaque, even if malformed. Preserve the whole object without validating
  it or resolving strings inside it. Continue recursive bare reference
  resolution elsewhere. An executor can explicitly select the preserved value
  with `SkillResources.resolve(Object)` for validation and resolution.

### Metadata precedence

- Explicit descriptor metadata overrides existing metadata for this consumer
  only. Missing and null values leave the corresponding choice to the rules
  below. The original resource and other consumers remain unchanged.
- Use the descriptor filename, then the original filename, then null. Reject
  blank descriptor filenames, `.`, `..`, either path separator and control
  characters. Preserve valid names exactly.
- Use an explicit descriptor content type first, including an explicit
  `application/octet-stream`. Parse it with Spring Core `MimeTypeUtils` as at
  creation and reject malformed values and wildcard types or subtypes.
- Otherwise retain a specific original content type even when the new filename
  suggests a different type. If the original type is absent or
  `application/octet-stream`, infer from the effective filename using
  `URLConnection.guessContentTypeFromName`, falling back to
  `application/octet-stream`. Treat stored octet-stream the same whether it was
  declared or inferred. No provenance tracking is needed.
- Fail resolution on invalid descriptor metadata and identify the offending
  property in the diagnostic. Do not inspect bytes to establish metadata.

For example, renaming `original.pdf` to `invoice.txt` retains an existing
`application/pdf` unless the descriptor explicitly overrides the type.
Giving unnamed octet-stream bytes the name `invoice.pdf` allows filename
inference. Explicitly specifying octet-stream in that descriptor suppresses
inference.

### Forwarding and transforms

1. Forward the full descriptor to preserve metadata. JSLT can rename or
   duplicate the value without changing its contents.
2. Resolve the descriptor to consume the resource. Marked inputs follow the
   existing binding rules. Verify marked descriptors before input JSLT, even
   for dropped fields. Pass the original descriptor JSON to JSLT and deliver
   transformed JSON unchanged. An executor can explicitly resolve a selected
   transformed value.
3. Return a bare reference to retain existing reference behavior. Resolving it
   yields the original resource metadata. Direct Java `SkillResource` results
   and nested `@JsonValue` serialization continue to publish reference text.

V1 adds no automatic metadata propagation, cross-skill metadata tracking,
custom serialization or Java convenience API.

For example, input JSLT can use `{"content": .document}` to preserve the
descriptor for a PostgreSQL binary parameter. Selecting
`{"content": .document."$resource"}` instead forwards just the reference.
Verify descriptor shape, metadata and session availability before either
transform. Do not reapply the original schema to the resulting JSON.

For a Java skill consuming a descriptor, bind `SkillResource` to the handle
with effective metadata and Spring `Resource` to a view exposing the effective
filename. Bind `InputStream` and `byte[]` to the original content through
existing conversion and cleanup rules. Ordinary JSON inputs remain JSON.
To forward effective metadata to another skill after resolution, a Java author
can return an ordinary map with `$resource` from `reference()`, `filename` from
`getFilename()` and `contentType` from `contentType()`. Returning the handle
alone loses descriptor overrides even if that handle came from a descriptor.

### Java resolution and handle identity

Resolve each Java skill resource input once in `JavaResourceInputBinder`,
including nested leaves. Keep schema validation. Pass the original arguments
from `ExecutionCoordinator` to the Java invoker without first calling
`resolveArguments`. The binder already knows the target type and shares
`isRuntimeLeaf` with schema generation. Resolving again would repeat the
registry lookup and authority checks and create another handle. Executor
preparation and model materialization retain their separate paths.

Accept the change in failure timing. Binding may open a stream for an earlier
argument before a later reference fails resolution. Close all streams opened
by the binder on failure and on normal return. A binding failure must prevent
the Java method from running.

Explicit calls to `SkillResources.resolve(Object)` retain these semantics.

| Argument | Metadata on the returned handle |
| --- | --- |
| Descriptor | Effective metadata under the precedence rules above |
| Live handle resolved from that descriptor | The handle's effective metadata |
| That handle's `reference()` string | Original registered metadata |

Keep the session, ownership and lifetime checks in
`SessionLocalVirtualFileSystem.resolveHandle`. After verifying shared content
identity, derive the new view from the supplied handle. Rebuilding the view
from the registration would lose its overrides.

### Model and attachment handling

Both model input markers accept a bare reference or the same closed descriptor
using the existing `type: string` shorthand. They remain mutually exclusive.
The receiving skill determines whether the model gets file contents.

- `x-loomspan-resource: true` validates the reference and any supplied metadata.
  Preserve the complete descriptor as JSON through planning and child bindings.
  The model can use the supplied filename and MIME type to select and forward
  the document. This step neither reads the bytes nor sends media to the model.
- `x-loomspan-attachment: true` resolves the resource with its effective filename
  and content type and uses the existing model media path. Preserve size limits,
  provider restrictions and any applicable allowed-type and signature checks.
  Declared metadata cannot bypass validation. Executors still reject this marker.
- Ordinary JSON stays literal. Provider-facing input schema copies describe both
  accepted representations at marked leaves and omit Loomspan annotations.
  Preserve the descriptor's `$resource` property.
- V1 adds no attachment configuration, content detection, media conversion or
  descriptor-specific model instructions.

**Model argument guidance.** `StepPromptBuilder` includes both the effective
provider schema and guidance from `SkillInputPromptRenderer`. Keep compact
examples and verbose type rules consistent with both accepted representations
for both markers, including nested properties, array items and typed map
values. Describe enum restrictions on the reference string. A string-only
instruction could cause the model to drop metadata when forwarding the invoice.
The expanded schema supplies the descriptor structure.

**Generated Java descriptions.** Ordinary tool calls also expose descriptions
from `LoomspanMethodInputSchemaGenerator`. For `SkillResource`, Spring
`Resource`, `InputStream` and `byte[]`, make the generated defaults acknowledge
both a `ref://` reference and a resource descriptor. Use the defaults for
absent or blank descriptions. Preserve nonblank authored `@SkillParam`
descriptions exactly, including whitespace.

**Attachment filenames.** For bare references and descriptors alike,
`SpringAiModelInteraction` must pass the effective filename explicitly via
`Media.builder().name(...)` when available. Leave the name unset for unnamed
resources to retain Spring AI's fallback. The MIME type and resource overload
of `user.media` generates a name even when the resource exposes a filename.
The textual attachment descriptor can therefore say `invoice.pdf` while the
OpenAI Responses file part says `media-pdf-<uuid>.pdf`. Provider filename
rules still apply. Spring AI 2.1.0-RC2 and 2.1.1 both exhibit this behavior.
Keep the dependency upgrade separate from descriptor implementation.

## Authoring documentation acceptance criteria

Update the README and the Loomspan authoring skill used by AI companions.
Lead with **Does the model need to read the file?** Explain why a marked
`type: string` accepts either a reference or a descriptor. Include a quick
decision table and two complete receiving skill examples using the same
`invoice.pdf` descriptor from the workflow below.

| Model task | Marker |
| --- | --- |
| Select by filename or MIME type, or forward to another skill | `x-loomspan-resource: true` |
| Ask an email skill to send the PDF as an email attachment | `x-loomspan-resource: true` |
| Summarize a PDF, extract an invoice balance or describe an image | `x-loomspan-attachment: true` |

In the first example, show the model forwarding the full descriptor to an
email skill. Explain that the email skill reads the bytes to send the file.
In the second, show the receiving model examining the PDF to extract the
outstanding balance. Identify what the model receives in each example.

## Authoring example and motivating workflow

A PostgreSQL query can return a binary column and separate metadata columns.
For every non-null `BYTEA`, the extension creates an unnamed Framework resource
using `invocation.resources().create(null, null, input)`, closes its JDBC stream,
and returns the generated reference string in the row. Empty bytes produce a
real zero-byte resource. SQL null remains JSON null. The executor finishes
before Framework runs `output_transform`, so the transform can use the whole
row without changing how the database is read.

Illustrative PostgreSQL skill fragment for a matching row with non-null content:

```yaml
config:
  connection: crm
  sql: |
    SELECT id, filename, content_type, content
    FROM documents
    WHERE id = :documentId
output_transform:
  language: jslt
  expression: |
    {
      "id": .rows[0].id,
      "document": {
        "$resource": .rows[0].content,
        "filename": .rows[0].filename,
        "contentType": .rows[0].content_type
      }
    }
```

The published business result could be

```json
{
  "id": 103,
  "document": {
    "$resource": "ref://12e6710e-e020-47f5-865a-548f10484344",
    "filename": "invoice.pdf",
    "contentType": "application/pdf"
  }
}
```

An author can also compute the name and supply a constant MIME type.
For a query returning a string `invoice_number` and the binary reference:

```jslt
{
  "document": {
    "$resource": .rows[0].content,
    "filename": "invoice-" + .rows[0].invoice_number + ".pdf",
    "contentType": "application/pdf"
  }
}
```

Forward the entire `document` value to an upload or email skill that explicitly
accepts a resource. The consumer should see `invoice.pdf`, `application/pdf` and
the original stream. A business field accepting a plain object should see the
JSON unchanged. An HTTP download without response metadata and an email
attachment needing a display name benefit from the same convention. An AI
companion or human author can see all business result shaping in one place.

## Why this belongs in Framework

- PostgreSQL cannot infer which columns describe which binary value. Avoid
  `binary_results` mappings, magic SQL aliases and database-specific JSLT
  evaluation. Multiple binary fields can each have their own descriptor.
- Unnamed creation avoids collisions when rows share a filename. Framework
  claims named paths within a session. Using a database filename as a VFS
  path would conflate presentation with identity.
- An ordinary object with a `resource` field is ambiguous. The reserved
  spelling makes producer intent visible, like `$var`. Explicit consumption
  prevents an unrelated object from being reinterpreted. A custom JSLT
  function would add Loomspan-specific syntax and argument handling.
- Framework already owns session access, metadata and lifecycle. Central
  resolution lets extensions share one contract without parsing descriptors
  independently. A bare reference or descriptor returned to REST or MCP
  grants no post-execution access. Persist bytes during execution when they
  must outlive the session.

## Integration points to preserve

Check [the public resource contract](../../../README.md#mission-owned-binary-resources),
[executor input preparation](../../../agent-skills/loomspan-docs/references/skill-authoring/executor-skills.md#resource-input-preparation)
and [schema rules](../../../agent-skills/loomspan-docs/references/skill-authoring/standard-schemas.md).
Use the implemented API as the baseline.

- `SkillResources.resolve(Object)` accepts a live Framework handle or reference.
  `InvocationSkillResources` and `SessionLocalVirtualFileSystem` enforce access.
  A later skill resolves a fresh handle in the same session. Handles and
  open readers retain their existing lifetime rules. `SkillResource` extends Spring
  `Resource` and exposes `getFilename()`, `contentType()`, `getInputStream()`,
  `contentLength()`, `sha256()` and `reference()`. Keep streaming and repeatable
  reads. Avoid opening content just to describe or forward it.
- Marked executor inputs without input JSLT receive handles. With input JSLT,
  Framework verifies marked references before transformation, even for dropped
  fields. Transformed input stays JSON and reaches the executor unchanged.
  The original schema cannot select renamed or duplicated output fields.
  Preserve this distinction. Output-only JSLT does not change input binding.
- PostgreSQL automatically binds a resolved handle to binary data. Its agreed
  `binary_parameters: [content]` setting selects a final transformed parameter
  for explicit `invocation.resources().resolve(value)`. This is separate from
  the rejected output mapping. Unselected JSON objects bind as JSONB and
  ordinary strings stay strings. Keep SQL policy in the extension.
- Framework creation accepts a nullable path and MIME type. A supplied concrete
  MIME type is parsed with Spring Core `MimeTypeUtils`. Otherwise filename
  detection uses `URLConnection.guessContentTypeFromName` with
  `application/octet-stream` fallback. Reuse these capabilities where applicable.
  A metadata declaration does not prove content validity.
- Resource forwarding and requesting model media are distinct. Only an explicit
  attachment request should deliver media to a model. Preserve attachment
  validation, limits, diagnostic fidelity and the repository's public API rules.

## Verification targets for implementation planning

Exercise a producer, transform and consumer end to end. Pass the same JSON
to a literal field and a resource field. Check metadata, unchanged bytes,
independent readers, duplicate display names, unchanged original handles
and no extra storage charge. Include bare references, zero bytes, nulls,
invalid and foreign references, expired access and cancellation. Cover
renamed and dropped inputs, direct and child calls, typed Java inputs,
generic maps, repeated forwarding and model media selection.
Verify that planning and child forwarding preserve the descriptor without
opening a reader, provider schemas accept both forms, and explicit attachments
use effective metadata while enforcing existing media restrictions.

- Extend `SkillInputValidatorTest` and `AttachmentMaterializationContractTest`
  with matching accepted and rejected reference constraints in both forms.
  Include mixed arrays and typed maps with a live resource and JSON values.
- In `StepPromptBuilderTest` and `SkillInputPromptRendererTest`, compare both
  guidance modes with the effective schema for both markers. Check default
  and authored descriptions in `JavaInputDeclarationTest` and the ordinary
  tool schema in `CapabilityExecutionRouterTest`.
- Verify one resolution per Java resource input, including nested inputs.
  Exercise a later unavailable reference after an earlier stream opens.
  Check cleanup, method non-invocation and rejection of foreign, expired
  and counterfeit handles. Compare all three explicit resolution cases above.
- Inspect the serialized OpenAI Responses file part for `invoice.pdf` from
  both a named resource and an unnamed resource with a descriptor filename.
  Check the actual filename, MIME type and bytes independently of the textual
  descriptor. Verify the unnamed fallback separately.

Start with `InputReferenceTraversalTest`, `InvocationSkillResourcesTest`,
`ExecutorInputTransformIntegrationTest`, `ExecutorOutputTransformIntegrationTest`,
`JavaResourceBindingTest`, `BinaryResourceWorkflowIntegrationTest`,
`BinaryResourceModelWorkflowIntegrationTest` and the resource isolation and
lifecycle suites. Update supported documentation and run
`LoomspanPublicSurfaceArchitectureTest` for production API changes.
