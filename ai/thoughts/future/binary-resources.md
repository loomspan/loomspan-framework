# Session-scoped binary resources

## Scope

Extend Framework's existing resource system so Java skills and extension
executors can create resources through one public API. Build on the
session-scoped virtual filesystem, `ref://` resolution, Spring resource
binding and attachment handling. A workflow can pass a reference from a document
generator to an upload skill without embedding bytes in JSON. Keep provider
storage, database type mapping and host-specific delivery in their respective
projects.

These agreements define the V1 scope and the behavior to verify during
implementation.

## Development and compatibility

Loomspan Framework is still in development and has no deployments. Breaking
changes, including removal or replacement of existing code and APIs, are
welcome where they improve the design. Update callers, fixtures, tests,
examples and documentation directly. Omit compatibility shims, legacy code
paths, deprecation periods, migrations and migration guides. Present the
finished feature as a native part of Framework throughout the codebase and
documentation, without historical comparisons.

## How to resume planning

Treat the contracts below as settled. Resolve routine
implementation details using Framework conventions. A missing detail does
not reopen an agreed contract. If concrete evidence conflicts with one,
explain the conflict and obtain agreement before revising it.

Design this as a standalone, embeddable Java capability. Ordinary Spring
Boot applications can use it without deployment-specific infrastructure.
Hosts choose their storage and capacity policies independently.
Keep the public surface small and require demonstrated need for extra
configuration or abstractions.

A database query, document generator or HTTP client can produce bytes for
another skill to upload, inspect or email. Passing a reference avoids repeated
Base64 conversion, oversized JSON and carrying file contents through model
context just to forward them. Producers and consumers can be developed
independently. They need no knowledge of each other's storage conventions.

## Resource ownership and lifetime

Framework owns temporary binary resources within a single execution session.
Skills in that session can exchange references. The same reference text
can occur in independent sessions. It always resolves within the current
session and never grants access to another session's content.

Each service, handle and reader captures its original owning mission across threads.
Access ends when owning work returns, on mission or ancestor cancellation, framework
cutoff or session completion. Owning work includes Framework result conversion,
transformation and validation after the application method returns. Binding entry
and exit have no resource lifetime effect. Retrieving a service initializes no store
or cleanup registration. Completed content remains available to another live mission
in the same session through its own handle. Cleanup requests run asynchronously
after expiry and may revisit active siblings without expiring their views.

All access to temporary resources ends at session completion, whether the
session succeeds, fails or is cancelled. From that point, retained handles
and streams cannot read, write or publish content, even if physical deletion
is delayed. Cleanup delays grant no additional access time.
These guarantees cover access through Framework. Applications retain any
bytes they already copied into their own memory or storage.

Keep `SkillInvocationResult` unchanged. By the time `invoke()` returns,
the session has ended. The host receives result text and a session ID.
Neither the ID nor a `ref://` string in that text lets the host retrieve
the temporary bytes. Serializing or delivering the result does not extend
the session. V1 provides no post-execution lookup, lease or release API.

When a caller needs the bytes later, persist them through a storage extension
during execution. For example, generate a PDF, upload it in the same session
and return the provider's object key. A later session can download it into
a fresh temporary resource. This keeps durable delivery with the storage
provider, lets Framework reclaim capacity promptly and avoids requiring
hosts to release results or Framework to track abandoned result leases.

### Host-provided Spring resources

An embedded host can supply a repeatable Spring `Resource` to a Java skill
that declares `SkillResource` or to an executor or model skill field marked
`x-loomspan-resource: true`. During execution, register it through an internal
read-only `SkillResource` adapter. The host keeps ownership of the original
content. Framework owns the session registration, mission-owned handles and
readers it opens. Wrapping creates no copy in memory or on disk and requires
no new public API. Preserve ordinary direct Java bindings when a managed
handle is unnecessary.

For example, a host can pass both of these files in the same invocation.

| Host file | Example `reference()` | `getFilename()` |
| --- | --- | --- |
| `C:/customers/123/invoice.pdf` | `ref://550e8400-e29b-41d4-a716-446655440000` | `invoice.pdf` |
| `C:/customers/456/invoice.pdf` | `ref://720e8400-e29b-41d4-a716-446655440001` | `invoice.pdf` |

Register each wrapper in the session VFS under a generated UUID alone.
Use the same path namespace as Framework-created resources. Claim the path
atomically and generate another UUID on collision. The filename is metadata
only. This prevents duplicate basenames from colliding and keeps host
directories out of references. An unnamed resource also gets a UUID and
retains a null filename. No physical file is created at the UUID path.

Other skills can resolve the reference through their own invocation handles.
Keep the registration alive through the session even after the receiving
invocation ends. On completion remove the registration and close remaining
Framework readers. Never move, modify or delete the host's original content,
including on failure, cancellation or shutdown.

For a marked model input, register the host resource once at that field
during authorized execution, before planning or the first model request.
Use the same UUID reference string in the initial request, later steps and
parent input used by child bindings. Leave the host's input unchanged.
Validation and deferred handoff allocate no reference. A host can therefore
start an upload workflow with a local file without first calling a Java
producer. The planner can route the file without opening it or sending media.
Each child interprets the reference under its own input contract.

### Requirements for wrapping

- The host keeps the source available and its contents stable throughout
  execution. For a deferred invocation, this includes the interval from
  handoff until execution ends or the pending admission is released.
  Each call must supply an independent stream from the beginning.
  V1 provides a read-only view of host content without guaranteeing that
  the underlying source is immutable. External changes can make cached
  metadata inconsistent with later reads.
- When wrapping is required, reject resources reporting `isOpen() == true`
  and other known single-use sources during input validation, before the
  skill or executor runs. Use the existing `SkillInputValidationException`
  with the input field path, reason and a practical alternative. For example,
  `/document requires a repeatable Spring Resource. InputStreamResource
  supplies a single stream. Use FileSystemResource or ByteArrayResource.`
  This requirement applies to wrapping. Preserve ordinary `InputStream`
  bindings and explicit copies through `create()`.
