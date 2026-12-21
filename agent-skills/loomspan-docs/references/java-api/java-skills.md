---
audience: loomspan-application-developer
status: development
applies_to: bundled-loomspan-revision
coverage: source-verified
---

# Java Skill and Executor Declarations

## Declare one skill

Use `@SkillMethod` on an application-owned Spring bean method to declare one directly callable Java skill. No companion YAML is required. `SkillTemplate` takes its exact namespace and local name separately. A YAML parent's `allowed_skills` uses an owner-relative or qualified authored reference.

```java
import ai.loomspan.api.SkillMethod;
import ai.loomspan.api.SkillParam;
import org.springframework.stereotype.Component;

@Component
public class InvoiceLookup {
    @SkillMethod(name = "invoice-exists", description = "Find whether an invoice reference already exists")
    public boolean exists(
            @SkillParam(description = "Invoice reference") String reference) {
        return false; // application-owned lookup
    }
}
```

Call this skill with `skills.invoke("default", "invoice-exists", Map.of("reference", "INV-42"))`, where `skills` is the injected `SkillTemplate`.
Read the returned `SkillInvocationResult.text()` for the converted Java value
and `sessionId()` for the root execution identity.

The runtime method annotation has three elements:

```java
String name() default "";
String namespace() default "default";
String description();
```

An omitted or empty `name` uses the Java method name verbatim. A nonempty name
is used verbatim. Both namespace and local name have 1–64 ASCII characters,
match `[a-z][a-z0-9]*(?:-[a-z0-9]+)*` exactly, and exclude the substrings
`anthropic` and `claude`. The pair satisfies
`namespace.length() + 2 + localName.length() <= 64`. In `order-support`, 49 local
characters succeed and 50 fail. `search()` can omit its name. `findOrder()`
declares `name = "find-order"`. Invalid declarations fail startup with the bean,
method and advice to provide a valid annotation name or rename the method.

Both Java annotations default their namespace to `default`. Startup YAML belongs
to `default`, including nested files. Supplied YAML uses its reloader namespace.
Callable identities are unique across YAML and Java within each namespace, and
render as `namespace:local-name`. Equal local names in different owners remain
distinct. Overloads with the same selected pair collide. Bean aliases and compiler
bridge methods do not create additional registrations. Diagnostic bean and method
locations identify the declaration.

A YAML `mapping` key is rejected, including null, empty, and scalar forms. Remove the wrapper and put its chosen callable name and description on the annotation.

