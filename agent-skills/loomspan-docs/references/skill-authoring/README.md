---
audience: loomspan-skill-builder
status: development
applies_to: bundled-loomspan-revision
coverage: initial
---

# Loomspan Skill Authoring Knowledge Base

## Purpose

This directory is the AI-first knowledge base for an LLM that collaborates with a developer to design, build, review, and diagnose Loomspan skill trees.

Loomspan is under active development. These documents describe the Loomspan revision with which this skill package was published. When working from a source checkout, use the skill package from that same checkout. For a released Maven starter dependency at version `X`, install the complete `agent-skills/loomspan-docs` folder from Framework tag `vX`. The guide is deliberately incomplete: a missing topic must not be treated as either unsupported or fully understood.

The consumer is an application developer and their AI assistant, including when this package is installed outside the framework repository. Framework contribution and release engineering are separate workflows.

## Authority and Verification

Use the following evidence order:

1. **This knowledge base** explains intended authoring semantics, design judgment, and recommended patterns.
2. **Focused tests** demonstrate behavior the repository deliberately protects.
3. **Valid and invalid fixtures** demonstrate accepted and rejected manifest shapes.
4. **Application examples**, when available for the matching framework version, demonstrate composition in representative applications.
5. **Production source** resolves exact runtime behavior and edge cases.

The executable framework remains authoritative for what the corresponding revision accepts and does. If this guide conflicts with matching tests or production code, do not silently choose one. Report the conflict, identify whether it affects authoring advice, and treat it as documentation drift or a possible framework defect.

Read [source-verification.md](source-verification.md) before performing a source-level investigation.

## How to Route an Authoring Task