- A custom resource reporting `isOpen() == false` can still fail on a
  subsequent read. Do not open test streams to prove repeatability. Report
  the failure when it occurs, identify the affected resource and preserve
  the underlying I/O cause.
- Validation and registration must not read the content. Use the supplied
  `getFilename()` and the usual filename and fallback rules for content type.
  Never infer metadata from the UUID. Delegate reads through tracked streams
  and keep Spring file, location and relative lookup methods unavailable
  on the adapter.
- Obtain length on demand. A Spring resource may need to read the entire
  source to measure it. Compute SHA-256 lazily on first request and cache
  the successful digest for the session registration. Share that result
  across readers. Close streams used for metadata and never cache a partial
  result. Declare `sha256() throws IOException` for the same reason Spring
  declares it on `contentLength()`. Either operation may need to read a
  host source and must be able to report an I/O failure to the caller.

## Resource storage

V1 stores all Framework-created binary resources on the local filesystem. Use
Framework's session-scoped virtual filesystem and let the operator
configure its storage location. Support streaming reads and writes without
requiring the entire resource in memory. Keep physical paths and storage
implementation details private to Framework.

Defer memory caching, hybrid storage and pluggable storage providers until
demonstrated application needs justify their complexity.

Disk-backed streams keep large concurrent documents off the JVM heap and
give all sizes one accounting and cleanup path. Accept filesystem I/O for
small resources. A memory threshold would also require aggregate heap
accounting and handling streams whose size is unknown until they finish.
Keeping physical paths private lets storage evolve without changing extension code.

### Directory ownership and layout

Use `${java.io.tmpdir}/loomspan-vfs` by default. This follows Framework's
existing VFS convention and works with the JVM's host-specific temporary
location. Operators may override the root. Organize resources under
`<root>/<entry-namespace>/<session-id>/`, following the entry namespace
convention for traces. Keep trace retention independent of resource cleanup.

```text
${java.io.tmpdir}/loomspan-vfs/
  orders/
    <session-A>/
      invoices/123.pdf
    <session-B>/
  reporting/
    <session-C>/
```

Capture the entry namespace once at root admission. If an `orders` session
calls `reporting` to generate a PDF and `storage` to upload it, both use
the same `orders` session directory, references and budget. A new root
invocation of `reporting` gets its own directory under `reporting`. This
keeps a session's files together for inspection and cleanup even when the
work spans namespaces. Keep the existing UUID session IDs.

Multiple engines can share a root without coordinating cleanup. Atomically
create each UUID session directory and track ownership only after successful
creation. Never adopt, reuse or delete a pre-existing directory on collision.
Each engine removes only the session directories it created. Leave shared
parent directories alone. This avoids exclusive root ownership, filesystem
locks, ownership markers, engine identifiers and deployment discovery.

### Session-relative paths

Skill authors may organize resources under relative paths in the existing
VFS. For example, a producer can choose `customers/123/invoice.pdf` and
pass `ref://customers/123/invoice.pdf` to a consumer in the same session.
A filename alone selects a path at the session root. Only a null path
asks Framework to allocate a unique path within the session.

Pass a natural, unencoded relative path to either `create()` overload.
Use `/` between nonempty components. Accept spaces and Unicode in names.
Reject empty paths, leading, trailing or repeated separators, backslashes,
absolute paths and components equal to `.` or `..`. Reject invalid input
before normalization so different spellings cannot silently claim the same
path. For example, reject `/invoice.pdf`, `reports//invoice.pdf`,
`reports\invoice.pdf`, `./invoice.pdf` and `reports/../invoice.pdf`.

### Reference encoding

Framework encodes each path component as UTF-8 when building `reference()`.
Keep unreserved characters (letters A-Z and a-z, digits, `-`, `.`, `_`, `~`)
and percent-encode the other bytes using uppercase hex. Join components
with literal forward slashes after the `ref://` prefix. Encode spaces as
`%20` and literal plus signs as `%2B`. A percent sign supplied to `create()`
is part of the name. Callers pass the returned reference unchanged.

| Path passed to `create()` | `reference()` | `getFilename()` |
| --- | --- | --- |
| `reports/April Invoice.pdf` | `ref://reports/April%20Invoice.pdf` | `April Invoice.pdf` |
| `reports/résumé.pdf` | `ref://reports/r%C3%A9sum%C3%A9.pdf` | `résumé.pdf` |
| `April%20Invoice.pdf` | `ref://April%2520Invoice.pdf` | `April%20Invoice.pdf` |

On lookup, split the reference path on literal slashes, decode each component
exactly once and apply the same path rules as creation. Reject malformed
escapes, invalid UTF-8, decoded separators and encoded dot segments.
Use the decoded path for lookup and collision checks. Use its final component
for filename metadata and type detection on caller-named resources.

This lets authors use ordinary filenames while preserving the existing
whole-string, whitespace-free reference syntax. Java binding, executor
lookup and attachment handling must share these rules so a reference can
travel unchanged through JSON and resolve to the same resource everywhere.

Framework alone selects the session root from the invocation. Enforce that
boundary on both creation and resolution. Reject absolute paths and any
path that would escape the session, including through filesystem links.
The caller cannot select a different session or access the host filesystem
through the resource API.

## Operator configuration and resource limits

V1 supports accounting at the resource, session and engine levels.
Bind these settings through `LoomspanProperties` and existing Spring Boot
configuration mechanisms. All settings are optional. The following example
shows the effective Framework defaults.

```yaml
loomspan:
  resources:
    directory: ${java.io.tmpdir}/loomspan-vfs
    max-resource-size: 0
    max-session-size: 0
    max-engine-size: 0
    max-resources-per-session: 0
```

An omitted or zero limit means unlimited for that setting alone. Reject
negative values. Enforce every positive limit independently. For example,
a host can cap individual files while leaving aggregate limits unset.
A lower aggregate limit still applies when the individual limit is higher.
This follows the session quota convention and lets hosts choose budgets
appropriate to their workloads. Unlimited settings impose no Framework
cap on that dimension. Physical disk limits and I/O failures still apply.

