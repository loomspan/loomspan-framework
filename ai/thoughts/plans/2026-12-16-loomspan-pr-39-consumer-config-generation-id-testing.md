# Captured consumer generation testing plan

## Change summary and risks

Add one supported v1 accessor, populated from the executing YAML leaf's retained namespace generation. Primary risks are accidentally using parent/owner/current generation, treating empty maps as missing identity, misaligning the private method-handle constructor, or releasing captured consumer identity before retirement. Selection, publication, retirement delivery and resource ownership remain unchanged.

Impacted files are the invocation API, internal constructor bridge/coordinator, direct test construction callers, API method-set assertions, existing generation execution fixtures, and routed executor/API guidance. No supported SPI, persisted format, diagnostic format or Java-to-Go boundary changes. Existing API accessors and configuration behavior remain protected. Obsolete internal constructor signatures are removed directly per the ticket; no simultaneous old/new paths are required.

## Existing coverage

`SkillExecutorTest` covers metadata, exact strings and immutable maps; `ApplicationApiValueTest` covers exact method names; `VersionedExecutorInvocationTest` covers final/private construction and live lifecycle suppliers. `ExecutorGenerationExecutionTest` covers coordinator-created invocation. `ExecutorGenerationExecutionIntegrationTest` covers owner rotation, retained handoffs, three-namespace composition and consumer settings rotation. `ExecutorDependencyResolutionTest` covers selector absence, same-namespace/empty maps and retained bindings. `SkillAdmissionSnapshotTest` covers captured generations and delayed retirement. Missing coverage is observation of the consumer generation, especially identical-settings rotation and retained consumer removal/recreation.

## Failing test first

Add a focused integration assertion to the existing support -> billing -> infra fixture: preserve each prepared/publication ID, invoke the support root, and assert `consumerConfigGenerationId()` equals billing's generation and differs from both support and infra; assert owner identity remains infra. The test initially cannot compile because the required accessor is absent. After adding the API/bridge signature, the same assertion must expose wrong root/owner/live-registry wiring as an assertion failure. Record the actual red command/result; do not claim a runtime red result from a compilation failure.

## Tests to add/update

| Proposed test / location | Type, fixtures and mocks | Exact proof and surface |
| --- | --- | --- |
| Required consumer metadata, `src/test/java/ai/loomspan/api/SkillExecutorTest.java` | Unit; internal bridge with fixed maps and distinct IDs; no external mocks beyond existing diagnostics | Null rejected, blank/whitespace rejected, valid text exact; Application API |
| Exact invocation surface, `ApplicationApiValueTest.java` and `VersionedExecutorInvocationTest.java` in the same directory | Unit/reflection; existing fixtures | Accessor returns String, exact method set includes it, no public constructor or accidental type leak; Application API |
| Captured leaf identity, `src/test/java/ai/loomspan/internal/skill/ExecutorGenerationExecutionTest.java` | Integration-style coordinator fixture; existing executor capture | Same namespace returns the same nonblank ID through both accessors; actual bridge wiring works |
| Independent three-namespace IDs, `src/test/java/ai/loomspan/integration/ExecutorGenerationExecutionIntegrationTest.java` | Integration; extend support/billing/infra fixture, existing loopback planner | Parent is not the consumer, two leaves of billing share billing ID, independent consumer namespaces differ, owner ID stays infra; Application API/configuration |
| Identity independent of selected map, same integration class | Integration; existing no-selector executor, omitted optional consumer entry and same-namespace leaf | Every invocation has leaf ID even when map empty or selector absent; same namespace equals owner ID; selection remains unchanged |
| Consumer-only publication and rejection, same integration class | Integration; publish identical billing settings twice, preserve owner; reject malformed/foreign consumer candidate using existing fixture | New work receives new billing ID even when maps equal; owner stable. After rejection, actually invoke again and assert serving IDs and settings unchanged; Application API/configuration |
| Retained consumer replacement and removal/recreation, same integration class | Integration; public handoff admitted before changes, existing callback collector and bounded synchronization; no external services | Execute retained work only after replacement, and separately after removal/recreation; original consumer ID/settings and owner ID retained. Fresh work sees new consumer ID. Old consumer callback absent while lease held, then emits exactly that old ID after release; current retirement ordering/delivery limitations are not strengthened |

