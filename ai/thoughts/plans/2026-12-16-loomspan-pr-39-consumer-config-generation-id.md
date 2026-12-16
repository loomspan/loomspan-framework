# Captured consumer configuration generation identity

## Overview and current behavior

Expose `String consumerConfigGenerationId()` on the Framework-created v1 invocation. It identifies the captured generation owning the executing YAML leaf, independently of its parent, executor owner, selected configuration path, or map contents. The existing owner accessor and all selection and retirement behavior remain unchanged.

`ExecutionCoordinator.java:103-108` already selects the target generation from the admission snapshot using the capability namespace. Its invocation construction at `:191` has the same retained snapshot and YAML definition available. `SkillAdmissionSnapshot` and `SkillGenerationManager` already retain every selected generation; no new retention state is needed. `SkillExecutorInvocation.java:30-47` validates metadata and `ExecutorInvocations.java:20-42` bridges its private constructor through an exact method handle. The integration fixture at `ExecutorGenerationExecutionIntegrationTest.java:292-369` already executes support -> billing -> infra and rotates consumer settings.

## Scope and design

At invocation construction, obtain the ID with `parentBinding.snapshot().generation(definition.identity().namespace()).id()`. Pass it through the updated internal constructor bridge into a final invocation field. Reject null and blank values; preserve valid text exactly. Do not read the active registry, use the root entry ID, infer identity from maps, or add a duplicate ID field to `ExecutorBinding`.

The Framework owns this captured fact; an extension cannot recover it reliably from settings or a current publication. Reuse the existing immutable snapshot rather than introducing a new identity or lifecycle. The API adds one observation without changing input trust, map immutability, or admission authority. Making no change leaves extensions unable to distinguish identical-settings consumer generations; carrying another binding field would duplicate existing snapshot state without a separate responsibility.

Out of scope: PostgreSQL, Cloud, pool implementation, extension source changes, diagnostics/protocol additions, lifecycle redesign, compatibility shims, and migration guidance. No unrelated dead or duplicated code removal was identified as necessary.

## Contract and Compatibility Impact

| Surface | Evidence and impact | Decision |
| --- | --- | --- |
| Application API | Exact v1 invocation is allowlisted by `LoomspanPublicSurfaceArchitectureTest`; retirement callbacks are supported existing API | Add only the String accessor. Preserve final/private construction and existing accessors; directly update affected tests |
| Supported SPI | None; annotations register application methods | Add none |
| Configuration and manifest contracts | Consumer selection is leaf-relative in `SkillDependencyValidator.java:200-241` | Preserve syntax, empty-map behavior and independent selection |
| Persisted or serialized contracts | No durable format involved | IDs remain process-local; add no portable identity guarantee |
| Ephemeral diagnostic formats | Existing mission-frame owner metadata | No format change; preserve content fidelity and existing journal exception |
| Internal or accidentally exposed implementation | Private constructor, method handle bridge, coordinator and test construction | Update atomically; no obsolete overloads |

Public-surface delta: one `String` accessor on an already supported final class; no new type, constructor, internal signature leak, Spring contract or extension point. The ticket explicitly waives compatibility preservation for affected signatures. **No shim.** Existing internal construction call sites must all be updated, including `ApplicationApiValueTest`, `SkillExecutorTest`, `VersionedExecutorInvocationTest`, `FrameworkExecutionLifecycleTest`, `JavaInputDeclarationTest`, `SharedJavaDiscoveryInvocationTest`, `ExecutorDependencyResolutionTest`, and `SkillReloaderTest`. Java-to-Go boundary coordination: **not required**, because no consumed REST/SSE/NDJSON boundary changes. Pipeline notes alignment: the ticket's explicit development/compatibility section authorizes direct updates and forbids obsolete signatures and migration notes.

## Phase 1: API and captured propagation

1. Update `src/main/java/ai/loomspan/api/extensions/v1/SkillExecutorInvocation.java`: final field, required metadata validation, accessor, precise Javadoc for leaf versus executor identity and retirement correlation.
2. Update `src/main/java/ai/loomspan/internal/core/ExecutorInvocations.java`: constructor lookup, `create` arguments and `invokeExact` signature together. Use unambiguous owner/consumer argument names.
3. Update `src/main/java/ai/loomspan/internal/core/ExecutionCoordinator.java`: pass the captured leaf ID at the sole production construction site. Do not alter binding, selection, publication or retirement code.
4. Update all bridge callers and exact accessor expectations found by `rg 'ExecutorInvocations.create|executorConfigGenerationId' src/test`; add metadata/value assertions.

Automated success: focused API tests and `LoomspanPublicSurfaceArchitectureTest` pass; real coordinator tests show same-namespace equality and cross-namespace independence. See the testing plan for exact commands and complete acceptance matrix.

## Phase 2: Behavioral evidence and current documentation

Extend existing real-execution fixtures to assert three-namespace identity, empty/no-selector cases, consumer-only identical-settings replacement, rejected publication, and retained consumer work through replacement/removal/recreation with retirement correlation. Use public handoffs and explicit latch/bounded wait synchronization, not sleeps or an ID synthesized from configuration.