Group these settings under `loomspan.resources` so operators can configure
the storage location and all capacity limits together. Only the operator
controls these settings. Skill YAML and executor configuration cannot
override them. Validate configuration at startup and identify the setting
in any configuration error. Use Spring's `DataSize` conventions for byte
limits, consistent with existing attachment configuration.

- `directory` is the root under which Framework creates session directories.
  Operators can select a writable location appropriate to the host.
- `max-resource-size` bounds a single write, including a download or database
  stream whose length is unknown.
- `max-session-size` bounds all resources in one execution session, including
  work by child skills, concurrent branches and retries.
- `max-engine-size` bounds all sessions sharing one Framework engine.
  Concurrent sessions can collectively exhaust storage even when each stays
  within its own limit. Count only resources owned by this engine, including
  its incomplete writes and storage pending deletion. Files from other
  engines or prior processes fall outside this accounting. The host manages
  physical capacity across all uses of the volume.
- `max-resources-per-session` bounds the number of resources, including
  empty resources. Many small files consume filesystem and bookkeeping
  capacity even when their combined content is small.

Apply the four storage limits to Framework-created resources. A host
registration allocates no session file and consumes no storage bytes or
resource slot. An explicit copy through `create()` incurs the normal charges.
Keep `loomspan.session.attachments.max-size` independent. A large export
can be transferred to storage without ever becoming a model attachment.
When sending content to a model, enforce the attachment size limit and
require a readable, repeatable source. File format policy belongs to the
consumer.

### Accounting during creation and cleanup

Enforce limits in the shared streaming write path for both creation
overloads. Reserve a resource slot before writing. Account for content
bytes incrementally before accepting each write, including in-progress
writes at every scope. Coordinate reservations across concurrent writers
so two writers cannot spend the same remaining capacity. Checking size
only after close would allow an unbounded stream to fill the volume.

Allow writes up to and including each limit. If creation would exceed a
limit, fail it with an exception identifying the limit and its configured
value. Never publish partial content. Discard the failed write and release
its reservations once cleaned up. Preserve previously completed resources.
Release capacity once for content successfully deleted. If deletion fails,
leave the unreclaimed bytes in the engine's aggregate charge for the rest
of that engine's lifetime. This requires no record of individual failed
deletions. Reading or sharing an existing resource does not consume another
slot or duplicate its byte charge.

## Managed read and metadata contract

Managed streams authorize each underlying read, skip, reset and availability operation
at entry. An admitted operation may update the original caller buffer and deliver an
entire document after expiry; the next operation fails. Bulk transfers stop at the
next denied read. Close always remains available. Expiry requests best-effort close
after active operations settle, without an additional shutdown wait; stuck I/O or
close can retain resources indefinitely.

Metadata requests authorize entry, including cache hits. Known values need no content
read. Host length scans on demand; admitted EOF can complete length or digest after
expiry, while a scan needing another read fails. Only complete successful digests,
including synchronous scan close, enter the shared registration cache. Expiry cleanup
may close asynchronously; its failure does not retract a completed result. Authorized
consumers can reuse the digest after its computing owner expires. An expired handle
cannot use the cache. Hosts own content stability.

## Invocation cleanup and cancellation

Use the existing mission lifecycle, cancellation signals and Framework
shutdown deadlines. Apply the same rules to Java skills and executors.
Do not add a resource timeout, a separate cancellation policy or a monitor
for individual streams.
The owning mission determines access while a session is still running. Cleanup follows expiry asynchronously.

- **Readers.** Consumers close readers promptly. Framework tracks readers
  opened through its resource handles and closes any left open when the
  owning mission returns, is cancelled or loses ancestor authorization. This includes readers
  opened by Java parameter binding. An expired handle cannot open another
  reader. Other invocations' independent readers remain usable while their
  own authority is valid.
- **Writes.** The caller retains ownership of the source passed to
  `create(..., InputStream)`. Framework owns the destination for both
  overloads. On failure or cancellation during creation, revoke write
  access, close the destination and discard the incomplete content.
  Release the path and capacity once cleanup succeeds. A blocked source or
  callback may return late. It cannot resume writing or publish after
  revocation, even if it ignores interruption or catches a write failure.
- **Publication.** Successful close and verification precede the original mission's
  final eligibility decision under the session registry. Expiry before that decision
  prevents publication; expiry afterward cannot reverse publication. Publication and
  abandonment are irreversible outcomes coordinated by the same registry monitor.
  Published paths, bytes and slots belong to the session until completion. Producer
  cancellation and reader closure do not release them. Completion fences admission
  immediately; physical reclamation runs asynchronously and can remain blocked
  indefinitely. Failed deletion retains measured engine capacity.
- **Shutdown.** Use the existing shutdown sequence to let admitted work
  finish or cancel it at cutoff. Revoke affected handles immediately on
  cancellation. A slow filesystem close or deletion must not extend the
  existing wait for execution to stop.

Separating loss of access from physical reclamation lets Framework honor
its execution deadlines without depending on application code to return
or the filesystem to release a file immediately.

## Session directory cleanup

Revoke access at session completion and make one best-effort cleanup pass
over the owned session directory as soon as outstanding filesystem operations
safely permit. Use the existing session completion path in
`LoomspanSessionRunner` for success, failure and cancellation. Keep deletion
within the owned session directory, including when links are present.

If deletion fails, log a warning and continue cleaning up other files.
Preserve the original invocation result or failure. Do not retry deletion
or retain failed paths for later work. Occasional leftover files are an
accepted trade-off for keeping cleanup simple and bounded.

During graceful shutdown, sessions that reach completion use the same
cleanup path. Respect the existing cutoff even if files remain. Add no
resource-specific shutdown hook, extra cleanup pass or wait period.

Framework performs no startup scan, periodic filesystem sweep or discovery
of abandoned directories. A session absent from one engine's memory could
still belong to another live engine. The host owns recovery after crashes
and cleanup of any leftovers. The JVM temporary directory provides a default
location without guaranteeing automatic deletion.

