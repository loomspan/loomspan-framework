---
audience: loomspan-skill-builder
status: development
applies_to: bundled-loomspan-revision
coverage: canonical-bindings-and-focused-executor-dispatch
---

# Declared Child Input Bindings

Use `input_bindings` on a structured `allowed_skills` entry of an explicit
`planning_mode: true` parent to transfer authoritative values into a direct child.
Model, annotation-only Java, and executor YAML children use the same feature. The complete
receiving input contract remains authoritative; the calling model generates only
unbound arguments under a separate projected contract. Binding grants no access
and does not change invocation limits or the captured configuration generation.

Canonical projection, declaration checks, source assembly, exact receiving validation
and generated prompt guidance have focused coverage. A connected executor case
exercises direct and bound-child invocation through `SkillTemplate`, including
input rejection before executor dispatch. The complete example below is validated
as one generation; it illustrates dataflow rather than provider fidelity.

Authored child references and binding producers use a local name in the containing skill's namespace or an explicit `namespace:local-name`. Local `search` in `sales` resolves to `sales:search`. Lookup ends on a missing target. See [canonical namespace identity](mental-model.md#canonical-namespace-identity) for grammar, limits and access rules. Declarations keep local `name` components.

## Automatic assigned dispatch

After the model produces an accepted plan, Framework constructs CALL_TOOL with
the exact assigned task/capability and empty model arguments when the receiving
contract proves that the model has no input contribution. No execution mode or
additional YAML flag is needed. Eligibility is specific to this parent's bindings.

| Receiving contract after bindings | Parent dispatch |
| --- | --- |
| Explicit closed object; every possible root property wholly bound | Framework |
| Explicit closed zero-property object | Framework |
| Any optional or required unbound property | Model |
| Open additional properties, generic or absent schema | Model |
| Nested binding destination, such as `/context/value` | Model (conservative presence/omission fallback) |
| Unconstrained input leaf or runtime/attachment shape | Model (conservative proof exclusion) |

Whole bound objects and arrays MAY qualify; their exact values still come from
the source. Framework never synthesizes defaults, constants, nulls or ancestor
objects to establish eligibility. Binding all required fields alone is insufficient.
Unsupported references, composition, defaults, constants, conditionals and unknown
schema keywords fail declaration admission. Valid nullable type arrays remain
accepted declarations; null values still require the complete receiving contract
to permit null. No invalid declaration becomes a permissive dispatch fallback.

Both origins use the normal assigned validator, invocation-time source assembly,
complete receiving-input validation, caller access and lifecycle checks. Missing,
ambiguous or invalid bound sources fail before child execution without a parent
model repair request. Framework dispatch still consumes one task step and normal
tool/child limits; a plan does not supply business authorization or approval.
This rule adds no conditional task selection, skipping, or side-effect retry.