| Developer need | Read first | Then read |
| --- | --- | --- |
| Understand Loomspan skill trees | [mental-model.md](mental-model.md) | Relevant topic documents below |
| Design or review a new tree | [checklists/evaluate-a-skill-design.md](checklists/evaluate-a-skill-design.md) | [mental-model.md](mental-model.md) |
| Bind parent inputs/results or determine automatic assigned dispatch | [input-bindings.md](input-bindings.md) | [planning-concurrency.md](planning-concurrency.md); [output-contracts.md](output-contracts.md) for forwarding |
| Author schema syntax, nullability, assertions, formats or annotations | [standard-schemas.md](standard-schemas.md) | [output-contracts.md](output-contracts.md); [input-contracts.md](input-contracts.md) for reflected Java limits |
| Design input contracts or diagnose model handoff quality | [input-contract-design.md](input-contract-design.md) | [input-contracts.md](input-contracts.md) for Java reflection; [executor-skills.md](executor-skills.md) for executor manifests |
| Design or diagnose reflected Java skill inputs | [input-contracts.md](input-contracts.md) | [mental-model.md](mental-model.md) for declaration ownership |
| Choose synthesis, full/mixed assembly or designated-child forwarding; design or diagnose output contracts | [output-contracts.md](output-contracts.md) | [evidence-contracts.md](evidence-contracts.md) for supportability |
| Declare an annotation-only Java skill or reference-only executor; inspect Java results/failures | [Java skills](../java-api/java-skills.md) | [input-contracts.md](input-contracts.md) |
| Declare an executor leaf, transform its input or result with JSLT, validate its published object, or supply executor configuration | [executor-skills.md](executor-skills.md) | [Parent bindings](input-bindings.md); [output contracts](output-contracts.md); [Java declarations](../java-api/java-skills.md); [publication](../java-api/skill-reload.md) |
| Use Choice, Noul, or Score through the external TypeSafe executor pack | [typesafe-skills.md](typesafe-skills.md) | [input-bindings.md](input-bindings.md); [output-contracts.md](output-contracts.md) for parent composition |
| Configure Java/YAML roles or diagnose authorization | [authorization.md](authorization.md) | [mental-model.md](mental-model.md) for local visibility |
| Add evidence-backed output claims | [evidence-contracts.md](evidence-contracts.md) | [mental-model.md](mental-model.md) |
| Declare or diagnose generated-plan task counts | [planning-task-constraints.md](planning-task-constraints.md) | [evidence-contracts.md](evidence-contracts.md) when output supportability is also required |
| Diagnose missing planner facts or citations | [complete task evidence](planning-concurrency.md#complete-task-evidence) | [evidence-contracts.md](evidence-contracts.md) for name-only supportability |
| Configure planning concurrency or diagnose task grouping/dependencies | [planning-concurrency.md](planning-concurrency.md) | [planning-task-constraints.md](planning-task-constraints.md) when child task counts are also constrained |
| Understand unsuccessful planner completion or failed parallel work | [planner inability](mental-model.md#planner-inability) | [step actions and joins](planning-concurrency.md#execution-behavior) or [Java caller handling](../java-api/observation-and-errors.md#error-taxonomy) |
| Select a model or configure its connection | [model-selection-and-connections.md](model-selection-and-connections.md) | [mental-model.md](mental-model.md) |
| Correlate the caller with completed events and diagnose a contract failure | [Observation and errors](../java-api/observation-and-errors.md) | [Invocation](../java-api/invocation.md) |
| Validate a complete draft YAML skill set before staging | [validation-workflow.md](validation-workflow.md) | [Java skill reload API](../java-api/skill-reload.md) for application integration |
| Configure execution budgets or diagnose shutdown | [execution-limits.md](execution-limits.md) | [invocation](../java-api/invocation.md) for pending admissions |
| Resolve ambiguity or an edge case | [source-verification.md](source-verification.md) | The topic's implementation anchors |

Do not load every document by default. Start with the routing entry most relevant to the developer's goal and expand only when the task crosses another documented concern.

See [standard schemas](standard-schemas.md#applicability-and-current-integration-boundary) for the canonical schema boundary. Deterministic native protocol tests exercise local HTTP fixtures; hosted provider enforcement and accuracy remain separate.

Run the complete executor quickstart (`docs/quickstart-executors.md` in the matching framework checkout) for local HTTP and SQL-shaped application execution without a provider. For generation-keyed resource cleanup, read [retirement guidance](../java-api/skill-reload.md#executor-owned-application-resources).

## Coverage

| Topic | Coverage | Notes |
| --- | --- | --- |
| Public binary workflows | Source-verified | `BinaryResourceAdmissionIntegrationTest` covers Object/Map validation, unused release, ownership and deferred execution; `BinaryResourceWorkflowIntegrationTest` covers cross-namespace generation, optional analysis and upload; `BinaryResourceModelWorkflowIntegrationTest` captures actual standard/planning requests and child media. `BinaryResourceIsolationIntegrationTest` distinguishes session text from foreign handles; `BinaryResourceLifecycleIntegrationTest` covers both roles at timeout/shutdown cutoff. Local provider requests do not establish hosted portability. |
| Session storage lifetime | Source-verified | `SessionResourceLifecycleTest#finalAuthorizationDeterminesPublicationWinner` and `lateHostFilenameCannotRegisterAfterSessionCompletion` cover publication arbitration and terminal admission; `SessionResourceCapacityTest` covers session-long published capacity and asynchronous terminal recovery. |
| Mission-owned resources | Source-verified | `SessionResourceLifecycleTest` covers original-buffer admission and bulk transfer expiry; `SessionHostResourceTest` covers late EOF and authorized digest reuse. `ModelResourcePreparationIntegrationTest` reads actual request media under both engines. `StandardSchemaCompilerTest` and `SkillInputValidatorTest` cover authored/generated resource metadata and strict reference syntax; `ExecutorInputTransformIntegrationTest` covers detached host preparation and exact transformed string handoff; `CallableResourceIntegrationTest` covers paired public Java roles and bare/structured returns. `InvocationSkillResourcesTest`, `ExecutorResourceIntegrationTest` and `SharedJavaDiscoveryInvocationTest` cover executor creation/resolution and shared Java result conversion. `MissionLifecycleTest` and `SessionResourceLifecycleTest` cover original mission ownership, owning return and nested binding lifetime. `JavaResourceBindingTest` and `CallableResourceIntegrationTest` cover callable service injection, typed nested live leaves and public composition. |
| Skill-tree mental model | Initial, source-verified | Shared Java/YAML identity, immutable reachable snapshots, complete publication, temporary validation, root capture, local visibility, lifecycle, and nesting |
| Shared skill identity | Declaration, startup-path and authored-reference source-verified | Exact portable component grammar, pair length, startup/supplied owners, Java verbatim names and independent callable/executor uniqueness are covered by `SkillIdentityTest`, `SkillMethodBeanPostProcessorTest` and `PortableDeclarationIdentityIntegrationTest`. `NamespaceIdentityFoundationTest`, `SkillDependencyValidatorTest` and `ExecutorDependencyResolutionTest` cover all authored fields, exact owner lookup, independent indexes, access checks and source fidelity. `EvidenceExpressionParserTest` covers qualified operator names. `StartupSkillPathTest` covers lowercase relative spelling for filesystem, exploded classpath and packaged JAR definitions, literal scope and exact supplied labels/bytes. [Identity rules](mental-model.md#canonical-namespace-identity) define these contracts. |
| Evidence contracts | Canonical declarations, exact claims and runtime integration | `x-loomspan-evidence` shape/placement and original text are compiler-validated; real ordinary evidence/schema/linter repair and no-tool serialization across three adapters are covered by `OrdinaryFinalOutputRepairIntegrationTest`; Boolean grammar, namespace references, exact claim names and null/presence semantics are covered by evidence catalog, contract and coverage tests |
| Source verification | Initial | How an LLM should use guide, tests, fixtures, samples, and production code together |
| Skill-design review | Initial | Cross-cutting questions; not a manifest validator |
| Declared child input bindings | Canonical projection/assembly, prompt guidance and focused executor dispatch | Exact object pointers/names, canonical receiving/projected contracts with generated false ownership reservations, requiredness, strict whole-value transfer, source snapshots and conservative dispatch proof have focused tests. `StepPromptBuilderTest` covers generated guidance; `DeclaredChildInputBindingsIntegrationTest#completeAuthoringExampleLoadsAsOneValidatedGeneration` loads the published example, and `DeclaredChildInputBindingsIntegrationTest` covers public direct/parent-bound executor invocation and pre-dispatch input rejection. Other producer/consumer and isolation matrices require separate verification. No expressions or aggregation; focused checks do not establish uniform provider fidelity or live accuracy |
| Input-contract design | Design guidance | Required data, nested open/closed boundaries, model guidance, source fidelity limits and caller compatibility; not a complete schema-language reference |
| Executor YAML/configuration | Source-verified | See [executor skills](executor-skills.md) for configuration, transforms, validation, and usage accounting. |
| TypeSafe executor pack | Generic Framework boundary; pack-owned provider contract | [TypeSafe pack reference](typesafe-skills.md) provides the native input, optional JSLT input and output transforms, independent owner endpoint/consumer key selection, leaf retries 1–3/default 3, captured namespace settings, complete `/answers/...` results when the output transform is omitted and invocation-time validation, metadata, numeric, accounting and cooperative cancellation limitations. Framework executor/binding tests protect generic behavior; provider and installed-JAR consumer tests belong to the matching Decisions pack. |
| Java declarations, results and failures | Source-verified | [Java API topic](../java-api/java-skills.md) owns shared callable/executor discovery, proxy/security requirements, exact string/null/JSON results, Framework-created v1 handoff with copied business containers and live lifecycle reads and designated exceptions; `SkillExecutorTest`, `SharedJavaDiscoveryInvocationTest` and `SupportedSurfaceIntegrationTest`. Captured YAML executor execution and secured retained handoff are covered by `ExecutorGenerationExecutionIntegrationTest`; actual argument advice and worker restoration for both Java forms by `SharedDeclarativeAuthorizationIntegrationTest`; designated standard feedback, direct/step termination and exact messages are covered by `ExplicitJavaFailureHandlingIntegrationTest`; no automatic replay or step correction loop. Public root result text/session identity and immutable failure snapshots are covered by `ApplicationApiValueTest`, `DefaultSkillTemplateTest`, `SupportedSurfaceIntegrationTest` and `ExecutorOutputSchemaIntegrationTest`. |
| Standard schema declarations | Declaration, local input-admission, binding and ordinary-output coverage | [standard-schemas.md](standard-schemas.md) defines supported Draft 2020-12 vocabulary, role restrictions, asserted formats, annotations, exact names/numbers, diagnostics and ingestion controls; local runtime admission and ordinary argument parsing are covered by `SkillInputValidatorTest` and `OrdinaryToolArgumentsTest`; binding projection/composition and compatibility tests cover canonical ownership, standard openness, exact names/numeric enum equality and local assertions; direct/forwarded catalog integration is covered by SkillDependencyValidatorTest |
| Input contracts | Canonical declaration/local admission, binding and focused public executor dispatch | Reflected Java `Object`, generic and typed maps, DTOs, arrays, requiredness, exact receiving/projected contracts and scoped prompt guidance. `JavaInputDeclarationTest` and generator/BPP tests cover names/generics, declaration restrictions, runtime metadata, direct binding and Resource identity; validator/ingress/traversal tests cover local runtime handles, exact JSON values and reference selection. `ExecutorApplicationIntegrationTest` adds public root validation and standard-tool child reference-to-Resource execution. Those focused paths do not certify every reflected callback/manager shape or provider serialization. Explicit root identity components, local catalog lookup and metadata reuse are covered by ApplicationApiValueTest, DefaultSkillCatalogTest and PortableDeclarationIdentityIntegrationTest. Pre-session input rejection has null caller session identity, covered by `DefaultSkillTemplateTest` and `SupportedSurfaceIntegrationTest`. |
| Output contracts | Canonical ordinary/executor output, binding, forwarding and metadata integration | Shared standard declarations, strict lossless ordinary acceptance, native initial/correction/continuation loopback requests, completed tool replay/latest raw candidate, tool-free ordinary schema/linter/evidence repair with pre-dispatch rejection, evidenced Anthropic omissions, rich response preservation and local bound/model/final validation. `OrdinaryFinalOutputRepairLifecycleTest` adds real-session nested/concurrent isolation, accounting/quotas, cancellation and fixed-source raw composition; exact names/numeric enum overlap, omitted/true/false root/nested openness, whole-subtree ownership, exact full/mixed assembly and snapshots have focused binding tests. Required-work/source isolation, correction, strict `output_from`, projected provider requests and structural metadata/fresh admission have connected integration checks |
| Prompts | Focused, source-verified | Recursive output-contract guidance and [planning objective fidelity and assigned-action boundaries](planning-concurrency.md#execution-behavior) are covered; general private prompt composition still needs a dedicated topic |
| Planning and nested planning | Actual-source planner/engine and five-route native loopback coverage; full application incomplete | Exact colon-qualified plan/worker assignments and opaque per-request native dispatch are covered by `StepActionSelectionTest`, `RequestBoundToolCallingManagerTest` and `NamespaceExecutionAuthorityIntegrationTest`. Dedicated native JSON-only initial plan contract and one total candidate correction; exact model decimals/bounds and null-root/omission/nested-null controls. Task counts, concurrency applicability, exact grouping, ordered units, direct-result dependency guidance despite ordering barriers, coordinator assignment, automatic contribution-free dispatch with unchanged step/admission limits, exact worker correction, synthesis/forwarding/full-assembly/mixed-assembly completion and step costs, unconditional output-producer uniqueness without artificial dependencies, enabled-group fork/join, serialized opt-out, task-ordered folding, mission-wide cutoff cleanup, hierarchical late-write fencing, diagnostic isolation, complete task-keyed prior-unit/final results, nested returned-only boundaries, declared child input bindings alongside explicit unbound arguments, and reference limitations are covered |
| Capability visibility and RBAC | Focused, source-verified | JSR-250 class/method/interface policies, required enforcement, role prefix/hierarchy parity, local allowlists, captured foreign visibility, entry RBAC without eager child checks, scoped caller authentication, YAML AND captured executor policy (`SkillRoleEvaluatorTest`, `ExecutorDependencyResolutionTest`), metadata-only checks and actual dispatch rechecks (`SharedDeclarativeAuthorizationIntegrationTest`); expression advice remains invocation-only |
| Attachments and virtual files | Explicit descriptors, strict reference identity, storage capacity and local materialization | [Standard schemas](standard-schemas.md) covers single decoding, session registration, read-only streams, attachment inputs and journal projection, with focused VFS and materializer tests. `SessionResourceCapacityTest` covers streaming reservations, shared active balances, cleanup accounting and overflow; binding/wiring tests cover host authority. `SessionResourceLifecycleTest` covers invocation expiry, producer/consumer sharing, cancellation fencing, operation-aware discard and one-pass terminal cleanup with retained failed-deletion charges. `SessionHostResourceTest` covers internal noncopying UUID registration, lazy metadata, repeatability policy and host ownership. Model reference-only forwarding uses stable prepared references for planning and child bindings; boolean attachment selection delivers media only to the requesting skill (`ModelResourcePreparationIntegrationTest`). Managed MIME parameters and independent media limits are covered by `DefaultMissionInputMaterializerTest`. Public `SkillResources` supplies creation/resolution; callable `SkillResource` binding wraps repeatable host resources. `JavaResourceBindingTest` and `CallableResourceIntegrationTest` cover these receiving routes, single Java binding resolution and partial-failure cleanup. `InvocationSkillResourcesTest` covers explicit descriptor shape, metadata precedence, independent views and no-read resolution; `InputReferenceTraversalTest` and `ExecutorResourceIntegrationTest` cover opaque generic JSON and JSLT publication/explicit consumption. [Descriptor guidance](executor-skills.md#explicit-resource-descriptors) covers dual-form marked input admission and consumer-controlled media selection. |
| Candidate variables | Source-verified startup and preparation | `PreparedCandidateVariablesTest` covers all overloads, exact map accounting, staged unknowns, terminal strings, typed constraints and fresh captures. `ExecutorGenerationExecutionIntegrationTest` consumes the shared worked fixture through real invocation and retains foreign owner/consumer/leaf values across rotation. `StartupVariableResolutionIntegrationTest` covers effective profiles/imports and higher sources, shared startup lookup, terminal strings, marker keys, typed settings, multiline Vertex JSON and captured configured leaves. Captured leaf/owner IDs, identical-settings publication and retained retirement correlation: `ExecutorGenerationExecutionIntegrationTest#leafConsumerConfigurationIsCapturedIndependentlyAcrossParentsAndPublication`; exact metadata: `SkillExecutorTest`. |
| Model selection and connections | Focused, source-verified | Exact request-bound `--` function names and colon-qualified worker assignments are covered by `RequestBoundToolCallingManagerTest`, `SpringAiToolCallbackAdapterTest`, `StepActionSelectionTest` and `NamespaceExecutionAuthorityIntegrationTest`. Effective startup source selection and terminal provider values are covered by `StartupVariableResolutionIntegrationTest`. Explicit status rejection before dispatch/correction with real three-adapter controls (`ProviderResponseStatusIntegrationTest`), once-only usage; Framework model aliases, named connections, thinking levels, exact provider-call budgets/range/defaults and mission/retry distinctions, literal provider settings and exact header validation, candidate-wide Environment and exact-map variable markers including multiline Vertex service-account JSON, strict URI-setting rejection and empty-map reference-free preparation (`ExecutionConfigurationParserTest`, `LoomspanPropertiesTest`, `SkillReloaderTest`, `SpringAiProviderIntegrationTest`, `ConnectionProtocolTest`), generation capture, rotation, configuration diagnostics, shared Responses configuration for OpenAI/Meta/OpenRouter/Ollama, exact selected Anthropic native effort and Gemini native levels with legacy/cap controls; encrypted-only replay does not establish full provider compatibility |
| Execution limits and quotas | [Focused, source-verified](execution-limits.md) | Startup defaults, complete candidate session settings, entry-scoped shared quotas/depth/trace, current target provider/mission/attachment settings, captured provider-attempt quota and run-start diagnostic comparison |
| Planner inability | [Source-verified](mental-model.md#planner-inability) | Standard control, assigned-task and synthesis actions, bounded correction, queued sibling settlement and terminal-first failure selection, exact failed-call feedback, Java handling, and canonical diagnostics. `StepLoopMissionExecutionEngineTest`, `ExplicitJavaFailureHandlingIntegrationTest`, and `SpringAiChatClientAssemblerIntegrationTest`. |
| Execution observation | Supported Java API | [Completed execution view](../java-api/observation-and-errors.md#completed-execution-view) and failure handling. |
| External Decisions pack | Installed-JAR consumer qualification | See the [TypeSafe executor reference](typesafe-skills.md). |
| Testing skill trees | Focused validation workflow | [validation-workflow.md](validation-workflow.md) covers complete-set checks and candidate namespace/localName/qualifiedName and kind metadata. ApplicationApiValueTest and PortableDeclarationIdentityIntegrationTest verify component reuse through supported root execution; broader runtime tree testing remains undocumented |

## Normative Language

External pack example: the sibling Decisions pack (`../../../../../loomspan-extensions/extensions/decisions/README.md` in the sibling checkout)
owns TypeSafe executor configuration and its installed-JAR support-triage consumer.
Its functional and advanced consumer tests cover Boot discovery, direct/child
execution, result bindings, concurrent publication, cooperative lifecycle and accounting. See the pack's `docs/tested-builds.md` for exact
builds, commands and test-probe boundaries. This qualifies the tested Decisions
combination, not every external pack or live provider quality/availability.

These documents use:

- **MUST / MUST NOT** for behavior required by current framework validation, execution semantics, security, or an explicitly stated authoring invariant.
- **SHOULD / SHOULD NOT** for the recommended Loomspan authoring default.
- **MAY** for an optional supported choice.

Each document should distinguish enforced behavior from design guidance and known limitations. Do not present a recommendation as a runtime requirement.

## LLM-First Authoring Standard

The primary consumer of this knowledge base is an LLM collaborating with a developer, not a person reading the documentation from beginning to end. Optimize for correct retrieval, interpretation, and task execution. Human readability remains useful, but it is not the organizing goal.

- Lead with applicability, author-facing semantics, constraints, and required decisions. Add background only when it changes how the guidance should be applied.
- Preserve progressive disclosure. Keep routing in this README accurate, keep topic documents focused, and link to adjacent topics instead of repeating them.
- Make ordinary guidance self-contained enough for an LLM to act without source inspection. Use source anchors to verify or deepen the guidance, not as a substitute for explaining it.
- Use consistent framework terminology and explicit normative language. Clearly separate enforced behavior, recommended design defaults, optional choices, and known limitations.
- Prefer compact, structured representations such as decision tables, checklists, exact field names, and minimal examples when they reduce ambiguity. Do not add structure that merely restates the same content.
- Omit conversational introductions, rhetorical transitions, motivational prose, repeated summaries, and historical narrative that does not affect the documented revision.
- Keep examples minimal and evidence-backed. State when an example is partial, illustrative, invalid, or omits surrounding configuration.
- State unknowns, incomplete coverage, and conflicts explicitly so an LLM does not turn missing information into a claim.
- Prefer stable repository-relative references and named implementation anchors over volatile line-number citations.
- Optimize for signal and precision, not token reduction alone. Do not remove qualifications, edge cases, or distinctions needed to apply the guidance correctly.

Before accepting a change, verify that an LLM loading only the routed documents can determine:

1. When the guidance applies.
2. What is required, prohibited, recommended, and optional.
3. What evidence supports material behavioral claims.
4. What remains unknown, incomplete, or conflicting.
5. Which document to load next if the task crosses the current topic's boundary.

## Development Rules for This Knowledge Base

- Follow the LLM-first authoring standard above for every new or changed topic.
- Reuse tested fixtures and sample manifests instead of duplicating large examples when practical.
- Add a topic only after its current semantics have been researched and can be stated without speculation.
- Update the routing and coverage tables whenever a topic is added, its task boundary changes, or its confidence changes.

At the first production release, the repository tag should version this knowledge base with the corresponding source and tests.

Publication coverage: complete namespace management, captured metadata preparation, Private startup and removal/recreation are implemented and covered by `SkillReloaderTest`, `SkillDependencyValidatorTest` and `NamespaceStartupIntegrationTest`. Reachable snapshot/admission and temporary validation are covered by `SkillAdmissionSnapshotTest`, `SkillAdmissionContractsTest`, and `SkillReachableAdmissionTest`. Captured runtime authority/settings and canonical model selections are covered by `NamespaceAccessGuardTest`, `NamespaceSettingsTest`, and `NamespaceExecutionAuthorityIntegrationTest`. Current installed namespace labels, empty inventory and restart installation are covered by `NamespacePublicationObservationIntegrationTest`; immutable candidate/active labels and variable source modes by `SkillReloaderTest`. Captured namespace observation metadata are verified through NamespaceObservationIntegrationTest; runtime inspection retains its existing authorization and retention.

Failure diagnostics coverage: `ExplicitJavaFailureHandlingIntegrationTest` covers both Java roles through direct, actual standard-tool, and explicit-step execution. `LoomspanSessionTest` and current Java/Go diagnostic fixtures cover classification, exact exception text, transparent identity and application-wrapper cause linkage.

Boolean model attachment selection, reference-only forwarding and executor prohibition route to [standard schemas](standard-schemas.md), [input contracts](input-contracts.md), [executor skills](executor-skills.md) and [input bindings](input-bindings.md). Focused materializer and engine tests cover local delivery; hosted provider format support remains provider-specific.