### Cloud follow-up

The separate Loomspan Cloud ticket
`ai/thoughts/tickets/2026-12-19-binary-resource-storage.md` covers deployment
storage, recommended finite overrides and orphan recovery. Missing Cloud
overrides or unlimited settings may warrant an advisory warning. They must
never prevent startup or execution. Extension authors handle ordinary
resource failures through the public API. They have no storage provisioning,
quota configuration or orphan recovery responsibilities.

## Public Java API

Framework supplies the same mission-owned `SkillResources` API to both
forms of Java execution. Keep it focused on resource operations.

- An `@SkillExecutor` obtains it through `invocation.resources()`.
- An `@SkillMethod` can declare a `SkillResources` parameter. Framework supplies
  it automatically and excludes it from the generated business input schema.

The handle grants access to its original mission's session and expires when owning
work returns, on cancellation, framework cutoff or session completion.
Resources created through it remain available to other
skills in the session through their own handles.

Explicit access ties authority to the original mission and can be passed to helper
methods without a Spring service looking up the current session on a thread.
Use this single access model. Keep session lookup internal and avoid a
general-purpose execution context. Only the injected `SkillResources` service
is excluded from business inputs. A `SkillResource` parameter represents an
actual input supplied to a skill.

### Creating and resolving resources

Both `SkillResources.create()` overloads take an optional session-relative
path as their first argument and share one streaming write path.

```java
public interface SkillResources {
    SkillResource create(@Nullable String path, @Nullable String contentType, InputStream input)
        throws IOException;

    SkillResource create(@Nullable String path, @Nullable String contentType, ResourceWriter writer)
        throws IOException;

    SkillResource resolve(Object value);
}

@FunctionalInterface
public interface ResourceWriter {
    void write(OutputStream output) throws IOException;
}
```

| Path argument | `reference()` | `getFilename()` |
| --- | --- | --- |
| `"invoice.pdf"` | `ref://invoice.pdf` | `invoice.pdf` |
| `"customers/123/invoice.pdf"` | `ref://customers/123/invoice.pdf` | `invoice.pdf` |
| `"reports/April Invoice.pdf"` | `ref://reports/April%20Invoice.pdf` | `April Invoice.pdf` |
| `null` | `ref://` followed by a unique generated path | `null` |

Create the resource at the supplied path if it is available. If the path
already exists or another writer is creating it, fail with an exception
that identifies the path as already in use. Never overwrite or automatically
rename a caller-supplied path. Enforce this rule atomically so concurrent
writers cannot both claim the same path.

The caller closes a supplied `InputStream`. Framework creates and closes the
destination stream, enforces resource limits and returns a `SkillResource`.
The writer uses the destination stream only during the callback.

Framework makes the resource available only after the write and stream close
succeed. On failure, cancellation or a limit violation during creation,
Framework discards the incomplete resource and releases its path for reuse
once cleanup succeeds. Callers need no separate commit operation and receive
no writable handle to the completed resource.

The stream overload fits JDBC results, HTTP responses and object downloads.
The callback fits PDF, image and archive writers that produce bytes directly.
The stream overload can delegate via `input::transferTo`. This keeps both
forms convenient without separate buffering, builders or commit protocols.

### Consuming resources

Expose both completed Framework resources and registered host resources
through the same read-only Spring `Resource` subtype.

```java
import com.fasterxml.jackson.annotation.JsonValue;
import org.springframework.core.io.Resource;

public interface SkillResource extends Resource {
    @JsonValue
    String reference();
    String contentType();
    String sha256() throws IOException;
}
```

Resolve either kind of registered resource to a `SkillResource` through the existing
reference resolver. Executors receive that handle for resolved resource
inputs. Java skills can declare `SkillResource` for the additional metadata
or use the existing `Resource`, `InputStream` and `byte[]` bindings for the
same resource. Reuse Spring resource recognition in schema generation,
binding and attachment handling. Apply host wrapping at the direct input
boundary. Never rewrap an expired or foreign `SkillResource` as host input.

Use Spring's `getFilename()`, `contentLength()` and `getInputStream()`.
For Framework-created content, compute the actual byte count and hexadecimal
SHA-256 digest during creation. Return the recorded size from `contentLength()`
so all metadata is available without rereading the content. Host wrappers
follow the on-demand rules above.

Multiple skills in the same session can read the resource. Each call to
`getInputStream()` returns an independent stream positioned at the beginning.
Consumers close the streams they open. Access remains subject to invocation
and session lifetimes.

Consumers can deliberately buffer content with Spring's inherited
`getContentAsByteArray()` and `getContentAsString(Charset)`. Keep the
backing storage private. Report `isFile()` as false and leave `getFile()`,
`getFilePath()`, `getURI()`, `getURL()` and `createRelative(...)` unsupported.
Keep physical paths out of resource descriptions. Expose no mutation or
deletion operations. Cleanup follows the ownership rules above.

## Returning resources from Java

Apply the same result conversion to `@SkillMethod` and `@SkillExecutor`.
Convert results while the invocation handle is still valid. Java authors
can keep resource values strongly typed and exchange ordinary references
with other skills. Returning a resource never extends its lifetime.

### Direct return

In `JavaSkillInvoker`, handle a top-level `SkillResource` alongside the
existing string case, before Jackson serialization.

```java
if (result instanceof SkillResource resource) return resource.reference();
```

Returning the handle and returning `resource.reference()` both produce
the exact text `ref://invoice.pdf` for that path. Jackson alone would add
JSON quotes to a top-level string. The explicit branch preserves the
plain-text contract for whole-result handoff and works even when an
application mapper ignores annotations. As with any bare reference, an
executor using an output transform must supply a complete JSON value.

### Structured return

Annotate `SkillResource.reference()` with Jackson's `@JsonValue`. When a
resource is a value inside a record, DTO, map, collection or array, the
application mapper writes it as a JSON string. For example, a producer
can return a record containing the handle directly.

```java
public record InvoiceResult(String customerId, SkillResource document) {}
```