The example registers `default:invoice-exists`. See the [identity rules](../skill-authoring/mental-model.md#canonical-namespace-identity) for exact grammar, limits and reference syntax.

## Inputs, results, and lifecycle

`@SkillParam` is a runtime parameter annotation with `description() default ""` and `required() default true`. Descriptions SHOULD explain meaning and constraints. Optional parameters MUST use nullable reference types: omission binds null, so an optional primitive fails startup.

The Java signature and parameter metadata produce a compiled canonical input contract and tool schema. Generation uses resolved inherited generic types and the application mapper's binding names. Root validation checks the compiled contract before invocation. Read [reflected Java input contracts](../skill-authoring/input-contracts.md) for scalars, Object, generic and typed maps, DTOs, collections, runtime references, and null semantics.

Successful Java values use one conversion contract for both declaration roles:

| Returned value | Text |
| --- | --- |
| `null` or `void` | Empty String |
| Non-null `String`, including empty or whitespace-only text | Exact original String, without JSON quoting |
| Direct `SkillResource` | Exact reference String, without JSON quoting |
| Any other non-null value | JSON using the application Jackson mapper |

The public root facade returns this converted text in `SkillInvocationResult.text()`
alongside the root `sessionId()`. The ID matches the canonical trace and any
delivered execution view, including when diagnostic retention removes the trace.

An executor YAML leaf with
[`output_transform`](../skill-authoring/executor-skills.md#publish-a-transformed-executor-result)
uses that text as the transform's JSON input and publishes the transformed JSON.

Serialization failures and application exceptions propagate as failures. There is no exception-to-successful-text adapter. Java callable declarations do not have a YAML output schema, prompt, model, or planning configuration. A method may implement application-owned I/O; Loomspan makes no model request merely to execute it.

Java roots and children use the common mission lifecycle. Root observers receive available completed history after success or post-session failure. Java children retain the enclosing tool boundary, and only successful completion contributes their exact direct name to task/evidence accounting. Parent mission state resumes after return or failure.

Java work uses the same bounded mission submission, timeout, interruption, and cleanup path as model execution. A timed-out or interrupted invocation closes its mission and fences late runtime writes, even if application code ignores interruption. This does not undo application side effects; Java implementations SHOULD honor cancellation and provide their own I/O bounds.

## Reference-only executor declaration

`@SkillExecutor` is a runtime method annotation with exactly these elements:

```java
String name() default "";
String namespace() default "default";
String config() default "";
```

An executor method MUST accept exactly one
`ai.loomspan.api.extensions.v1.SkillExecutorInvocation` parameter. The Java
parameter selects v1; no manifest/version switch or application implementation
is accepted. It supports the same return values as `@SkillMethod`. Omitted names and exact namespace validation follow the callable identity rules above. `config` records an optional configuration path; empty selects no configuration.

Loomspan discovers executor methods and preserves Spring proxy invocation. A YAML leaf selects one with `executor:` and executes as `SkillKind.JAVA`, retaining its YAML input contract and operation configuration. Configuration selection and registration ownership come from the captured executor namespace generation. An executor is reference-only: it has no generated callable schema, catalog entry, `allowed_skills` membership or `SkillTemplate` invocation route. Callable and executor names have separate indexes, so both roles may share one qualified identity; duplicates within either role fail. A bean may declare either or both roles.

The final Framework-created class has these captured read-only accessors:

```java
Map<String, Object> input();
Map<String, Object> skillConfig();
Map<String, Object> executorConfig();
Map<String, Object> consumerExecutorConfig();
String skillName();
String executorConfigGenerationId();
String consumerConfigGenerationId();
```

Framework supplies the executing YAML skill's `config` and canonical qualified name,
the selected owner and foreign leaf-namespace consumer maps, and the executor namespace's captured
generation ID, even when the annotation declares no configuration path.
`input()` supplies validated, reference-resolved business input by default.
When the executing leaf declares `input_transform`, `input()` supplies the
complete resulting JSON object. Executor Java code continues to use this v1
invocation class. Invocation performs no live registration lookup or
configuration rebinding. Domain configuration validation and application resources
remain application-owned.
[Executor input transform](../skill-authoring/executor-skills.md#transform-executor-input)

`consumerConfigGenerationId()` is the nonblank process-local ID of the captured
namespace generation owning the executing YAML leaf. It is supplied even when
the consumer map is empty or no selector is declared. It equals
`executorConfigGenerationId()` for same-namespace execution; a foreign parent
does not determine either identity. Identical-settings publication still gives
new work a new consumer ID. Retained handoffs keep both original IDs and settings
across replacement, removal and recreation. Either ID can be matched to its
namespace generation's existing retirement notification; resource ownership and
shutdown cleanup remain application responsibilities.

`SkillExecutorTest` validates metadata.
`ExecutorGenerationExecutionIntegrationTest#leafConsumerConfigurationIsCapturedIndependentlyAcrossParentsAndPublication`
verifies captured identity, identical-settings rotation and retirement correlation.

There is no public constructor or builder. Captured values are non-null and metadata strings nonblank; valid strings retain their exact text. All four maps are defensively copied recursively into unmodifiable map/list containers, preserving nulls. Other leaves retain identity, including Spring `Resource` handles, arrays and arbitrary application objects. This does not freeze those objects or copy/freeze resource bytes. There is no builder, authentication field, context bag or internal runtime value in the invocation.

`consumerExecutorConfig()` selects the registration's exact path in the executing
leaf's namespace, independent of its parent. Missing entries, empty selected maps,
same-namespace execution and selector-free registrations return an empty map.
Present malformed path nodes fail validation. `executorConfig()` remains the
required owner map; Framework never merges the maps. Both are captured for
retained handoffs. Consumer-only publication preserves the owner generation ID.
See [configuration selection](../skill-authoring/executor-skills.md).

### Cooperative lifecycle

`boolean isCancelled()` reads the captured mission's or an ancestor's live
Framework cancellation state. `Optional<Duration> remainingTime()` reads the
minimum remaining original execution budget across the mission, ancestors and
Framework shutdown. Empty means no applicable deadline; expiry returns zero,
never negative. Cancellation cleanup grace is excluded. Executor entry and retry
checks do not reset the budget. Reads remain tied to this invocation from another
thread and never clear the accessing thread's interrupt flag.

Executor code SHOULD check cancellation, `Thread.currentThread().isInterrupted()`
and remaining time before new work/retries and during retry waits. Preserve
interruption and cap total I/O time by the remaining budget. These are observations,
not cancellation controls: physical I/O may outlive logical cancellation, and
remote work/billing cancellation is not guaranteed. Existing late-write fencing
and generation/resource lifetime remain in force. Normal completion alone does
not fabricate cancellation.

### Bounded executor diagnostics

`ExecutorDiagnostics diagnostics()` supplies `info`, `warn` and `error`, each with
`(String message)` and `(String message, Object data)` overloads returning void.
Applications do not register implementations. Severity never controls result or retry.

The data contract accepts null, String, Boolean, exact Byte/Short/Integer/
Long, finite Float/Double, BigInteger and BigDecimal; exact HashMap/LinkedHashMap
and JDK factory maps with String keys; exact ArrayList and JDK factory lists;
reference arrays and primitive boolean/byte/short/int/long/float/double arrays.
Custom subclasses/collections/Number values, characters/char arrays, DTOs,
adapters and implicit string conversion are unsupported. Cycles are rejected
within capture budgets. `Object` does not authorize arbitrary serialization.
Business input/configuration retain their existing, separate leaf semantics.
The recording contract contains ordinary failures after diagnostic method entry,
including fallback reporting; caller expression evaluation and JVM-wide failures
are outside it. Existing automatic observation retains its own semantics. The
methods preserve successful results and original executor exceptions.

```java
invocation.diagnostics().info("Sending request", Map.of("provider", "typesafe"));
invocation.diagnostics().warn("Provider returned a warning", responseJsonData);
```

Values are snapshotted during the call; mutation after return cannot alter retained
content. Concurrent mutation of supplied containers is unsupported; ordinary traversal
failures are contained. Concurrent handle calls serialize capture/append and use
canonical trace sequence order. Calls after executor return/failure or lifecycle
cutoff are ignored before payload inspection. A call admitted before normal closure
finishes first; lifecycle cutoff can suppress its append. There is no additional
diagnostic frame or sequence.

| Resource | Fixed limit |
| --- | ---: |
| UTF-8 message | 8 KiB |
| JSON data / developer envelope | 32 KiB / 48 KiB |
| Nesting / visited values and object keys | 32 / 4,096 |
| BigInteger/unscaled BigDecimal bits / absolute decimal scale | 4,096 / 4,096 |
| Attempts / developer envelope bytes per invocation | 128 / 256 KiB |
| Ordinary notices / separately reserved invocation-limit notice | 4 / 1 |
| Bytes per notice / fallback warning attempts | 2 KiB / 4 |

Attempts include rejected captures; attempted bytes remain charged when appending
fails. Event/aggregate exhaustion attempts the reserved notice, then suppresses later
calls. Oversized messages retain a Unicode-boundary prefix with an explicit state,
without an invented suffix. Data must fit completely: rejected JSON is unavailable,
never a repaired partial object. No sensitivity classification or masking is performed.

A captured call becomes one `EXECUTOR_DIAGNOSTIC_RECORDED` record in the existing
execution frame, with Framework timestamp and sequence. Its ordinary `data` content
contains `severity` (INFO/WARN/ERROR), optional `message`, `messageState`
(COMPLETE/TRUNCATED/UNAVAILABLE), `dataState` (ABSENT/COMPLETE/UNAVAILABLE/CAPTURE_FAILED),
optional `data` only when COMPLETE, and `reason` for incomplete capture. The message-only
overload yields ABSENT; explicit null yields COMPLETE with data:null. Severity does
not affect result, status, accounting or retries.

`EXECUTOR_DIAGNOSTIC_SYSTEM_NOTICE_RECORDED` is separate, has no severity, and carries
`reason`, a fixed message and optional bounded `originalMessage` with its state.
Reasons distinguish unsupported values, cycles, message/data/depth/traversal/number
limits, capture/recording failures and invocation event/byte exhaustion. Notices and
standard Java warnings are bounded and best effort. They never revisit rejected data;
absence proves no failure condition, and complete notices cannot restore discarded data.
Arbitrary DTO serialization, operation handles and nested spans are unsupported.

Evidence: `BoundedExecutorDiagnosticCaptureTest`, `DefaultExecutorDiagnosticsTest`,
`ExecutorDiagnosticsIntegrationTest`, `ExecutorInvocationLifecycleIntegrationTest`
and the mixed `java-root-success` producer fixture.

## Runnable example and resource ownership

For a complete application-owned HTTP executor and SQL-shaped example, run the
executor quickstart (`docs/quickstart-executors.md` in the matching framework checkout). All three configuration
maps remain general application data. For generation-keyed application resources,
see [resource ownership and retirement](skill-reload.md#executor-owned-application-resources).
`ExecutorApplicationIntegrationTest` verifies HTTP root/standard-child execution,
real `ref://` Resource resolution and invocation-only domain checks.

## Designated Java failures

`RecoverableSkillException extends SkillException` has these constructors.

```java
RecoverableSkillException(String message);
RecoverableSkillException(String message, Throwable cause);
RecoverableSkillException(String message, Throwable cause,
                          SkillFailureDiagnosis diagnosis, String sessionId);
```

Messages MUST be non-null and nonblank. Valid messages, including surrounding whitespace, remain unchanged. An optional cause supplies diagnostics and never substitutes its message as feedback. The shared policy recognizes this subtype through transparent reflection/proxy (`InvocationTargetException`, `UndeclaredThrowableException`), worker-future (`ExecutionException`), and Spring AI callback (`ToolExecutionException`) wrappers. An ordinary application wrapper around it is a distinct terminal failure; classification never searches arbitrary causes.

Direct and admitted failures use per-invocation public snapshots with the current
root ID in `getSessionId()`. The original exception is retained as cause, and
designated subtype and exact message remain available. Read the
[failure contract](observation-and-errors.md#caller-session-identity) for
pre-session null identity and Spring access-denied handling.

| Invocation route | Designated recoverable failure | Other failure |
| --- | --- | --- |
| Direct `SkillTemplate.invoke()` | Throws through the existing facade boundary, preserving message and cause | Throws through the existing facade boundary |
| Standard tool calling | Records failure, then sends failed-call feedback permitting model correction | Terminates; no failure feedback |
| Explicit step planning | Terminates; no correction loop | Terminates |

Standard feedback uses the original tool-call ID/name and a JSON body with `status: "failed"`, `correctionPermitted: true`, and the exact application `message`. It is never a successful skill result, success credit, or a value for successful-result bindings. The model may choose normal continuation, but the exception does not replay work automatically. Failed calls and subsequent model/tool work consume the existing budgets with no reset or refund; the parent timeout continues. Authorization, quotas, timeout, cancellation and shutdown remain terminal controls. See [facade errors](observation-and-errors.md) for supported caller handling.

For `PlannerInabilityException`, standard feedback adds `kind: "planner_inability"`.
`correctionPermitted` allows the caller to take an action within its existing
authority that addresses the obstacle. Work may already have completed, and
repeating the same request does not address the reported obstacle.
Explicit-step callers propagate the failure without a post-execution correction
turn, including when a [model declaration](../skill-authoring/mental-model.md#planner-inability)
raised the exception.

Evidence: `ExplicitJavaFailureHandlingIntegrationTest`, `SharedJavaDiscoveryInvocationTest`, `LoomspanSessionTest`, and the lifecycle/usage regression suites.


## Spring invocation and authorization

Loomspan invokes the final Spring-managed bean so advice remains active. Both Java declaration roles MUST be invocable through the bean's actual proxy; prefer public methods and interfaces compatible with the chosen proxy strategy. Discovery includes relevant lazy beans, including executor-only beans. Interface annotations, canonical generic bridges and equivalent interface contracts share one discovery pass. Incompatible interface contracts fail even when the implementation is annotated. A method cannot acquire both roles across implementation/interface declarations. Uninvocable declarations fail startup instead of silently disappearing.

Supported visibility policies are JSR-250 `@RolesAllowed`, `@PermitAll`, and `@DenyAll`, resolved using Spring's class/method/interface rules. Applications declaring these policies MUST enable `@EnableMethodSecurity(jsr250Enabled = true)` and provide actual applicable method-security advice. Read [authorization](../skill-authoring/authorization.md) for role prefixes, hierarchy, startup checks, and caller authentication isolation.

An annotation-only callable uses its captured Java policy. An executor YAML leaf requires its YAML policy AND the captured executor's Java policy, with role alternatives inside each constituent. Validation, handoff entry checks and planner discovery evaluate that metadata without invoking business code or argument-dependent advice. Actual root/child execution rechecks authorization and invokes the proxy with actual business arguments; `@PreAuthorize` and other applicable advice may therefore deny a candidate that passed validation. Both forms install the captured caller on the mission worker and restore the exact prior security context after success, advice denial and business failure. Catalog metadata remains unfiltered. See [composed declaration boundaries](../skill-authoring/authorization.md#compose-executor-declaration-boundaries).

Do not import registries, descriptors, invokers, or discovery components from `ai.loomspan.internal`. Loomspan exposes no supported Java SPI; annotation-based registration creates no SPI or bean replacement contract.

## Source anchors

- `SkillMethod`, `SkillParam`, `SkillExecutor`, `SkillExecutorInvocation` and `RecoverableSkillException` define the supported declarations and values; `SkillExecutorTest` protects the annotation/private-construction/copy contracts.
- `SharedJavaDiscoveryInvocationTest` covers shared result conversion, actual reflection/JDK/CGLIB wrappers, mixed-role identity indexes, lazy executor discovery, unsafe dispatch and real method security.
- `SkillMethodBeanPostProcessor` and its tests define shared canonical discovery and callable reflected inputs; `JavaSkillInvoker` owns final managed-proxy invocation and conversion for both roles.
- `SkillGenerationManager#prepare` finishes all declaration sources and validates child references before a complete immutable generation can activate.
- `SupportedSurfaceIntegrationTest` exercises the supported facade and application-owned methods.
- `SharedDeclarativeAuthorizationIntegrationTest` covers real JDK/CGLIB argument-dependent advice through root/child mission dispatch, shared pre-check/filter rules, rechecks, caller capture and exact worker-context restoration.
- `MissionWorkExecutor` is the shared work/cutoff owner; `JavaSkillMissionCutoffTest` protects timeout, caller interruption, and noncooperative late returns.
- `ExecutorDependencyResolutionTest` covers reference roles, exact configuration paths, retained generation binding, and reachable-only capture; `ExecutorGenerationExecutionIntegrationTest` covers the real executor invocation route. `ExecutorGenerationExecutionTest` and `DefaultRegisteredSkillCatalogTest` cover retained YAML/source labels, resolved executor identity, and Java implementation diagnostics.

Private, final, and static methods of either Java role on a CGLIB class proxy fail startup because they cannot dispatch safely through the proxy's target and advice. Plain unproxied bean methods retain reflected invocation. `JavaSkillIntegrationTest` covers the stateful class-proxy regression.

## Namespace publication boundary

Complete publications require namespace, supplied documents and ExecutionConfiguration.
Startup namespaces are Private; foreign outgoing references require a Public target.
Fixed Java methods remain assigned to their original namespace across replacement
and explicit recreation; withdrawal preserves beans and retained work. There is no
activation API or configuration inheritance. See [publication](../java-api/skill-reload.md)
for complete signatures, sequencing and retirement. Fresh callable admission captures
reachable namespace generations; retained execution uses that association across
replacement, removal and recreation. Each dispatch enforces the source's declared
children and captured target visibility. Executor dependencies retain their configuration-owner generation without adding callable children or traversing unrelated skills. The invocation uses only that captured registration, configuration subtree and generation ID.

Evidence: `SkillReloaderTest`, `SkillDependencyValidatorTest`, `NamespaceStartupIntegrationTest`, `SkillReachableAdmissionTest`, and `NamespaceExecutionAuthorityIntegrationTest`.

## Framework-accounted usage

Framework-accounted usage covers native Framework model calls. Executor-managed
requests/retries do not reserve the native provider-attempt budget, and authored
usage-shaped diagnostic JSON does not contribute to these totals. Zero means zero
Framework-accounted usage, not measured zero executor usage. Preserve native usage
precision: a missing report can produce a heuristic estimate when text is available;
unavailable evidence remains unavailable. These totals are not total application
request counts or billing totals.

`ExecutorAccountingIntegrationTest` exercises an exact native-attempt quota around
application HTTP failure/retry, executor-only execution, missing native reported
usage and HTTP success followed by local decoding failure.
`ModelUsageExtractorTest` protects the unavailable-usage path.

## Mission-owned binary resources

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

Executor methods obtain `SkillResources` from `invocation.resources()`.
Create content with `create(path, contentType, input)` or
`create(path, contentType, output -> { output.write(bytes); })`.
Both forms return `SkillResource` and throw `IOException`. Path and content type
may be null. The caller owns the input stream; the Framework owns the output,
which is usable only during the writer callback.

`resolve(Object)` accepts a complete published session reference, a live
Framework handle from the same session, or an explicitly selected JSON resource
descriptor. See [descriptor shape and metadata precedence](../skill-authoring/executor-skills.md#explicit-resource-descriptors).
Resolving a live metadata view retains its overrides; resolving its reference
string selects original metadata. Direct and nested Java handle results publish
reference identity; forward ordinary descriptor JSON when consumers need the
supplied metadata. Invalid, unknown, foreign and expired
values fail. The service, handles and readers retain the original owning mission
across helper threads and other thread bindings. Access ends when owning work
returns, on mission or ancestor cancellation, framework cutoff or session completion.
Owning work includes Framework result conversion, transformation and validation
after the application method returns. Binding entry and exit do not change this lifetime.
Retrieving the service alone creates no resource storage or cleanup registration.
A later executor in the same live session resolves reference text with fresh
authority. A returned reference or session ID grants no post-execution access.
Persist bytes to application-owned storage during execution when needed later.

`SkillResource` extends Spring `Resource`: independent input streams, length,
nullable filename, content type, checked SHA-256 access and deliberate inherited
byte/string buffering are supported. File, file-path, URI, URL and relative
lookup are unavailable; descriptions contain reference identity only.

Both Java roles return a direct resource or reference string as exact unquoted
text. Nested resources use `@JsonValue` with the application mapper and naming
strategy. With annotations disabled, supply explicit nested reference strings.
An ordinary Spring Resource has no implicit reference result semantics.
Callable methods receive `SkillResources` through invocation-scoped injection.
Only business parameters appear in the generated schema; `SkillResource` remains
business data. References bind to `SkillResource`, Spring `Resource`, `InputStream`
and `byte[]`, including nested records, DTOs, arrays, collections and string-keyed
maps. Handle binding opens no stream and never serializes a handle. Stream and
byte binding consume content. Application property naming, creators and ordinary
conversions apply.

```java
record UploadRequest(String key, SkillResource document) {}
record Part(Map<String, SkillResource> documents) {}
class Batch { public List<Part> parts; }

@SkillMethod(description = "Consume a document")
String consume(SkillResources resources, UploadRequest upload) throws IOException {
    return new String(upload.document().getContentAsByteArray(), StandardCharsets.UTF_8);
}
```

Object input admission preserves nested Spring `Resource` leaves through records,
DTOs, maps, lists and arrays. Validation and pending or released handoffs do not
read their content. Keep host bytes stable and available until execution finishes;
Loomspan does not delete the originals. `BinaryResourceAdmissionIntegrationTest`
verifies Object and Map entry points and deferred execution.

Repeatable host resources requested as `SkillResource` register lazily during
authorized execution without reading content or copying bytes. Keep the host bytes
stable and available. `InputStreamResource` subclasses and resources reporting
`isOpen()` reject with the input path; use `FileSystemResource` or `ByteArrayResource`.
Ordinary direct resource/stream consumption retains its ownership rules.
Each selected Java resource occurrence resolves once during target-aware binding,
including nested leaves. Schema validation runs first. A later unavailable
reference may fail after an earlier stream opens; binding closes that stream and
skips the method. `CallableResourceIntegrationTest#directAndChildJavaCallsResolveEachResourceLeafOnce`
and `JavaResourceBindingTest#laterUnavailableReferenceClosesEarlierStreamAndSkipsMethod`
cover these boundaries. Descriptor objects bind at generated marked resource leaves
using the same target-aware binding and cleanup.
Framework-opened readers close on binding failure, return and exceptions, and are
fenced on cancellation. Injected services and handles expire with their owning mission.
A later consumer in the same live session resolves reference text with fresh authority.

Creation publishes only after successful destination close and verification. The original
mission's final eligibility decision under the session registry determines the outcome:
expiry before that decision prevents publication; expiry afterward does not undo it.
Published paths, bytes and slots remain owned until session completion. Producer
cancellation and closing readers do not release them. Completion fences admission
immediately and requests asynchronous reclamation; blocked physical I/O can delay
reclamation indefinitely, and failed deletion retains measured engine capacity.

For untransformed generic executor inputs, whole references resolve recursively
through maps, lists and arrays, keeping `$resource` objects opaque. Explicit schemas retain declared selection rules.

Evidence: `JavaResourceBindingTest`, `CallableResourceIntegrationTest`,
`InvocationSkillResourcesTest`, `ExecutorResourceIntegrationTest`,
`SharedJavaDiscoveryInvocationTest` and `LoomspanPublicSurfaceArchitectureTest`.

Resource input contracts use boolean `x-loomspan-resource` on string leaves.
True accepts a complete bare session reference or a closed resource descriptor for JSON inputs; false and unmarked
explicit fields keep literal text. Direct Java binary values retain typed binding.
Executor input JSLT receives verified reference strings, original descriptor JSON and registered marked host
references without content reads, then delivers its object unchanged. Resolve a
selected transformed value with `invocation.resources().resolve(value)`.
See [executor resource preparation](../skill-authoring/executor-skills.md#resource-input-preparation)
for the complete receiving schema and transform example.

Binary Java input binding accepts the same closed descriptors at top-level parameters and nested DTO, array, list and typed-map leaves. SkillResource and Spring Resource retain effective metadata. InputStream and byte[] expose original content. To preserve overrides on forwarding, reconstruct ordinary JSON with `$resource: handle.reference()`, `filename: handle.getFilename()` and `contentType: handle.contentType()`; publishing a handle or reference alone retains registered metadata.

When reconstructing metadata for forwarding, use an ordinary map (it permits null metadata):

```java
Map<String, Object> descriptor = new LinkedHashMap<>();
descriptor.put("$resource", handle.reference());
descriptor.put("filename", handle.getFilename());
descriptor.put("contentType", handle.contentType());
return Map.of("document", descriptor);
```