Update `README.md` executor/API guidance and these routed knowledge-base files in the same change:

- `agent-skills/loomspan-docs/references/java-api/java-skills.md`: accessor list and distinct captured identities.
- `agent-skills/loomspan-docs/references/java-api/skill-reload.md`: correlation of either namespace identity with its existing retirement callback; application-owned resource cleanup and delivery limitations remain explicit.
- `agent-skills/loomspan-docs/references/skill-authoring/executor-skills.md`: leaf identity even for empty maps/no selector, same-namespace equality, and retained settings/identity.
- Both `java-api/README.md` and `skill-authoring/README.md`: update relevant coverage entries with focused evidence.

### Skill-Authoring Documentation Impact: Affected

The checkout `loomspan-docs` skill is version-aligned at beta.11-SNAPSHOT and was consulted after source/test inventory. Drift classification: **aligned** for existing owner/consumer selection and retention; the new consumer observation is an intentional addition. Map each new claim to the API validation tests or real execution/retirement tests below. Keep guidance self-contained, use stable test anchors, preserve progressive routing and the index's LLM-First Authoring Standard. Document the current system without ticket history or upgrade instructions.

Automated success: all Framework tests pass, documentation claims agree with executable assertions, and the unchanged TypeSafe pack plus independent support-triage example pass against the installed updated Framework artifact with dependency resolution proven explicitly.

## Testing strategy and performance

Use focused value/API tests and extend existing integration fixtures rather than new infrastructure. Complete the companion testing plan, then Framework verification and downstream TypeSafe qualification. The new immutable String and existing snapshot lookup add no registry lock, I/O or retention mechanism; no benchmark is warranted.

## References

- Ticket: `ai/thoughts/tickets/loomspan-pr-39-consumer-config-generation-id.md`
- Research: `ai/thoughts/research/2026-12-16-loomspan-pr-39-consumer-config-generation-id.md`
- Testing: `ai/thoughts/plans/2026-12-16-loomspan-pr-39-consumer-config-generation-id-testing.md`

## Implementation evidence

- Added the consumer ID directly from the retained snapshot at executor dispatch; no duplicate binding state, live registry access, new Spring extension point, diagnostic field, compatibility path or selection/retirement change. Public delta is one String accessor on the existing supported final v1 class. Skill-authoring impact remains Affected; existing guidance is aligned and the new observation is documented with focused executable anchors.
- Red: `./mvnw.cmd -B "-Dtest=ExecutorGenerationExecutionIntegrationTest" test` failed at test compilation because `consumerConfigGenerationId()` did not exist (target/consumer-red2.log). This is compile-red evidence, not a runtime assertion failure.
- Focused API/coordinator/retention/architecture suite passed 59 tests. Restricted sandbox JVM attachment stalled two initial attempts; those were interrupted and the same suite passed with approved JVM/loopback access. Final bounded retirement-signal assertions and owner blank regression are included in the subsequent full verification.
- Downstream qualification uses a disposable copy of the current sibling Decisions working tree at `target/consumer-qualification/decisions`. Its POM alone is pinned from beta.10 to the installed beta.11 to ensure the independent example resolves this Framework. Sibling source already had unrelated modifications and a deleted CHANGELOG before qualification; preserve them. No sibling source or documentation is edited.
- Full `./mvnw.cmd -B verify` passed: 2,594 tests, zero failures/errors, two diagnostic opt-in skips (`pr18.diagnostic` absent). `./mvnw.cmd -B -DskipTests install` passed. Installed/build jar SHA-256 both `35DE0998BE2DD6E23BE69BF96864D6B5C983FA45940F254A6F7B0A16ED1B6EF1`.
- Disposable harness preparation: `Copy-Item -LiteralPath ../loomspan-extensions/extensions/decisions -Destination target/consumer-qualification/decisions -Recurse -Force`; replace only copied pack POM's `1.0.0-beta.10-SNAPSHOT` with `1.0.0-beta.11-SNAPSHOT` before installation. No copied Java or YAML source adaptations.
- Qualification commands (from Framework root):
  - `mvn -B -f target/consumer-qualification/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean install` passed (86 tests).
  - `mvn -B -f target/consumer-qualification/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"` passed; resolves beta.11.
  - `mvn -B -f target/consumer-qualification/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"` passed; resolves beta.11 transitively through the separately installed pack.
  - `mvn -B -f target/consumer-qualification/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean verify` passed (21 tests, one optional console skip).
- `Compare-Object (Get-Content target/typesafe-status-before.txt) (Get-Content target/typesafe-status-after.txt)` returned no differences. `git diff --check` passed. Final supported-surface inspection finds no new top-level API types, leaked internal types or Spring extension points; the private/internal construction signature was updated atomically without obsolete overloads. No optional developer checks remain.

## Completed implementation checklist

- [x] Phase 1 API, snapshot propagation, direct callers and focused API/architecture verification.
- [x] Phase 2 behavioral identity/lifecycle evidence and version-aligned documentation.
- [x] Full Framework verification and unchanged-source downstream qualification against the exact installed updated build.