Returning `new InvoiceResult("123", invoice)` with default property naming
produces the following JSON.

```json
{"customerId":"123","document":"ref://invoice.pdf"}
```

This keeps the application's property naming and ordinary JSON conversion
while avoiding a custom module or recursive traversal of application objects.
Only `SkillResource` carries this annotation. Ordinary Spring resources have
no implicit session reference. The annotation governs serialization only.
Resolving incoming strings still requires the receiving contract and session.

Automatic nested conversion requires an application mapper that honors
`@JsonValue`. Applications that disable annotation processing should return
explicit reference strings in structured results. Do not override the
host's mapper settings.

### Evidence from design verification

Temporary Java probes used Loomspan's `JavaSkillInvoker`, Jackson 3.1.8
and a test interface extending Spring `Resource` with `@JsonValue` on
`reference()`. The default mapper and a snake-case mapper preserved the
encoded reference in records, maps, lists, arrays and nested combinations.
The probes confirmed that serialization did not open the stream or call
filename, description, length or digest accessors. The snake-case mapper
still emitted `customer_id` for the surrounding field.

The unmodified invoker produced a quoted JSON string for the direct handle.
A temporary copy with the direct-return branch produced the same bare text
as an explicit reference. With annotation processing disabled, that branch
still worked but nested serialization attempted to read Spring's description.
These probes establish feasibility. Repeat the checks against the production
types in the implementation tests.

## Reference strings and input schemas

Keep the existing `ref://` string representation across skill results,
JSON and child input bindings. A Java producer can return a resource directly
or include it alongside ordinary business fields. The following JSON uses
the same reference text in two fields with different purposes.

```json
{
  "document": "ref://customers/123/invoice.pdf",
  "caption": "ref://customers/123/invoice.pdf"
}
```

The receiving input contract controls which values Framework resolves.
An executor author can accept the document and also keep the exact same
text as a caption.

```yaml
input_schema:
  type: object
  properties:
    document:
      type: string
      x-loomspan-resource: true
    caption:
      type: string
  required: [document]
```

With this input and no transform, `invocation.input().get("document")`
is a `SkillResource` for the published session resource. The caption is
still a Java `String`. A producer needs no knowledge of the consumer's
Java types. Consumers read metadata from the resolved resource, so producers
need no JSON wrapper, duplicate metadata or custom serializer. Plain text
and JSON remain usable by existing bindings. A `child_result` binding can
select a bare reference with `path: ""` or the example field with
`path: /document`. The receiving field determines how to use that value.

### Resource binding and model attachments

The author decides whether a model needs the file contents. A skill that
forwards an invoice to storage can pass a reference the whole way. A model
asked to summarize the invoice needs the document itself. The producer can
return the same reference in both workflows.

| Author's intent | Input field | Effect |
| --- | --- | --- |
| Preserve text | `type: string` | Keep the string literal in an explicit schema. |
| Pass a file through a model skill | `type: string` and `x-loomspan-resource: true` | Validate the session reference and give the model the reference string alone. |
| Use a file in an executor | `type: string` and `x-loomspan-resource: true` | Bind the resource for application code under the resolution rules below. This alone never attaches bytes to a model request. |
| Ask a model to read a file | `type: string` and `x-loomspan-attachment: true` | Resolve the source and include its contents as media in the model request. |

For example, a planner coordinating upload and email of a 100-page report
can declare the following input.

```yaml
input_schema:
  type: object
  properties:
    document:
      type: string
      x-loomspan-resource: true
  required: [document]
```

Given `{"document":"ref://reports/annual-report.pdf"}`, verify that the
reference resolves in the active session before calling the model. Preserve
the string in the model's input and child bindings. Do not read the file,
inline its bytes or add it to the media list for this field. An unknown
reference fails validation at execution time. An ordinary string field
would preserve the same text without checking whether the file exists.

A child model skill that summarizes the same report can instead declare
the following input.

```yaml
input_schema:
  type: object
  properties:
    document:
      type: string
      x-loomspan-attachment: true
  required: [document]
```

The attachment flag alone requests delivery. Authors need no second resource
flag, media category, MIME list, storage path or knowledge of the producer.
Only an explicit attachment request sends file contents as model media.
Each receiving skill makes this choice independently. A child's request
for media does not attach the document to its parent's requests.

Keep both annotations because the execution type alone cannot distinguish
coordination from document analysis. A planner may make several model calls.
`StepLoopMissionExecutionEngine` carries the skill's attachments into later
step requests. Sending a large file on each call can consume model context,
increase latency and cost, or exceed provider limits. A reference lets the
planner route the file without spending that context on its contents.

Define `x-loomspan-attachment` as a boolean on input string leaves, including
nullable leaves. Only `true` enables attachment handling. Treat `false` like
omission. Preserve normal requiredness, nullability and nested traversal.
Omitted optional values and permitted nulls produce no media. Reject the
object form at schema compilation. Remove `media_type` and
`allowed_content_types` entirely. Keep no alternate declaration syntax.

In `StandardSchemaCompiler`, reject a field that sets both
`x-loomspan-resource` and `x-loomspan-attachment` to `true`.
Report the schema path and name both annotations. The author
must choose whether the model receives the file contents. Neither flag
takes precedence at runtime.

Only model skills can declare `x-loomspan-attachment: true`. Reject it
anywhere in an executor input schema at skill definition compilation,
including when the executor has an input transform. Report the field path
and direct the author to `x-loomspan-resource: true`. An executor makes no
Framework model request to receive the attachment. Accepting the flag as
another way to bind a file would give it two meanings. Enforce this rule
where the skill form is known. An explicit `false` remains equivalent to
omission.

### Resource binding in authored and generated inputs

Rename `x-loomspan-runtime-ref-capable` to `x-loomspan-resource` throughout
Framework. Allow the same boolean annotation on authored and generated
input string leaves, including nullable strings. Retire the old spelling
without an alias. Keep this annotation input-only. Output schemas describe
reference values as strings.

