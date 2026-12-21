---
audience: loomspan-skill-builder
status: development
applies_to: bundled-loomspan-revision
coverage: declaration-local-bindings-ordinary-output-and-planning-step
---

# Standard schema declarations

## Applicability and current integration boundary

Use this topic for authored `input_schema` and `output_schema` declarations. The
shared compiler also validates internally generated planning contracts under the
PLANNING role. These declarations use the supported subset of JSON Schema Draft
2020-12 described here; arbitrary Draft 2020-12 schemas are not accepted.

The declaration compiler, JSON-bound skill decoder, generated Java contracts,
input admission, binding projection/composition and
effective catalogs use canonical trees and shared local validation. Effective
catalog/display metadata retains supported standard assertions and descriptions,
removing only recognized execution annotations at schema-node locations. Provider
request adaptations operate on separate copies and cannot weaken that metadata.
Canonical declarations and original YAML retain authored annotations. Local validity
does not establish SDK wire fidelity or hosted provider enforcement.

The compiler validates supported declarations and instances locally without
coercion, default insertion or mutation. Provider schema copies omit recognized
Loomspan annotations at schema nodes. Ordinary generation and correction use
native response schemas, with the explicit Anthropic assertion omissions described
in [output contracts](output-contracts.md#native-output-mapping). All assertions
remain in local acceptance. SDK wire fidelity and hosted enforcement are separate
from canonical validity and local acceptance.

YAML executor leaves MAY use `output_schema` for one local validation of their
published raw or transformed result. They require the same object-root OUTPUT
profile and prohibit `output_schema_max_retries` and `x-loomspan-evidence`.
See [executor result validation](executor-skills.md#validate-the-published-executor-result)
for declaration combinations and the terminal failure boundary.

## Required shape and vocabulary

A complete contract MUST be an object schema with exact `type: object`. Root
`{}`, booleans, nullable roots, scalar roots and array roots are rejected. An
optional root `$schema` MUST be exactly
`https://json-schema.org/draft/2020-12/schema`; no other dialect is inferred.

| Keyword or shape | Accepted declaration behavior |
| --- | --- |
| `type` | `object`, `array`, `string`, `integer`, `number`, `boolean`; a nested nullable node uses a two-element array with one of those types and `null`, in either order |
| `properties` | Object mapping exact property names to schemas; names are never trimmed, folded, or interpreted as schema keywords |
| `required` | Array of exact property names whose presence is required; a name need not be declared in `properties` |
| `additionalProperties` | Boolean at object nodes; omission leaves the object open. INPUT additionally permits a schema for every undeclared value |
| `items` | One object-valued item schema for homogeneous arrays, including nested arrays |
| `enum` | Array of JSON scalar values: strings, booleans, numbers and null; object and array enum values are outside the profile |
| `description` | String annotation retained as supplied; does not validate business meaning |
| `format` | One of the asserted formats below |
| `minimum`, `maximum` | Inclusive numeric bounds |
| `minLength`, `maxLength` | Nonnegative integer string-length bounds |
| `minItems`, `maxItems` | Nonnegative integer array-length bounds |
| Nested `{}` or description-only object | Unconstrained JSON value in INPUT only, including typed input map values; descriptions remain unchanged |

Types and keyword values are case-sensitive. A plain `null` type and general
unions are unsupported. Authored boolean schemas are unsupported. Internally
GENERATED declarations additionally permit `false` property schemas for ownership
protection; this does not permit authored `false` or arbitrary boolean locations.

Unknown keywords and extensions are rejected. Unsupported examples include
`nullable`, schema-node `evidence`, `default`, `pattern`, references, definitions,
anchors, composition, conditionals, tuple schemas and unlisted assertions.
`pattern`, `$ref` or `evidence` can still be ordinary property names under
`properties`; those names are data, not keywords.

The compiler checks the supported profile, validates keyword value shapes using
the bundled standard meta-schema, and initializes the validator before retaining
the immutable declaration snapshot. It does not retrieve remote schema resources.

## Presence, null and openness

Presence and nullability are independent. To permit JSON null, quote the YAML
string `"null"` in `type`; an unquoted YAML null is a null value, not a type name.

| Parent requires property | Child type permits null | Accepted state |
| --- | --- | --- |
| Yes | No | Present and non-null |
| Yes | Yes | Present, including explicit null |
| No | No | Omitted, or present and non-null |
| No | Yes | Omitted, or present with or without null |

```yaml
output_schema:
  type: object
  properties:
    selection:
      type: [object, "null"]
      description: Selected option; null when unavailable.
      additionalProperties: true
    rows:
      type: array
      items:
        type: array
        items: {type: integer, minimum: 0}
  required: [selection]
  additionalProperties: false
```

`required` neither supplies a value nor makes it non-null. An object with no
required children can accept `{}`. Omitted `additionalProperties` is open at every
object depth; authors SHOULD close objects explicitly when only declared fields
are meaningful. Setting it to `true` accepts unknown values without constraining
their shape. INPUT can instead type those values:

```yaml
input_schema:
  type: object
  properties:
    Any value: {}
    price: {type: number, minimum: 0.1000000000000000000000000001}
  additionalProperties: {type: string}
```

Exact names such as `Name` and `name`, leading/trailing whitespace, dots, slashes
and tildes remain distinct data keys. Standard mathematical semantics apply:
`1.0` is an integer-valued number, and numeric enum equality compares values
rather than numeric spelling. Schema/data decimal values and large integers in
skill YAML are preserved before tree conversion; the schema JSON codec also
retains exact decimals. This does not change ordinary application JSON codecs.
Decimal literals outside the JSON tree's numeric representation range fail with
their source path and original literal rather than being rounded into another value.

## Asserted formats

The local validator asserts the following NetworkNT 3.0.9 standard formats:

`date`, `date-time`, `duration`, `email`, `hostname`, `idn-email`, `idn-hostname`,
`ipv4`, `ipv6`, `iri`, `iri-reference`, `json-pointer`, `regex`,
`relative-json-pointer`, `time`, `uri`, `uri-reference`, `uri-template`, `uuid`.

Unknown and nonstandard names are rejected, including `alpha`, `alphanumeric`,
`color`, `ip-address`, `phone`, `style`, and `utc-millisec`. The library validators
and default JDK regular-expression implementation define these formats; no
application-specific format implementation is installed. A format is a local
assertion, not proof that a provider follows it or that a value is reachable,
deliverable, factually correct, or safe for an application operation.

## Recognized Loomspan annotations

| Annotation | Placement and shape |
| --- | --- |
| `x-loomspan-attachment` | INPUT string leaf, including a nullable string; boolean metadata on model inputs |
| `x-loomspan-evidence` | One nonblank string on an immediate root model OUTPUT property only; executor schemas reject it during preparation |
| `x-loomspan-resource` | Boolean on authored and generated INPUT string leaves, including nullable string leaves |

Both input flags are booleans: true selects the leaf and false behaves as omission.
They may occur on nested string properties, array items and typed map values,
including nullable strings. Both flags cannot be true on one leaf. Executor input
schemas reject attachment true, including when JSLT is present; use
`x-loomspan-resource` to pass resources to executors.

```yaml
input_schema:
  type: object
  properties:
    document:
      type: [string, "null"]
      x-loomspan-attachment: true
  additionalProperties: false
```

Evidence annotation
validation preserves the exact expression text and property name; it does not
parse expression grammar or resolve child references. Read
[evidence contracts](evidence-contracts.md) for expression semantics and the
current integration limitation.

Provider copies remove only these three recognized annotations at actual schema
nodes: root, `properties` values, `items`, and schema-valued
`additionalProperties`. Similarly named ordinary properties are preserved.
Canonical schemas retain the annotations and every original accepted value.

## Session references

Resolution selects complete, whitespace-free `ref://` strings at eligible leaves;
text containing a reference remains literal. Reference paths use slash-separated
UTF-8 percent-encoded components. For example, `April Invoice.pdf`,
`April%20Invoice.pdf`, `a+b.pdf` and `résumé.pdf` have references
`ref://April%20Invoice.pdf`, `ref://April%2520Invoice.pdf`, `ref://a%2Bb.pdf`
and `ref://r%C3%A9sum%C3%A9.pdf`. Decode each component exactly once; plus remains
plus. Malformed escapes, invalid UTF-8, decoded separators, empty components,
backslashes and dot components fail rather than being repaired.

Only completed resources registered in the current session resolve. An existing
file alone grants no access. Cross-namespace children share their entry session's
registration. Resolved resources expose independent read-only streams and recorded
metadata, without physical file, URL, URI or relative-path access. Each resolved view
and its readers expire when their owning mission returns, on mission or ancestor
cancellation, framework cutoff or session completion. Producer expiry leaves
published bytes available to other live invocations in the same session. Session
completion fences access and requests asynchronous owned cleanup; see
[resource storage budgets](execution-limits.md#resource-storage-budgets) for capacity
retention and host management of crash leftovers. Create content through mission-owned `SkillResources`; see [Java resources](../java-api/java-skills.md#mission-owned-binary-resources). `VfsRefTest`, `SessionResourceStorageTest`, `VirtualFileSystemTest`
and `DefaultMissionInputMaterializerTest` cover identity and local resolution.

Internal host registration assigns ref://<UUID> without reading bytes or creating
storage. It retains the supplied filename, including null, and infers MIME only
from that filename with an octet-stream fallback. The host MUST keep bytes stable
and available and supply independent streams starting at byte zero. Registration
provides a read-only view, without a snapshot guarantee. Length is counted on
request through tracked readers; only a complete successful SHA-256 is cached
across invocation views. Failed metadata reads close their readers and can be
retried by an authorized consumer. Cleanup closes Framework readers and removes
registrations without deleting the host original. SessionHostResourceTest covers
these internal semantics. Callable `SkillResource` leaves wrap repeatable hosts through this registration path. Ordinary direct Resource binding retains its existing behavior.

## Attachment materialization and recorded descriptors

Framework-created files also obey operator [resource storage budgets](execution-limits.md#resource-storage-budgets), independently of attachment size limits. These budgets cover active writes and completed storage; reads do not charge again.

At declared attachment leaves, inputs MAY be strict `ref://` strings or repeatable
Spring `Resource` values. Reference strings satisfy the standard string assertions
before resolution. Those string assertions do not constrain a direct Resource's
filename or bytes. Ordinary siblings, requiredness, object openness and array bounds
remain validated. Missing optional values produce no media; explicit null produces
no media only when the leaf permits null. Required nullable fields must be present.

Materialization walks named properties first, then schema-valued
`additionalProperties` for unnamed keys, and array `items`. It preserves input keys,
array positions, omission and null. Boolean openness and unmarked fields do not
declare attachments. Canonical inputs and provider schema copies are unchanged;
an internal descriptor view and private descriptor schema validate materialized
attachments without serializing Resources.

Managed resources use their recorded content type, including explicit MIME parameters.
Ordinary Spring resources infer MIME from their filename with application/octet-stream
as the fallback. Missing filenames remain missing. MIME describes content without
validating its format; consumers own format policy. Provider failures surface normally.
Single-use InputStreamResource subclasses and open resources reject before model work.
One bounded read computes actual size and SHA-256 and enforces
`loomspan.session.attachments.max-size` (20 MiB by default), independently of storage
budgets. It does not pre-read contentLength. Unreadable and oversized resources fail
with the field location before planning/model work.

Descriptors carry `attachment`, `fieldPath`, available `name`, `contentType`,
`source`, actual `sizeBytes` and `sha256`. A direct Resource uses source `resource`
without an invented reference/name. `fieldPath` is JSON
Pointer: literal `a.b` is `/a.b`, nested `a` then `b` is `/a/b`, array item zero is
`/files/0`, and `/` and `~` in keys escape as `~1` and `~0`. Descriptors contain no
Resource handles or file contents. Planning receives descriptors; execution receives
the associated media Resources.

Successful nonempty collections are recorded once on the owning mission frame as
`FRAME_METADATA_RECORDED.data.attachments` before planning or no-model completion.
They remain available if the mission later fails. Failed materialization does not
emit a successful collection. Finished journal and observer details carry the same
collection, subject only to the existing journal field-name redaction rules;
canonical traces preserve descriptor content. The live activity projection does not
carry this collection.

`AttachmentMaterializationContractTest` verifies the actual local validator,
materializer, immutable containers and descriptor paths with mocked session/catalog
collaborators. `ExecutionJournalProjectorTest` and `SkillExecutionViewMapperTest`
verify list/stream projection and mapped observer details. These checks do not
establish complete coordinator or public observer invocation, or provider file
decoding. Consult the matching runtime integration tests for those boundaries.

## Skill document ingestion and diagnostics

All skill YAML outside the actual top-level executor `config` subtree MUST have
string object keys and JSON-compatible values. Numeric/boolean/null keys,
non-finite numbers (`.nan`, `.inf`, `-.inf`) and unsupported YAML scalar/container
kinds fail before Jackson conversion. Quoted keys and quoted non-finite-looking
strings remain exact strings. This JSON-bound rule is not restricted to schema fields.

Executor `config` remains separately decoded domain data with its existing Java
numeric kinds. Ordinary configuration YAML uses its existing construction policy.
Both construction paths retain duplicate-key rejection, timestamp-as-string
handling, alias/cycle checks and the expanded-value resource limit. See
[executor configuration](executor-skills.md).

Declaration failures identify the schema location, using JSON Pointer escapes
`~0` for `~` and `~1` for `/`; catalog diagnostics retain the declaration source.
Instance validation returns full internal diagnostics with schema/instance paths.
Each call has a private evaluation context with format assertions enabled and no
error-count or evaluation limits. Operational validation failures propagate;
they do not become a successful verdict or an ordinary invalid candidate.
Unlimited evaluation provides no CPU or memory guarantee.

## Executable anchors

- `StandardSchemaCompiler` and `CanonicalSchema` under
  `src/main/java/ai/loomspan/internal/schema/` own profile/meta-schema checks,
  retained immutable schemas, provider copies and standard instance evaluation.
  `StandardSchemaCompilerTest` and `CanonicalSchemaTest` exercise those boundaries.
- `SkillDocumentValues` and `YamlValues` under
  `src/main/java/ai/loomspan/internal/serialization/` own lossless skill ingestion
  and the separate configuration construction policy; `SkillDocumentValuesTest`
  and `YamlValuesTest` cover literals, keys and parser controls.
- `YamlSkillCatalog`, `YamlSkillManifest` and `YamlSkillDefinition` own registration
  wiring and retained definition snapshots. Foundation tests do not establish
  complete catalog, dispatch, correction, evidence or provider integration.
- `ChildInputBindingProjection`, `ChildInputBindingDeclarations`,
  `ChildInputBindingAssembler`, `OutputBindingProjection` and
  `OutputBindingComposition` use canonical ownership projections and shared instance
  validation. Their focused tests cover generated false reservations, exact names,
  root/nested openness, source snapshots, exact transfers and bounds/formats.
  `BindingSchemaCompatibilityTest` separately covers exact numeric enum overlap;
  they do not certify complete publication, engine synthesis or actual provider requests.

## Ordinary input admission

Explicit authored and generated inputs receive recursive Java-value checks before
JSON conversion. String-keyed maps, lists, JSON scalars and finite standard numbers
are accepted; arbitrary Java objects, non-string keys, non-finite numbers and
unmarked Resource/InputStream/byte[] values reject before binding. These checks
also cover undeclared properties when `additionalProperties` is true, omitted or
`{}`. An open schema grants JSON shape freedom, not arbitrary Java-value access.
Validation preserves exact values, property names, omission and permitted null.
Numeric and boolean strings are not coerced; date strings must satisfy the
standard format rather than being rewritten.

Generated SkillResource, Resource, InputStream and byte[] leaves carry `x-loomspan-resource: true`. Direct handles at those leaves pass a type gate without reading content;
actual JSON strings and nulls still satisfy the canonical leaf assertions. Every
array item and map value is checked independently. Standard surrounding required,
closed-object, sibling and array-bound assertions remain effective. Binding owns
conversion failures and stream cleanup. Attachment Resource/ref admission is a
separate first pass; the attachment materializer then performs the checks above.
Neither pass certifies provider transport.

Under explicit contracts, only marked or attachment leaves select reference
resolution. Unmarked strings, unconstrained values and open extras preserve literal
`ref://` text, including nested text. Genuine generic contracts retain separate
recursive resolution behavior. Resolution does not bypass resource authorization.

The local ordinary tool argument reader accepts exactly one JSON object, including
`{}` where the contract allows it. Root null, strings, arrays, numbers, booleans,
empty input and trailing JSON/garbage reject; trailing whitespace is permitted.
Nested decimals and large integers retain their values before local validation.
Native tool strictness is not enabled: models can still emit invalid arguments,
and local pre-dispatch validation protects execution correctness.

`SkillInputValidatorTest`, `InputIngressBindingTest`, `InputReferenceTraversalTest`
and `OrdinaryToolArgumentsTest` cover these local boundaries with actual validator,
reader, schema generation and registered Java binding sources.
`ExecutorApplicationIntegrationTest` adds actual public root validation and
standard-tool child execution with reference-to-Resource resolution;
`DeclaredChildInputBindingsIntegrationTest#nativeLeafReceivesDynamicBindingsWithExactReceiverAndDirectValidation`
adds direct/parent-bound native invocation. Those focused paths do not prove every
callback/manager shape or provider request fidelity.

## Ordinary output acceptance

Ordinary generated output is parsed by a private strict, lossless reader before
canonical validation. Exact decimals and large integers cannot become valid by
rounding. A second JSON value or trailing garbage rejects; trailing whitespace
is permitted. No coercion, case folding, defaults or null insertion occurs.
Malformed JSON and completed schema violations use the existing bounded output
correction budget; operational validation failures escape as failures.
`OutputSchemaValidatorTest`, `OrdinaryOutputAcceptanceTest` and
`NativeOutputContractTest` exercise this boundary. Direct/forwarded structural
metadata is additionally covered by `SkillDependencyValidatorTest`.


## Planning and step acceptance

Planning owns a separate generated native contract and accepts raw JSON only. Its all-required nullable shape is a deliberate Framework generation choice, not a conversion of user schemas. Parser, canonical, conversion and semantic failures share the existing single planning correction. See [generated planning contract](planning-concurrency.md#generated-task-contract).

Actual planner and engine tests cover canonical semantics, bindings/evidence, exact model-origin decimal values, explicit-null argument-root rejection, omission/nested-null controls, bounded correction, required work and final-phase tool prohibition. Loopback planner initial/correction requests retain 4096 total-generation caps and accepted route options for direct Responses, OpenRouter, Meta, Ollama and Anthropic. Independent calls preserve formatting isolation. These local tests do not establish hosted enforcement or full application/public invocation. Catalog boundaries have their own integration checks; hosted enforcement remains separate.

Untransformed generic executor inputs resolve whole session references recursively outside opaque `$resource` objects; explicit schemas retain declared reference selection. See [executor resource lifetime](executor-skills.md#mission-owned-binary-resources). `ExecutorResourceIntegrationTest` covers public producer/consumer exchange.

A non-null marked JSON value accepts a complete well-formed `ref://` string or
a closed resource descriptor as defined below. Under ordinary object schemas,
descriptors remain JSON and require explicit selection through `SkillResources.resolve`.
Untransformed generic executor traversal preserves any `$resource` object intact,
including malformed nested contents; other bare references still resolve.
See [explicit descriptor rules](executor-skills.md#explicit-resource-descriptors).
Missing values and null follow ordinary requiredness and nullability. False markers
select literal JSON values. Authorized executor preparation verifies availability
even when JSLT drops a marked field. See [executor preparation](executor-skills.md#resource-input-preparation).

Model resource-only inputs verify session availability before requests. Each marked
repeatable host field is registered once without opening content, and the same full
reference is used in planning, subsequent requests and child bindings. Caller input
remains unchanged. Only a skill explicitly requesting attachments receives its media;
parent reference-only requests remain reference-only. See DefaultMissionInputMaterializerTest,
MissionExecutionEngineTest and StepLoopMissionExecutionEngineTest for local coverage.

`BinaryResourceModelWorkflowIntegrationTest` captures actual public standard and
planning provider requests: the parent forwards reference text without media,
and an attachment-marked analysis child independently selects `image/png` media.

Managed resources used as model media retain the requesting mission's authority. See [Java stream and metadata lifetime](../java-api/java-skills.md#mission-owned-binary-resources) for admitted I/O, metadata caching and best-effort cleanup limits.

### Marked resource representations

Both true resource and attachment markers retain string shorthand in declarations. They admit a complete bare reference or a closed object with required non-null string `$resource` and optional string-or-null `filename` and `contentType`. Null metadata means unspecified. Leaf nullability never permits null inside `$resource`. Reference enum, minLength, maxLength and format assertions apply equally to the bare string and inner reference; surrounding requiredness, closed objects and array bounds remain effective. False markers do not select descriptors. The markers cannot both be true. Executors reject attachment markers. Ordinary literal objects remain JSON.