Use existing local fixtures and real Framework invocation rather than mocking the value under test. Give new tests descriptive method names. Assert both IDs and settings in lifecycle scenarios. Retained handoff execution/lease release and callback observation must use bounded deterministic waits. Existing owner-retention, access control and lifecycle tests remain passing.

## Documentation evidence

The new API/value tests substantiate nonblank exact metadata; the real three-namespace and map-empty tests substantiate leaf identity; identical-publication and retained-handoff tests substantiate rotation/capture and retirement correlation. Use these anchors in the routed documents listed in the implementation plan and both indexes. No tests solely for prose. Existing selection/retirement guidance is aligned with executable evidence; no unresolved drift.

## How to run

From Framework root, Java 21+ and Maven 3.9+ (wrapper preferred):

```powershell
./mvnw.cmd -B "-Dtest=SkillExecutorTest,ApplicationApiValueTest,VersionedExecutorInvocationTest,ExecutorGenerationExecutionTest,ExecutorGenerationExecutionIntegrationTest,ExecutorDependencyResolutionTest,SkillAdmissionSnapshotTest,LoomspanPublicSurfaceArchitectureTest" test
./mvnw.cmd -B verify
./mvnw.cmd -B -DskipTests install
```

Use the relevant single `-Dtest` command for the red test before production implementation. After production changes always run `LoomspanPublicSurfaceArchitectureTest`. Full verification also compiles every updated direct constructor caller and covers unchanged publication/retirement/security paths.

### TypeSafe qualification against this build

Do not edit sibling sources or documentation. Capture `git -C ../loomspan-extensions status --short` before/after. Build either in the sibling with only ordinary ignored target output, or copy the needed sibling checkout into a disposable verification directory within the writable workspace and use the equivalent paths there. Keep all temporary source/POM adaptations outside the sibling and outside the deliverable diff.

```powershell
mvn -B -f ../loomspan-extensions/extensions/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean install
mvn -B -f ../loomspan-extensions/extensions/decisions/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"
mvn -B -f ../loomspan-extensions/extensions/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" dependency:tree "-Dincludes=ai.loomspan:loomspan-spring-boot-starter"
mvn -B -f ../loomspan-extensions/extensions/decisions/examples/support-triage/pom.xml "-Dloomspan.version=1.0.0-beta.11-SNAPSHOT" clean verify
```

Both dependency trees must show the updated Framework beta.11 installed from this checkout. A CLI property or successful extension build alone is insufficient: the extension's installed raw POM may retain its beta.10 default. If the example resolves beta.10, adjust only disposable verification POM/artifact metadata to force the exact installed beta.11 dependency, rerun its tree and tests, and record the harness command. Preserve dependency mediation evidence and sibling status. No live TypeSafe account, provider inference, PostgreSQL or Cloud setup is required. Sandbox restrictions on sibling/normal Maven repository output can be handled with a disposable copy and writable Maven repository, or reported honestly if verification remains blocked.

## Exit criteria

- [x] Actual pre-fix failure recorded with its compile/assertion nature stated.
- [x] Required metadata, exact surface and real execution acceptance matrix all pass.
- [x] Retained replacement/removal/recreation proves original settings and consumer ID through eventual matching retirement callback.
- [x] Failed publication leaves serving identity/settings unchanged; identical settings still yield a new consumer ID.
- [x] Focused suite, full Framework verification, and public-surface architecture test pass.
- [x] Documentation and coverage entries describe only proven current behavior; no obsolete signatures, shims or migration notes remain.
- [x] Unchanged TypeSafe pack and independent example pass against the exact updated Framework with dependency-tree evidence and unchanged sibling source status.

No optional developer observation is required for completion.