Java authors select a resource by declaring `SkillResource`, Spring
`Resource`, `InputStream` or `byte[]`. Generate `x-loomspan-resource: true`
for these leaves. YAML authors express the same intent with one annotation.
Use the existing schema traversal for nested properties, array items and
map values. This gives both authoring styles one validation and resolution
path and avoids requiring attachment configuration for an ordinary upload.

Java input records and DTOs support `SkillResource` properties, including
inside nested records, DTOs, arrays, collections and maps with string keys.
For example, a skill can take a single `UploadRequest` argument.

```java
public record UploadRequest(String key, SkillResource document) {}
```

Bind `document` to a live handle owned by the receiving invocation, with
the same lifetime as a top-level parameter. Preserve that handle through
object construction without reading its content or serializing it. Keep
the application's property naming and conversion rules for ordinary fields.
The generated schema already describes nested resource leaves. Authors
should be able to group related inputs without changing how a file binds.
Passing the whole object through Jackson's `convertValue` can turn the
handle back into a string through `@JsonValue`. That output annotation
cannot reconstruct a handle with the receiving invocation's authority.

- For a marked leaf, every supplied non-null JSON value must be a complete
  `ref://` string. Reject plain text, malformed references and unknown
  session resources before invoking application code or a model. Identify the failing
  input location. Schema validation can check syntax. Verify availability
  in the active session even when a transform needs the original string.
- Let `required` govern omission and the declared type govern nullability.
  Preserve supported direct Java inputs and their binding rules. For JSLT,
  use the explicit registration step below for marked host resources.
- In an explicit schema, preserve literal strings at unmarked or false
  leaves, including open properties, unless attachment handling is enabled.
  Keep the existing separate behavior for generic inputs without a schema.
  Without an input transform, those inputs resolve whole `ref://` strings
  recursively. Never interpolate references embedded in longer text.

### Automatic binding and explicit resolution

JSLT is optional. A producer can return a reference alongside customer
data, destination keys or other JSON fields. Ordinary child input bindings
can transfer those values directly. Use a transform only when the executor
needs a different shape or computed values.

Keep automatic binding for Java skill parameters and executor inputs without
an input transform. Also expose `SkillResources.resolve(Object value)` to
both Java roles for dynamically selected values and transformed inputs.
Use the same session lookup and mission ownership checks for both paths.
Verify publication or a live host registration before resolution. An
existing file alone cannot establish either condition.

- For a complete `ref://` string, return a handle to the registered resource
  in the current session.
- For an existing `SkillResource`, verify Framework ownership, session and
  invocation validity before returning it. Never extract the reference
  from an expired handle to bypass its lifetime checks.
- Reject null, unsupported types, malformed or unknown references and
  unauthorized or expired handles. Never coerce arbitrary objects to strings.

Accepting either representation lets one executor serve several YAML skills
without branching on their transform configuration. This call works whether
`body` is an automatically bound handle or a string produced by JSLT.

```java
var document = invocation.resources().resolve(invocation.input().get("body"));
```

### Optional JSLT transforms

For direct and child executor calls with `input_transform`, prepare the
input in this order.

1. Validate the assembled business input against the receiving schema.
   Check repeatability without opening host streams. Validation alone and
   preparation of a deferred invocation must never allocate references.
2. During authorized execution, walk the original schema before checking
   JSLT input for JSON compatibility. At each `x-loomspan-resource: true`
   leaf containing a repeatable host Spring `Resource`, wrap and register
   it in the active session as described above. Put its UUID reference
   string in the transform input, leaving the caller's input unchanged.
   For an existing marked reference, verify availability in the session
   and keep the original string. Do not allocate a second reference.
3. Apply the normal JSON admission checks to the prepared object. Reject
   remaining live Java handles, including Spring resources at unmarked
   or generic fields. Never serialize a resource object or its bytes.
4. Run JSLT once and deliver its JSON object result unchanged. The executor
   explicitly resolves only the values it consumes as resources.

For example, if the host supplies a `FileSystemResource` at the marked
`document` field, the expression `{"body": .document}` receives and moves
a string. The executor input could be

```json
{"body":"ref://550e8400-e29b-41d4-a716-446655440000"}
```

Calling `invocation.resources().resolve(invocation.input().get("body"))`
opens access to the original host resource under the invocation's lifetime.
Wrapping requires no content read or file copy. The same expression and
executor work for a resource created by an earlier skill because both
sources reach JSLT as ordinary strings. This keeps storage details out of
the transform and avoids a custom JSLT type or serializer.

For the document and caption example above, a YAML author could write

```yaml
input_transform:
  language: jslt
  expression: '{"body": .document, "label": .caption}'
```

Both fields contain the same string. The executor resolves `body` with the
call above and reads `label` as text. The original schema describes the
source fields. JSLT may rename, duplicate or drop them. Matching by string
value would also convert the label. Explicit lookup avoids tracking values
through JSLT or requiring authors to declare a second schema.

An `output_transform` alone leaves input binding unchanged. Output JSLT
continues to require exactly one JSON value. Return a structured result
containing the reference or a JSON-quoted string for that path. A bare
Java reference string is valid as a text result but is not JSON. Carry
references through output transforms as strings for the receiving skill
to interpret.

## Filenames and content types

Use the final component of a caller-supplied path as the descriptive
filename. The same filename can occur in different directories. For example,
`customers/123/invoice.pdf` and `customers/456/invoice.pdf` both yield
`invoice.pdf`. For a null path, `getFilename()` returns null. The generated
path plays no part in content type detection.

Every `SkillResource` has an authoritative content type. Resolve it once
when creating the resource or registering a host wrapper. A wrapper starts
with the host's descriptive filename, if available.

1. If supplied, parse and validate the explicit MIME type with Spring Core's
   `MimeTypeUtils`. Require a concrete type and subtype. Reject invalid values
   and wildcards such as `*`, `*/*`, `image/*` and `application/*+json` even
   when Spring accepts them. A wildcard describes a range of possible types
   and cannot identify the content of one resource. Accept valid parameters
   such as `text/plain;charset=UTF-8`. A valid supplied type takes precedence
   even if the filename suggests another type. An invalid explicit value
   fails creation rather than falling through to filename detection.