A model-backed child still performs its own planning/reasoning and output
validation/correction. Only the parent's dispatch request disappears. Actual
request-specific advisors/hooks and model/provider usage run only for real sends.
See [planning](planning-concurrency.md#execution-behavior) and
[limits](execution-limits.md).

## Declaration and paths

Each destination key MUST be a nonempty object JSON Pointer. Each source record
MUST contain exactly `from` and `path`, plus `skill` for `child_result` only.

| Source | Ownership | Required fields |
| --- | --- | --- |
| `input` | Validated input of this exact parent invocation | `from: input`, `path` |
| `child_result` | One accepted successful direct task in this parent | `from: child_result`, `skill`, `path` |

`path: ""` selects the entire source. `/context/data` traverses named object keys;
`~0` encodes tilde and `~1` encodes slash. Dots and numeric-looking tokens are
literal key characters. Paths never index arrays, although a selected value MAY
be an entire array. Empty object keys use `/`. No wildcards, transforms,
interpolation, inference by name, cross-parent lookup or result aggregation exists.

Unknown/null fields, invalid escapes, duplicate raw YAML keys and duplicate or
overlapping destination paths are rejected. Known closed/type boundaries and
parent input source paths are checked against the complete generation. Open or
unconstrained source branches and undeclared producer output shapes require
runtime validation. No output shape is inferred from a Java return type or executor
result text. Unknown, self-referencing and cyclic producers are rejected.
Property names match exactly: `/Name` and `/name` select distinct fields. Omitted
`additionalProperties` leaves an object open at every depth, just as explicit true
does; explicit false rejects undeclared paths. Open-path admission does not prove
that a future source contains the selected key.

## Complete example

Save these three declarations as separate files. `assistant` MUST be a configured
model alias; connection configuration is outside these skill files.
`DeclaredChildInputBindingsIntegrationTest#completeAuthoringExampleLoadsAsOneValidatedGeneration`
loads these three declarations together. This is a structural/dataflow example:
the producer's open output object does not satisfy OpenAI/Anthropic native-output
closure requirements. See [native output mapping](output-contracts.md#native-output-mapping)
before selecting a model-backed output contract.

```yaml
name: root
description: Transfer declared authoritative evidence
model: assistant
planning_mode: true
max_steps: 2
prompt: Orchestrate evidence comparison.
input_schema:
  type: object
  properties:
    requestId: {type: string}
    records: {type: array, items: {type: object, additionalProperties: true}}
  required: [requestId, records]
  additionalProperties: false
allowed_skills:
  - name: producer
    required: true
    max_tasks: 1
    input_bindings:
      /caseId: {from: input, path: /requestId}
  - name: consumer
    required: true
    max_tasks: 1
    input_bindings:
      /caseId: {from: input, path: /requestId}
      /context/records: {from: input, path: /records}
      /context/assessment: {from: child_result, skill: default:producer, path: /data}
output_from: {skill: consumer}
```

```yaml
name: producer
description: Assess one case
model: assistant
prompt: Return an assessment object under data for the supplied case.
input_schema:
  type: object
  properties:
    caseId: {type: string}
  required: [caseId]
  additionalProperties: false
output_schema:
  type: object
  properties:
    data: {type: object, additionalProperties: true}
  required: [data]
  additionalProperties: false
```

```yaml
name: consumer
description: Compare complete evidence
model: assistant
prompt: Compare the complete supplied records and assessment.
input_schema:
  type: object
  properties:
    caseId: {type: string}
    context:
      type: object
      properties:
        records: {type: array, items: {type: object, additionalProperties: true}}
        assessment: {type: object, additionalProperties: true}
        candidateReasoning: {type: string}
      required: [records, assessment]
      additionalProperties: false
  required: [caseId, context]
  additionalProperties: false
```

A valid plan has one `producer` task followed by one `consumer` task whose
`dependsOn` explicitly includes that producer task ID. Both calls MAY use
`toolArguments: {}`. The consumer MAY instead supply only
`{"context":{"candidateReasoning":"new interpretation"}}`. Its actual receiving
input contains the renamed `caseId`, complete original records and accepted
`data` assessment. After all accepted work succeeds, `output_from` forwards the
consumer's exact retained String without parent synthesis or duplicate output
validation. Read [output contracts](output-contracts.md) for forwarding ownership.

The producer's only possible input `/caseId` is wholly bound under a closed
contract, so its parent dispatch is automatic. Its own model assessment still
runs. The consumer retains parent model dispatch: optional `candidateReasoning`
permits a contribution, and its nested binding destinations are conservatively
excluded. The same producer under a parent that leaves `/caseId` unbound needs
model arguments again.

## Two contracts and dependencies

Bound fields are absent from required model contributions and examples. The
canonical projected model schema installs generated `false` property schemas to
forbid them, including below open/generic objects and typed extensions.
Unbound constraints remain intact. A binding-created ancestor MAY be omitted if
it needs no required model contribution. If it was originally optional but a
binding creates it, unbound required siblings MUST be supplied. Initial and
corrective requests use these same projected rules.

Generated assigned-task guidance distinguishes required unbound input from optional
contributions and Framework-owned input. When contribution-free dispatch is proven,
a rendered prompt requires `toolArguments: {}` and explains the bindings; an
explicit zero-input tool without bindings is described as taking no arguments.
Eligible tasks still dispatch automatically without a parent model request.
When the supported effective contract accepts `{}` but permits contributions,
guidance says `{}` is valid and keeps those contributions optional under the
contract. This does not override authored instructions requesting useful optional
content. Names mentioned only in prompt conventions, such as
`context.candidateReasoning` in an open context object, do not become declared or
required schema fields. Required unbound fields are identified at the root and
through scoped nested rules. Generic or otherwise unproven effective shapes receive neutral
effective-contract guidance without a promise that `{}` is valid or a partial
required-field summary. Bound destinations remain prohibited within open objects.
The JSON action envelope is illustrative; it is incomplete when required model
arguments remain. These same rules apply to ordinary and verbose correction prompts.

`StepPromptBuilderTest#contractSpecificGuidanceAgreesWithValidationInNormalAndVerboseVariants`,
`nestedOptionalityAndOpenBoundDestinationsKeepTheirExactContractMeaning`,
`bindingCreatedOptionalAncestorRequiresItsUnboundRequiredSibling`, and
`unknownAndUnsupportedShapesGetNeutralGuidance` exercise canonical prompt guidance.
Unsupported authored declarations fail the shared compiler rather than entering
a prompt fallback. These anchors do
not establish improved live model accuracy.

The model MUST NOT provide a bound destination, even an equal value or null, nor
a scalar/null/array ancestor that prevents insertion. Ancestor objects holding
only permitted unbound siblings are accepted. Framework never discards a conflict.

Whenever a consumer is planned, each declared result producer MUST have exactly
one planned task in an earlier execution unit and a direct `dependsOn` edge from
that consumer. An omitted optional consumer imposes no unconditional producer
requirement. No explicit maximum-one declaration is required for these conditional
rules; required/max fields remain useful for unconditional counts. Impossible
producer counts and declaration cycles fail configuration validation. The runtime
never repairs plan edges. Binding issues share the existing one-total planning
correction with structure, counts and evidence. Same-unit sources fail even with
`concurrency: false`; independent producers MAY share a valid group, with full join
before a consumer. See [planning concurrency](planning-concurrency.md).

## Exact values and failures

For an executor child, binding destinations address its ordinary `input_schema`.
Bindings assemble the complete receiving input and validate it before the leaf
applies any [executor input transform](executor-skills.md#transform-executor-input).
Ordinary and bound JSON inputs use exact
names and types without numeric/Boolean string coercion or date rewriting.
The [TypeSafe pack](typesafe-skills.md) returns a complete envelope: select
`/answers/department/choice`, including the `/answers` prefix. Executor output
metadata is absent; selected values retain the destination's runtime checks.

Sources come from immutable owning-parent input and accepted pre-unit results.
Corrections retain their assignment and snapshot. Nested and concurrent parents
cannot share sources by skill name. Missing keys differ from explicit null. Every
binding MUST resolve even if its receiving property is optional. Null transfers
only when the complete receiving contract accepts it.

Accepted result text is decoded once as a complete JSON value, preserving large
integers and decimal values. JSON-quoted result strings decode once; Java methods return their String values exactly, so plain Java text receives no automatic quoting. Plain or
malformed JSON text stays verbatim text; selecting its nested fields fails.
Ordinary nested JSON-looking strings remain strings. Original accepted text stays
unchanged for diagnostics and forwarding. Arrays retain order and absent optional
fields remain absent. Each consumer receives detached containers.

Bound subtrees undergo full required/type/closed/enum/format and numeric/string/array
bound checks without
numeric/Boolean string coercion or date rewriting. Valid dates retain their exact
spelling; invalid dates fail. Unbound inputs use the same exact standard validation.
Failures distinguish declaration, plan dependency, unavailable/ambiguous source,
model override and assembled-input contract errors. Overrides may use ordinary
action correction; unavailable sources and invalid assembled inputs fail before
child dispatch. Feedback never requests reconstruction of bound evidence.

This feature is separate from `ref://` attachment/file resolution and JSON Schema
`$ref`. Neither is a selector for accepted task results.

## Evidence and verification

Raw model actions remain the authority for model arguments. A bound tool frame's
`arguments` contains the complete assembled delivered input. `inputBindings`
records destination, source kind/path, owning parent mission frame ID and, for
results, exact source task ID and skill. It contains no duplicate selected payload.
Existing caller, generation and linked consuming-task evidence remains available.

Executable anchors: `ChildInputBindingDeclarations`, `ChildInputBindingProjection`,
`PlanInputBindingDependencyValidator`, `MissionContext`, `AcceptedResultDecoder`,
`ChildInputBindingAssembler`, `SkillInputValidator#validateExact`,
`DefaultCapabilityInvoker` and `CapabilityExecutionRouter#executeAssembled`.
Focused tests: `YamlSkillCatalogTests`, `ChildInputBindingTest`,
`ChildInputBindingProjectionTest`, `PlanInputBindingDependencyValidatorTest`,
`AcceptedResultDecoderTest`, `ChildInputBindingAssemblerTest`,
`StepActionValidatorTest`, `StepPromptBuilderTest`,
`DeclaredChildInputBindingsIntegrationTest` and `BindingIsolationIntegrationTest`.
Projection, declaration, assembler and decoder tests establish local deterministic
mechanics with canonical schemas. `StepPromptBuilderTest` verifies generated guidance;
`DeclaredChildInputBindingsIntegrationTest#nativeLeafReceivesDynamicBindingsWithExactReceiverAndDirectValidation`
exercises direct and parent-bound native requests through the public facade with
unchanged exact receiving validation. Other producer/consumer and isolation matrices
need their own verification; these focused checks do not establish every dispatch
path, provider fidelity or improved live model reliability. Large evidence still
consumes the receiving model's context.

## Output destination

Top-level `output_bindings` reuses these source descriptors and object-pointer semantics, placing selected values into the current skill output. It requires an object output contract and may combine exact bound evidence with model-owned reasoning. Read [output assembly](output-contracts.md#declared-output-assembly) for complete examples and ownership/failure rules.

Resource destinations use the receiving schema's `x-loomspan-resource` marker.
A `child_result` source with `path: ""` transfers the whole bare reference;
`path: /document` selects a reference from a structured result. Assembly precedes
validation and resource preparation. Marked resource and attachment shapes remain
ineligible for automatic dispatch even when all destinations are bound.
See [resource input preparation](executor-skills.md#resource-input-preparation).

Model mission input snapshots carry prepared business values: marked host resource fields become full stable session references before child bindings run; descriptor inputs retain the complete original JSON with metadata overrides. Attachment descriptors belong to model rendering and diagnostics, not binding sources. False resource and attachment flags leave ordinary dispatch eligibility unchanged.

`BinaryResourceWorkflowIntegrationTest` exercises a structured generated document
bound from a foreign Java child's result into the upload child's resource input.
The upload returns an application-owned durable identifier.
`BinaryResourceModelWorkflowIntegrationTest` verifies actual planning child input
bindings retain the prepared host reference and select media only for the receiver.

### Choosing file consumption

**Does the model need to read the file?**

| Need | Receiving declaration | Model receives |
| --- | --- | --- |
| Select and forward a file | x-loomspan-resource: true | Full descriptor JSON, no file bytes or media |
| Read file contents | x-loomspan-attachment: true | Rendered attachment metadata and file media |
| Ask an email skill to attach the PDF | x-loomspan-resource: true | Full descriptor JSON; the email executor reads bytes |

Use the same input in either receiving skill:

```json
{"document":{"$resource":"ref://invoice","filename":"invoice.pdf","contentType":"application/pdf"}}
```

A forwarding model preserves the complete object when calling the application's email executor:

```yaml
name: forward-invoice
description: Forward an invoice to the email capability
model: assistant
allowed_skills: [{name: send-invoice}]
input_schema:
  type: object
  required: [document]
  additionalProperties: false
  properties:
    document:
      type: string
      x-loomspan-resource: true
prompt: |
  Call the available email capability with the complete document object.
  Preserve $resource, filename and contentType.
  Do not claim to have read the invoice.
```

The application registers a Spring bean with a Java `@SkillMethod(name = "send-invoice", description = "Send the invoice by email")` method accepting `SkillResource document`. Java generates its resource-marked input contract. The method receives a managed handle and reads its stream to attach original bytes. This example requires that application capability; it does not install an email integration.

The reading model selects media explicitly:

```yaml
name: read-invoice
description: Extract the outstanding invoice balance
model: assistant
input_schema:
  type: object
  required: [document]
  additionalProperties: false
  properties:
    document:
      type: string
      x-loomspan-attachment: true
prompt: |
  Read the attached invoice.pdf and report the outstanding balance.
  Preserve the currency and distinguish it from the invoice total.
```

Forwarding the whole object through input bindings preserves metadata overrides. Selecting only /document/$resource preserves registered metadata instead. Standard JSLT can rename or duplicate the complete object: `{"attachment": .document, "copy": .document}`. After input JSLT an executor explicitly resolves its selected result. A producer can construct the descriptor with standard JSLT: `{"$resource": .reference, "filename": .filename, "contentType": .contentType}`. No automatic output scanning occurs.