2. Otherwise, if a filename exists, use Java's
   `URLConnection.guessContentTypeFromName(filename)` on that name.
3. If no type is available, use `application/octet-stream`.

A database value may have neither a filename nor a known type. A generated
image may have only a type. Preserve missing names so consumers can choose
meaningful names for their own destinations. A non-null content type gives
every consumer a usable fallback.

The JDK lookup uses the descriptive name without reading bytes or requiring
a physical path. It covers the common attachment extensions without adding
Spring Web or a detector library. Accept that mappings can vary across JDKs.
Use an explicit type when the producer knows it. Avoid `Files.probeContentType`
because installed detectors and backing filenames can differ across hosts.

### Content types in model requests

When `DefaultMissionInputMaterializer` receives a `SkillResource`, directly
or through a reference, use its recorded `contentType()`. This applies to
Framework-created content and registered host wrappers. For an ordinary
repeatable Spring `Resource` supplied directly as an attachment, use the same
filename lookup and `application/octet-stream` fallback as resource creation.
Pass the resulting MIME type and resource to Spring AI. Its media call
already accepts both. No separate media category is needed.

For example, a resource named `invoice.png` with explicit type
`application/pdf` retains that type. An unnamed resource with no known
type travels as `application/octet-stream`. A producer that knows an
unnamed stream is a PDF can supply `application/pdf` to `create()`.

MIME metadata describes the producer's content. It cannot prove that the
bytes are suitable for a particular operation. Remove Framework MIME
allowlist enforcement, the single-allowed-type fallback and image signature
inspection. A general upload can accept arbitrary files. A PDF processor
can check the format it actually supports. Workflows requiring validation
before model delivery can call a validation skill first. Surface provider
failures through the usual model error handling when a provider cannot
consume a format.

## Java usage examples

These snippets show the agreed Java calls. Application helpers and SDK
setup are illustrative. Returning `reference()` passes the session-relative
reference string to another skill within the session. Return a durable
provider identifier to a host that needs later access.

### Create from an existing stream in an executor

A database executor can call this helper with a live result set. The
synchronous copy finishes before the source stream closes. This illustrates
a possible use of the API without selecting a database result format.

```java
SkillResource readDocument(SkillExecutorInvocation invocation, ResultSet row)
        throws SQLException, IOException {
    // The query selected a non-null binary column without file metadata.
    try (InputStream input = row.getBinaryStream("content")) {
        return invocation.resources().create(null, null, input);
    }
}
```

For a known PDF the same call is
`invocation.resources().create("invoice.pdf", "application/pdf", input)`.

### Generate a PDF in an ordinary Java skill

Only `customerId` is a business input. Framework supplies the service and
closes the output stream after the callback finishes.

```java
@SkillMethod(name = "generate-invoice", description = "Generate an invoice")
public SkillResource generateInvoice(
        @SkillParam String customerId, SkillResources resources) throws IOException {
    return resources.create("invoice.pdf", "application/pdf",
        output -> pdfGenerator.write(customerId, output));
}
```

### Inspect resource metadata

Here `document` is a business input. The map allows an absent filename.
For a host wrapper, the first digest request reads the source.

```java
@SkillMethod(name = "inspect-document", description = "Inspect document metadata")
public Map<String, Object> inspectDocument(@SkillParam SkillResource document) throws IOException {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("filename", document.getFilename());
    result.put("contentType", document.contentType());
    result.put("sizeBytes", document.contentLength());
    result.put("sha256", document.sha256());
    return result;
}
```

### Stream a resolved input to object storage

The executor accepts a bound resource or a transformed reference string.
The application selects the destination key independently of the optional
filename. Its storage client consumes the stream before the method returns.

```java
@SkillExecutor(name = "upload")
public String upload(SkillExecutorInvocation invocation) throws IOException {
    var document = invocation.resources().resolve(invocation.input().get("document"));
    var key = (String) invocation.input().get("key");
    try (InputStream input = document.getInputStream()) {
        s3Client.putObject(
            PutObjectRequest.builder()
                .bucket(bucket).key(key).contentType(document.contentType()).build(),
            RequestBody.fromInputStream(input, document.contentLength()));
    }
    return key;
}
```

## Framework integration and verification

Keep the supported API small. Include intended public types in the
`LoomspanPublicSurfaceArchitectureTest` allowlist, README and supported-surface
tests. Keep session internals and storage implementation out of public signatures.

For both Java roles, verify exact bare text for direct resource returns
and explicit strings. Check automatic nested conversion with default and
custom property naming, including a percent-encoded reference. Assert
serialization needs no content or metadata reads. Exercise a mapper with
annotations disabled using direct returns and explicit nested strings.

Use `ExecutorApplicationIntegrationTest` as a starting point for a producer
and consumer in the same session using only the public API. Verify both creation
paths, schema exclusion, repeated and concurrent reads, isolation, handle expiry,
cleanup after success, failure and cancellation, and metadata precedence.
Cover duplicate names in different directories, missing metadata, unknown
extensions and invalid MIME types. Verify root-level filenames and unique
paths for unnamed resources. Test successive and concurrent creation at
the same path, preservation of the original content and retry after a failed
write releases the path.
Pass the same resource through all four Java parameter types and a resolved
executor input. Verify metadata access without rereading Framework-created
content and storage privacy through the inherited Spring API.
Exercise `UploadRequest` and a DTO containing a list of records with
resource-valued maps through generated schemas and actual Java invocation.
Cover both session references and direct host resources. Verify ordinary
fields respect custom property naming, binding never opens or serializes
the resource, the skill can read it and the retained handle expires on return.
Pass two host files with identical basenames and different content through
one session. Verify distinct UUID references, child lookup, no file copy
or storage charge, lazy metadata reads, rejection of one-shot sources and
survival of both originals after success, failure and cancellation.
Verify that validation and invocation reject a known single-use wrapper
input without opening it or entering application code. Assert the field
path and actionable message. Exercise a custom source that fails on a later
read and verify a failed digest is never cached.
Verify that a producer can choose a nested path, that two sessions can use
the same path for different content, and that neither writes nor reads can
escape the session root.

### Integration points to check while scoping

- Update `VfsRef` to reject ambiguous paths before its existing normalization
  can collapse them. Exercise the encoding examples through `DefaultRefResolver`
  and explicit lookup. Verify literal percent signs, plus signs, malformed
  escapes, encoded separators and dot segments, and preservation of literal
  text containing a reference. Keep filename detection on decoded names.
- Apply the annotation rename consistently in `StandardSchemaCompiler`,
  `LoomspanMethodInputSchemaGenerator`, `SkillInputValidator`,
  `InputReferenceTraversal` and `ChildInputBindingProjection`. Update tests,
  fixtures and authoring documentation. Preserve existing dispatch eligibility
  checks through the rename.
- Exercise the document and caption example with a real producer and a
  `child_result` binding in the same session. For a fresh root invocation,
  verify that a reference from another session cannot retrieve its bytes.
  Check authored and generated
  schemas, nested fields, generic inputs, missing and nullable values, invalid
  references and rejection of the retired annotation.
- `SessionLocalVirtualFileSystem` resolves existing files within a supplied
  session. `DefaultRefResolver` recognizes `ref://` strings and delegates to
  that filesystem. Extend this path with Framework-managed creation,
  publication, metadata and cleanup. The `ref://payload.txt` fixture in `ExecutorApplicationIntegrationTest`
  uses internal session access and manual cleanup. Verify the equivalent
  handoff through the public API without exposing a physical path or copying this
  fixture's naming convention into the contract.
- In `ExecutionCoordinator`, prepare marked host references before
  `validateTransformInput`. Ensure the transformed route never substitutes
  live handles for reference strings before JSLT. Extend
  `ExecutorInputTransformIntegrationTest` with a marked host file renamed
  by JSLT and resolved by the executor. Verify the source stays unopened
  until consumed and survives transform failure. Keep the generic direct
  Java handle rejection. Update the generic child reference case to expect
  a string through JSLT instead of failure on a resolved Spring object.
  Cover identical document and caption strings, the same executor with and
  without a transform, expired and foreign handles, explicit lookup failures
  and output transforms with structured and bare results.
- Verify omitted and zero limits independently, rejection of negative
  settings and enforcement of positive limits. Exercise exact limits and
  one byte or resource over, unknown-length streams, empty files, concurrent
  writers within and across sessions, and capacity recovery after cleanup.
- Verify that a resource above the attachment limit but within resource
  limits can be created and read by a skill. `DefaultMissionInputMaterializer`
  must still enforce the attachment limit when it is used as an attachment.
- Update `StandardSchemaCompiler`, `AttachmentSchemaNodes`, input validation,
  reference traversal and binding projection to recognize boolean values
  consistently. Remove dependencies on media categories and allowed-type
  lists from `LoomspanAttachment`, descriptors, traces and error reporting.
  Retain the actual content type. Update fixtures, tests and authoring guides.
- Test that enabling both flags on the same field fails schema compilation
  with the field path. For model skills, allow either flag alone, an explicit
  false alongside true, both false and different flags on separate fields.
  For executors, reject attachment true at definition compilation at both
  top-level and nested leaves, with and without an input transform. Check
  the diagnostic names the path and the resource flag. Accept attachment
  false with the resource flag enabled or omitted.
- Test boolean true, false, omission, nullable fields, nested attachments
  and rejection of object declarations. Use the same reference in a
  forwarding workflow and a model attachment. Inspect the initial and
  subsequent model requests. Verify the planner receives the reference
  without opening the source or sending media, the analysis child receives
  the attachment and the parent's next step still carries only the reference.
  Verify an unknown marked reference fails before any model request.
  Cover both standard and planning execution.
- Pass a repeatable host file directly to a model's marked resource field.
  Check `DefaultMissionInputMaterializer` and
  `StepLoopMissionExecutionEngine.planningInput` when there are no
  attachments. Verify the same UUID reference reaches planning, later
  requests and an upload child's input binding. Check the standard model
  request separately. Assert no media, no change to the caller's input
  and no content read until the child opens its handle.
- In `DefaultMissionInputMaterializerTest`, cover conflicting filenames,
  explicit and inferred types, unknown types, valid MIME parameters,
  registered host wrappers and ordinary Spring inputs. Verify that size and
  repeatability checks remain, and that materialization requires neither
  a MIME allowlist nor a matching image signature. Retain wildcard rejection
  at resource creation.
- Verify entry namespace placement and two independent engines using the
  same temporary root. Cover directory creation collisions, normal cleanup,
  cancellation, graceful shutdown and deletion failure. Confirm that startup
  and cleanup leave unrelated files, prior process directories, trace files
  and the other engine's active sessions untouched.
- Exercise both Java roles with a leaked reader, concurrent independent
  readers, an interrupted copy and a callback returning after cancellation.
  Verify that Framework closes its streams, leaves the supplied source
  caller-owned and prevents late publication. Race cancellation against
  publication and check both outcomes. Simulate a failed deletion and verify
  a warning, no retry, unchanged invocation outcome and retained accounting
  for unreclaimed bytes. Verify that normal completion during shutdown uses
  the same cleanup path and cutoff does not wait for another attempt.
  Use `MissionLifecycle` and `MissionWorkExecutor` as the authority
  for existing cancellation and shutdown behavior.
- Verify that deferred handoff and release of an unused admission neither
  read host content nor create a session registration. On execution, test
  a live source through both validation and binding. Check that recording
  the invocation never opens its stream or serializes its bytes.
- Verify that returning a reference preserves the exact result text without
  extending access. Cover both `SkillTemplate` and `AdmittedSkillInvocation`.
  Delay physical deletion and verify that retained handles and streams
  still lose access at completion. Exercise a same-session upload that
  returns the provider's object key to the host.
