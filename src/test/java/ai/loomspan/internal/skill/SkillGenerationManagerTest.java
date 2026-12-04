package ai.loomspan.internal.skill;

import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.autoconfigure.LoomspanProperties;
import ai.loomspan.api.SkillDocument;
import ai.loomspan.api.ExecutionConfiguration;
import ai.loomspan.api.SkillValidationIssue;
import ai.loomspan.api.SkillKind;
import ai.loomspan.api.ValidatedSkill;
import ai.loomspan.internal.core.CapabilityMetadata;
import ai.loomspan.internal.core.CapabilityToolDescriptor;
import ai.loomspan.internal.core.SkillExecutionDescriptor;
import ai.loomspan.internal.core.SkillMethodBeanPostProcessor;
import ai.loomspan.internal.core.SkillSource;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.security.SkillAccessPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SkillGenerationManagerTest
{
    @Test
    void invocationCatalogRetainsCapturedMetadataAfterRetirement() throws Exception
    {
        var scanner = mock(SkillMethodBeanPostProcessor.class);
        when(scanner.capabilities()).thenReturn(List.of());
        when(scanner.executors()).thenReturn(List.of());
        var manager = manager(scanner, () -> catalog());
        manager.initializeStartup();
        var old = catalogCapability("old", "string", SkillAccessPolicy.roles(List.of(" Exact Role ", "Ω")));
        var replacement = catalogCapability("new", "number", SkillAccessPolicy.denied());
        var selected = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var oldCatalog = mock(ai.loomspan.api.SkillCatalog.class);
        when(oldCatalog.namespace()).thenReturn("default");
        when(oldCatalog.generationId()).thenReturn("catalog-old");
        when(oldCatalog.publicationVersion()).thenReturn(java.util.Optional.of("old-label"));
        when(oldCatalog.skills()).thenAnswer(invocation -> {
            selected.countDown();
            assertThat(release.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return List.of(new ai.loomspan.api.SkillDescriptor("default", "entry", old.description(),
                    SkillKind.JAVA, old.tool().inputSchema(), old.tool().outputSchema()));
        });
        var oldRuntime = mock(ExecutionRuntime.class);
        var generationA = new SkillGeneration("default", "catalog-old", Map.of(old.name(), old), Map.of(), oldCatalog, null, oldRuntime);
        var generationB = new SkillGeneration("default", "catalog-new", Map.of(replacement.name(), replacement), Map.of(),
                null, null, null, ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of(), Map.of(), "new-label");
        SkillGenerationManager.dispatch(manager.publish(generationA, manager.active("default").id()));
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var reading = workers.submit(() -> manager.namespaceInvocationCatalog("default").orElseThrow());
            assertThat(selected.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var publishing = workers.submit(() -> SkillGenerationManager.dispatch(manager.publish(generationB, generationA.id())));
            publishing.get(5, java.util.concurrent.TimeUnit.SECONDS);
            verify(oldRuntime).close();
            var current = manager.namespaceInvocationCatalog("default").orElseThrow();
            assertThat(current.generationId()).isEqualTo("catalog-new");
            assertThat(current.publicationVersion()).isEqualTo("new-label");
            assertThat(current.entries().getFirst().description()).isEqualTo("new");
            assertThat(current.entries().getFirst().inputSchema()).contains("number");
            assertThat(current.entries().getFirst().accessPolicy().allOf().getFirst().kind()).isEqualTo(SkillAccessPolicy.Kind.DENIED);
            release.countDown();
            var captured = reading.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(captured.generationId()).isEqualTo("catalog-old");
            assertThat(captured.publicationVersion()).isEqualTo("old-label");
            var entry = captured.entries().getFirst();
            assertThat(entry.description()).isEqualTo("old");
            assertThat(entry.inputSchema()).isEqualTo(old.tool().inputSchema());
            assertThat(entry.outputSchema()).isEqualTo(old.tool().outputSchema());
            assertThat(entry.accessPolicy().allOf().getFirst().roles()).containsExactly(" Exact Role ", "Ω");
            assertThatThrownBy(() -> captured.entries().clear()).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> entry.accessPolicy().allOf().clear()).isInstanceOf(UnsupportedOperationException.class);
            assertThatThrownBy(() -> entry.accessPolicy().allOf().getFirst().roles().clear()).isInstanceOf(UnsupportedOperationException.class);
            assertThat(manager.namespaceInvocationCatalog("absent")).isEmpty();
        } finally {
            release.countDown();
            manager.destroy();
        }
    }

    private static CapabilityMetadata catalogCapability(String description, String type, SkillAccessPolicy policy)
    {
        return new CapabilityMetadata("java:entry", "default:entry", description, SkillExecutionDescriptor.none(), policy,
                arguments -> { throw new AssertionError("Metadata must not invoke a skill"); }, SkillKind.JAVA,
                new CapabilityToolDescriptor("default:entry", description,
                        "{\"type\":\"" + type + "\"}", "{\"description\":\"" + description + "\"}"),
                new SkillSource(null, "testBean", "entry()", null));
    }

    @Test
    void namespaceSnapshotRetainsOneGenerationDuringPublication() throws Exception
    {
        var manager = manager(mock(SkillMethodBeanPostProcessor.class), () -> catalog());
        var catalog = mock(ai.loomspan.api.SkillCatalog.class);
        when(catalog.namespace()).thenReturn("default");
        when(catalog.generationId()).thenReturn("old");
        var extracting = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        when(catalog.publicationVersion()).thenAnswer(invocation -> {
            extracting.countDown();
            assertThat(release.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            return java.util.Optional.of("old-version");
        });
        var oldRuntime = mock(ExecutionRuntime.class);
        var oldProperties = new LoomspanProperties();
        oldProperties.getSession().setMissionTimeout(Duration.ofSeconds(90));
        when(oldRuntime.properties()).thenReturn(oldProperties);
        when(oldRuntime.tracePersistence()).thenReturn(ai.loomspan.internal.core.TracePersistencePolicy.ONERROR);
        var old = new SkillGeneration("default", "old", Map.of(), Map.of(), catalog, null, oldRuntime);
        var newRuntime = mock(ExecutionRuntime.class);
        var newProperties = new LoomspanProperties();
        newProperties.getSession().setMissionTimeout(Duration.ofSeconds(45));
        when(newRuntime.properties()).thenReturn(newProperties);
        when(newRuntime.tracePersistence()).thenReturn(ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS);
        var replacement = new SkillGeneration("default", "new", Map.of(), Map.of(), null, null, newRuntime,
                ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of(), Map.of(), "new-version");
        manager.publish(old, null);
        try (var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var snapshot = workers.submit(manager::namespaceSnapshots);
            assertThat(extracting.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            var publishing = new java.util.concurrent.CountDownLatch(1);
            var publication = workers.submit(() -> {
                publishing.countDown();
                SkillGenerationManager.dispatch(manager.publish(replacement, "old"));
            });
            assertThat(publishing.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            release.countDown();
            var retained = snapshot.get(5, java.util.concurrent.TimeUnit.SECONDS);
            publication.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(retained).containsExactly(new SkillGenerationManager.NamespaceSnapshot(
                    "default", "old", "old-version", ai.loomspan.internal.core.TracePersistencePolicy.ONERROR, Duration.ofSeconds(90), true));
            assertThat(manager.namespaceSnapshots()).containsExactly(new SkillGenerationManager.NamespaceSnapshot(
                    "default", "new", "new-version", ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, Duration.ofSeconds(45), true));
        } finally {
            release.countDown();
            manager.destroy();
        }
    }

    @Test
    void defaultPolicyFallsBackWhenGenerationOrRuntimeIsAbsent()
    {
        var manager = manager(mock(SkillMethodBeanPostProcessor.class), () -> catalog());
        var runtime = mock(ExecutionRuntime.class);
        when(runtime.properties()).thenReturn(new LoomspanProperties());
        when(runtime.tracePersistence()).thenReturn(ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS);
        manager.publish(new SkillGeneration("other", "other-id", Map.of(), Map.of(), null, null, runtime), null);
        assertThat(manager.activeTracePersistence()).isEqualTo(ai.loomspan.internal.core.TracePersistencePolicy.ONERROR);
        manager.publish(new SkillGeneration("default", "default-id", Map.of(), Map.of()), null);
        assertThat(manager.activeTracePersistence()).isEqualTo(ai.loomspan.internal.core.TracePersistencePolicy.ONERROR);
        assertThat(manager.namespaceSnapshots()).containsExactly(
                new SkillGenerationManager.NamespaceSnapshot("default", "default-id", null, ai.loomspan.internal.core.TracePersistencePolicy.ONERROR, Duration.ofSeconds(60), true),
                new SkillGenerationManager.NamespaceSnapshot("other", "other-id", null, ai.loomspan.internal.core.TracePersistencePolicy.ALWAYS, Duration.ofSeconds(60), true));
        manager.destroy();
    }

    @Test
    void recreatedNamespaceStillCountsAllPriorOwnersAndDeferredMutations()
    {
        var fixture = new ai.loomspan.internal.core.TestCapabilityRegistry();
        fixture.register("default:leaf", ai.loomspan.testkit.TestSkillGenerations.leaf());
        var manager = fixture.manager();
        var entry = ai.loomspan.internal.core.SkillIdentity.parse("default:leaf");
        var first = manager.capture(entry);
        String firstId = first.snapshot().entryGeneration().id();
        Runnable unlinkOne = manager.retainDeferredTraceMutation(firstId);
        Runnable unlinkTwo = manager.retainDeferredTraceMutation(firstId);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, fixture.generation());
        var second = manager.capture(entry);
        try (var oldOwner = first.lease(); var currentOwner = second.lease()) {
            SkillGenerationManager.dispatch(manager.remove("default", second.snapshot().entryGeneration().id()));
            assertThat(manager.namespaceSnapshots()).isEmpty();
            ai.loomspan.testkit.TestSkillGenerations.activate(manager, ai.loomspan.testkit.TestSkillGenerations.empty());
            oldOwner.close();
            unlinkOne.run();
            unlinkOne.run();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
            currentOwner.close();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
            unlinkTwo.run();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
        } finally {
            unlinkOne.run();
            unlinkTwo.run();
            manager.destroy();
        }
    }

    @Test
    void executorAndForwardersExposeSchemasUsedByExistingBindingChecks(@TempDir Path directory) {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        when(javaSkills.executors()).thenReturn(List.of(executor("sql", new AtomicInteger())));
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        var producer = new SkillDocument("producer", """
                name: producer
                description: producer
                executor: sql
                output_schema:
                  type: object
                  properties: {value: {type: number, description: Probability, minimum: 0, maximum: 1}}
                  required: [value]
                  additionalProperties: false
                """);
        var documents = List.of(producer, forwardingDocument("inner", "producer"), forwardingDocument("outer", "inner"),
                new SkillDocument("other", producer.yaml().replace("name: producer", "name: other").replace("type: number", "type: integer")),
                new SkillDocument("plain", "name: plain\ndescription: plain\nexecutor: sql\n"), forwardingDocument("plain-parent", "plain"));
        var generation = manager.prepare(manager.capturePreparation("default"), documents,
                ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of("fixture.key", "fixture"), null);
        String schema = generation.capability("default:producer").tool().outputSchema();
        assertThat(schema).contains("Probability", "minimum", "maximum", "required", "additionalProperties");
        for (String name : List.of("producer", "inner", "outer")) {
            assertThat(generation.capability("default:" + name).tool().outputSchema()).isEqualTo(schema);
            assertThat(generation.skillCatalog().skill(name).orElseThrow().outputSchema()).isEqualTo(schema);
            assertThat(generation.registeredSkillCatalog().find("default:" + name).orElseThrow().outputSchema()).isEqualTo(schema);
        }
        assertThat(generation.definition("default:inner").outputSchema()).isNull();
        assertThat(generation.definition("default:outer").outputSchema()).isNull();
        assertThat(generation.capability("default:other").tool().outputSchema()).contains("integer").isNotEqualTo(schema);
        for (String name : List.of("plain", "plain-parent"))
            assertThat(generation.capability("default:" + name).tool().outputSchema()).isNull();
        String parent = bindingParent("{type: object, properties: {result: {type: number}}, additionalProperties: false}", "/result", "/value");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(producer, new SkillDocument("parent", parent)),
                ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        for (String invalid : List.of(parent.replace("type: number", "type: string"), parent.replace("path: /value", "path: /missing")))
            assertThat(manager.validate(manager.capturePreparation("default"), List.of(producer, new SkillDocument("parent", invalid)),
                    ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).issues())
                    .anyMatch(issue -> issue.fieldPath().equals("output_bindings"));
    }

    @Test
    void forwardedExecutorContractChangesRequireFreshCallerPublication(@TempDir Path directory) {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        when(javaSkills.executors()).thenReturn(List.of(executor("sql", new AtomicInteger())));
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        var configuration = ai.loomspan.testkit.PublicationFixtures.configuration();
        var visibility = ai.loomspan.api.NamespaceVisibility.PUBLIC;
        var values = Map.of("fixture.key", "fixture");
        var executorNamespace = manager.prepare(manager.capturePreparation("default"), List.of(), configuration, visibility, values, null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, executorNamespace);
        var producer = new SkillDocument("producer", "name: producer\ndescription: producer\nexecutor: default:sql\noutput_schema: {type: object, properties: {value: {type: number}}}\n");
        var initial = manager.prepare(manager.capturePreparation("dep"), List.of(producer), configuration, visibility, values, null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, initial);
        var parent = new SkillDocument("parent", forwardingDocument("parent", "producer").yaml().replace("default:producer", "dep:producer"));
        var caller = manager.prepare(manager.capturePreparation("caller"), List.of(parent), configuration, visibility, values, null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, caller);
        var retained = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("caller:parent"));
        try {
            var replacement = manager.prepare(manager.capturePreparation("dep"), List.of(new SkillDocument("producer", producer.yaml().replace("type: number", "type: string"))), configuration, visibility, values, null);
            ai.loomspan.testkit.TestSkillGenerations.activate(manager, replacement);
            manager.validateAdmission(retained.snapshot());
            var fresh = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("caller:parent"));
            try { assertThatThrownBy(() -> manager.validateAdmission(fresh.snapshot())).hasMessageContaining("contract"); }
            finally { fresh.lease().close(); }
            var republished = manager.prepare(manager.capturePreparation("caller"), List.of(parent), configuration, visibility, values, null);
            ai.loomspan.testkit.TestSkillGenerations.activate(manager, republished);
            var admitted = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("caller:parent"));
            try { manager.validateAdmission(admitted.snapshot()); }
            finally { admitted.lease().close(); }
        } finally { retained.lease().close(); }
    }

    @Test
    void modelSchemasEnterExistingBindingCompatibilityAndCapturedCatalogs(@TempDir Path directory) {
        var properties = loadingProperties(directory);
        var javaSkills = mock(SkillMethodBeanPostProcessor.class); when(javaSkills.capabilities()).thenReturn(List.of());
        var manager = new SkillGenerationManager(javaSkills, () -> new YamlSkillCatalog(properties), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        String leaf = """
                name: producer
                description: Evaluate
                model: model
                output_schema:
                  type: object
                  properties:
                    category:
                      type: object
                      properties:
                        choice: {type: string, enum: [A, B]}
                        type: {type: string, enum: [choice]}
                    severity:
                      type: object
                      properties:
                        score: {type: number}
                """;
        String parent = """
                name: parent
                description: Bind named answers
                model: model
                planning_mode: true
                allowed_skills: [{name: default:producer, max_tasks: 1}]
                output_schema:
                  type: object
                  properties:
                    result: {type: string, enum: [A, Z]}
                  required: [result]
                  additionalProperties: false
                output_bindings:
                  /result: {from: child_result, skill: default:producer, path: /category/choice}
                """;
        var producer = new SkillDocument("opaque model label", leaf);
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        var generation = manager.prepare(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null);
        var schema = generation.capability("default:producer").tool().outputSchema();
        assertThat(generation.skillCatalog().skill("producer").orElseThrow().outputSchema()).isEqualTo(schema);
        assertThat(generation.registeredSkillCatalog().find("default:producer").orElseThrow().outputSchema()).isEqualTo(schema);
        assertThat(generation.registeredSkillCatalog().find("default:producer").orElseThrow().sourcePath()).isEqualTo("opaque model label");
        assertThat(generation.registeredSkillCatalog().find("default:producer").orElseThrow().yaml()).isEqualTo(leaf);
        for (String invalid : List.of(parent.replace("enum: [A, Z]", "enum: [Z]"),
                parent.replace("enum: [A, Z]", "enum: [score]").replace("path: /category/choice", "path: /category/type"),
                parent.replace("type: string, enum: [A, Z]", "type: integer").replace("path: /category/choice", "path: /severity/score"))) {
            assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", invalid), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).issues())
                    .anyMatch(issue -> issue.fieldPath().equals("output_bindings"));
        }

    }

    @Test
    void validatesOutputBindingPathsTypesAndProducerCountsAgainstCompleteGeneration(@TempDir Path directory) {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        String parent = """
                name: parent
                description: parent
                model: model
                planning_mode: true
                allowed_skills: [{name: default:producer, max_tasks: 2}]
                input_schema:
                  type: object
                  properties:
                    id: {type: integer}
                  additionalProperties: false
                output_schema:
                  type: object
                  properties:
                    CaseId: {type: number}
                    answer: {type: string}
                  required: [CaseId, answer]
                  additionalProperties: false
                output_bindings:
                  /CaseId: {from: input, path: /id}
                  /answer: {from: child_result, skill: default:producer, path: /value}
                """;
        var producer = new SkillDocument("producer", "name: producer\ndescription: producer\nmodel: model\noutput_schema: {type: object, properties: {value: {type: string}}, additionalProperties: false}\n");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        var generation = manager.prepare(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null);
        assertThat(generation.definition("default:parent").outputBindings().getFirst().destination().pointer()).isEqualTo("/CaseId");
        Map<String, String> invalid = Map.ofEntries(
                Map.entry("count zero", parent.replace("max_tasks: 2", "max_tasks: 0")),
                Map.entry("count minimum", parent.replace("max_tasks: 2", "min_tasks: 2")),
                Map.entry("unknown source", parent.replace("path: /id", "path: /absent")),
                Map.entry("closed destination", parent.replace("/CaseId:", "/absent:")),
                Map.entry("case mismatch", parent.replace("/CaseId:", "/caseid:")),
                Map.entry("scalar ancestor", parent.replace("/CaseId:", "/CaseId/child:")),
                Map.entry("array traversal", parent.replace("id: {type: integer}", "id: {type: array, items: {type: integer}}").replace("path: /id", "path: /id/0")),
                Map.entry("types", parent.replace("CaseId: {type: number}", "CaseId: {type: boolean}")),
                Map.entry("producer source", parent.replace("path: /value", "path: /absent")));
        for (var entry : invalid.entrySet()) {
            var validation = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", entry.getValue()), producer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
            assertThat(validation.valid()).as(entry.getKey()).isFalse();
            assertThat(validation.issues()).anyMatch(issue -> issue.fieldPath().equals("output_bindings"));
        }
        var unknown = new SkillDocument("producer", "name: producer\ndescription: producer\nmodel: model\n");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), unknown), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        var open = new SkillDocument("producer", "name: producer\ndescription: producer\nmodel: model\noutput_schema: {type: object, additionalProperties: true}\n");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), open), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        var nullable = new SkillDocument("producer", producer.yaml().replace("type: string", "type: [string, \"null\"]"));
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), nullable), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).issues())
                .anyMatch(issue -> issue.message().contains("nullable"));
    }

    @Test
    void publicationBindingPathsUseStandardOpennessAtRootAndNestedObjects(@TempDir Path directory) {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        for (String openness : new String[]{"", ", additionalProperties: true", ", additionalProperties: false"}) {
            for (boolean nested : new boolean[]{false, true}) {
                String object = "{type: object" + openness + "}";
                String root = nested ? "{type: object, properties: {nested: " + object + "}, additionalProperties: false}" : object;
                String path = nested ? "/nested/unknown" : "/unknown";
                String producer = "name: producer\ndescription: producer\nmodel: model\noutput_schema: " + root + "\n";
                String sourceParent = bindingParent("{type: object, properties: {result: {type: string}}, additionalProperties: false}",
                        "/result", path);
                var sourceResult = manager.validate(manager.capturePreparation("default"), List.of(
                        new SkillDocument("parent", sourceParent), new SkillDocument("producer", producer)),
                        ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
                assertThat(sourceResult.valid()).as("source %s nested=%s", openness, nested).isEqualTo(!openness.contains("false"));
                String destinationParent = bindingParent(root, path, "/value");
                var destinationResult = manager.validate(manager.capturePreparation("default"), List.of(
                        new SkillDocument("parent", destinationParent), new SkillDocument("producer",
                        "name: producer\ndescription: producer\nmodel: model\noutput_schema: {type: object, properties: {value: {type: string}}, additionalProperties: false}\n")),
                        ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
                assertThat(destinationResult.valid()).as("destination %s nested=%s", openness, nested).isEqualTo(!openness.contains("false"));
            }
        }
    }

    @Test
    void publicationWholeObjectCompatibilityPreservesOmittedOpenness(@TempDir Path directory) {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        String producer = "name: producer\ndescription: producer\nmodel: model\noutput_schema: {type: object, properties: {value: {type: object, properties: {extra: {type: string}}, required: [extra]}}}\n";
        for (String openness : new String[]{"", ", additionalProperties: true", ", additionalProperties: false"}) {
            String parent = bindingParent("{type: object, properties: {result: {type: object" + openness + "}}, additionalProperties: false}", "/result", "/value");
            var result = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent),
                    new SkillDocument("producer", producer)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
            assertThat(result.valid()).as(openness).isEqualTo(!openness.contains("false"));
        }
    }

    @Test
    void publicationNumericEnumsCompareExactNumericValues(@TempDir Path directory) {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        for (String[] pair : new String[][]{{"1", "1.0", "true"}, {"1", "1e0", "true"}, {"1.0", "1.00", "true"},
                {"1.0000000000000000000000000001", "1.0000000000000000000000000002", "false"}, {"1", "2", "false"}, {"1", "'1'", "false"}}) {
            String parent = bindingParent("{type: object, properties: {result: {type: number, enum: [" + pair[1] + "]}}, additionalProperties: false}", "/result", "/value");
            String producer = "name: producer\ndescription: producer\nmodel: model\noutput_schema: {type: object, properties: {value: {type: number, enum: [" + pair[0] + "]}}, additionalProperties: false}\n";
            var result = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent),
                    new SkillDocument("producer", producer)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
            assertThat(result.valid()).as("%s -> %s", pair[0], pair[1]).isEqualTo(Boolean.parseBoolean(pair[2]));
            if (!result.valid()) assertThat(result.issues()).anyMatch(issue -> issue.fieldPath().equals("output_bindings") && issue.message().contains("enums"));
        }
    }

    private static String bindingParent(String outputSchema, String destination, String source) {
        return "name: parent\ndescription: parent\nmodel: model\nplanning_mode: true\nallowed_skills: [{name: default:producer, max_tasks: 1}]\n"
                + "output_schema: " + outputSchema + "\noutput_bindings:\n  " + destination
                + ": {from: child_result, skill: default:producer, path: " + source + "}\n";
    }

    @Test
    void validatesBindingGraphsAndKnownSchemasWithoutGuessingProducerOutput(@TempDir Path directory) {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        String parent = """
                name: parent
                description: parent
                model: model
                planning_mode: true
                input_schema:
                  type: object
                  properties:
                    requestId: {type: string}
                  required: [requestId]
                  additionalProperties: false
                allowed_skills:
                  - name: default:producer
                    max_tasks: 1
                  - name: default:consumer
                    input_bindings:
                      /caseId: {from: input, path: /requestId}
                      /data: {from: child_result, skill: default:producer, path: /undeclaredOutput}
                """;
        var producer = new SkillDocument("producer", "name: producer\ndescription: producer\nmodel: model\n");
        var consumer = new SkillDocument("consumer", """
                name: consumer
                description: consumer
                model: model
                input_schema:
                  type: object
                  properties:
                    caseId: {type: string}
                    data: {type: object}
                  required: [caseId, data]
                  additionalProperties: false
                """);
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", parent), producer, consumer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        Map<String, String> bad = Map.of(
                "unknown producer", parent.replace("skill: default:producer", "skill: default:other"),
                "self", parent.replace("skill: default:producer", "skill: default:consumer"),
                "impossible count", parent.replace("max_tasks: 1", "max_tasks: 0"),
                "missing input field", parent.replace("path: /requestId", "path: /absent"),
                "closed target", parent.replace("/caseId:", "/absent:"),
                "scalar target ancestor", parent.replace("/caseId:", "/caseId/child:"));
        for (var entry : bad.entrySet()) {
            var validation = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", entry.getValue()), producer, consumer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
            assertThat(validation.valid()).as(entry.getKey()).isFalse();
            assertThat(validation.issues()).anyMatch(issue -> issue.fieldPath().equals("allowed_skills.input_bindings"));
        }
        String cycle = parent.replace("    max_tasks: 1", "    max_tasks: 1\n    input_bindings:\n      /data: {from: child_result, skill: default:consumer, path: ''}");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("parent", cycle), producer, consumer), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).issues())
                .anyMatch(issue -> issue.message().contains("cyclic"));
    }

    @Test
    void resolvesForwardingMetadataThroughChainsWithoutInheritingEvidence(@TempDir Path directory) {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of(javaSkill("fixed-java")));
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        var documents = List.of(forwardingDocument("outer", "inner"), forwardingDocument("inner", "producer"),
                new SkillDocument("producer", """
                        name: producer
                        description: Produce an answer
                        model: model
                        allowed_skills: [{name: default:fixed-java}]
                        output_schema:
                          type: object
                          properties:
                            answer: {type: [string, "null"], x-loomspan-evidence: default:fixed-java}
                          required: [answer]
                          additionalProperties: false
                        """),
                forwardingDocument("java-parent", "fixed-java"), forwardingDocument("rest-parent", "rest-leaf"),
                new SkillDocument("rest-leaf", "name: rest-leaf\ndescription: Unspecified output model leaf\nmodel: model\n"),
                forwardingDocument("plain-parent", "plain"),
                new SkillDocument("plain", "name: plain\ndescription: plain\nmodel: model\n"));
        assertThat(manager.validate(manager.capturePreparation("default"), documents, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        SkillGeneration generation = manager.prepare(manager.capturePreparation("default"), documents, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null);
        String schema = generation.skillCatalog().skill("producer").orElseThrow().outputSchema();
        assertThat(schema).contains("answer", "null", "additionalProperties").doesNotContain("evidence");
        assertThat(generation.definition("default:producer").evidenceContract().isEmpty()).isFalse();
        assertThat(generation.definition("default:inner").outputSchema()).isNull();
        assertThat(generation.definition("default:inner").evidenceContract().isEmpty()).isTrue();
        for (String name : List.of("outer", "inner", "producer")) {
            assertThat(generation.skillCatalog().skill(name).orElseThrow().outputSchema()).isEqualTo(schema);
            assertThat(generation.registeredSkillCatalog().find("default:" + name).orElseThrow().outputSchema()).isEqualTo(schema);
        }
        for (String name : List.of("java-parent", "fixed-java", "rest-parent", "rest-leaf", "plain-parent", "plain"))
            assertThat(generation.skillCatalog().skill(name).orElseThrow().outputSchema()).isNull();
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, generation);
        var captured = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("default:outer"));
        var replacement = manager.prepare(manager.capturePreparation("default"), List.of(forwardingDocument("outer", "fixed-java")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, replacement);
        assertThat(captured.snapshot().entryGeneration().skillCatalog().skill("outer").orElseThrow().outputSchema()).isEqualTo(schema);
        assertThat(manager.active("default").skillCatalog().skill("outer").orElseThrow().outputSchema()).isNull();
        captured.lease().close();
    }

    @Test
    void rejectsForwardingCyclesAndMissingTargetsWithoutActivating(@TempDir Path directory) {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        String original = manager.active("default").id();
        for (var candidate : List.of(List.of(forwardingDocument("self", "self")),
                List.of(forwardingDocument("one", "two"), forwardingDocument("two", "one")),
                List.of(forwardingDocument("one", "missing")))) {
            var validation = manager.validate(manager.capturePreparation("default"), candidate, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
            assertThat(validation.valid()).isFalse();
            assertThat(validation.issues()).anyMatch(issue -> "output_from.skill".equals(issue.fieldPath()));
            assertThatThrownBy(() -> manager.prepare(manager.capturePreparation("default"), candidate, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null)).isInstanceOf(IllegalStateException.class);
            assertThat(manager.active("default").id()).isEqualTo(original);
        }
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(
                new SkillDocument("a", "name: a\ndescription: a\nmodel: model\nallowed_skills: [{name: default:b}]\n"),
                new SkillDocument("b", "name: b\ndescription: b\nmodel: model\nallowed_skills: [{name: default:a}]\n")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
    }

    private static SkillDocument forwardingDocument(String name, String child) {
        return new SkillDocument(name, """
                name: %s
                description: Prepare and delegate
                model: model
                planning_mode: true
                allowed_skills: [{name: default:%s, required: true, max_tasks: 1}]
                output_from: {skill: default:%s}
                """.formatted(name, child, child));
    }

    @Test
    void runtimeSnapshotDetachesRequestTimeoutFromStartupMutation()
    {
        var original = new LoomspanProperties.ConnectionProperties();
        original.setRequestTimeout(java.time.Duration.ofSeconds(4));
        var properties = new LoomspanProperties();
        properties.setConnections(Map.of("primary", original));
        var registry = mock(ai.loomspan.internal.autoconfigure.NamedAiConnectionRegistry.class);
        try (var runtime = new ExecutionRuntime(properties, ai.loomspan.internal.core.TracePersistencePolicy.NEVER, registry))
        {
            original.setRequestTimeout(java.time.Duration.ofMillis(1));
            assertThat(runtime.properties().getConnections().get("primary").getRequestTimeout())
                    .isEqualTo(java.time.Duration.ofSeconds(4));
        }
    }
    @Test
    void hostCredentialsAndExecutionSettingsRemainWithCapturedGeneration(@TempDir Path directory) throws Exception
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        LoomspanProperties startup = loadingProperties(directory);
        var environment = new org.springframework.mock.env.MockEnvironment()
                .withProperty("host.key", "deployment-key");
        var registries = new java.util.ArrayList<ai.loomspan.internal.autoconfigure.NamedAiConnectionRegistry>();
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(startup), new SkillInputContractResolver(), startup, environment, (effective, policy) -> {
                    var registry = mock(ai.loomspan.internal.autoconfigure.NamedAiConnectionRegistry.class);
                    registries.add(registry);
                    return new ExecutionRuntime(effective, policy, registry);
                });
        manager.afterSingletonsInstantiated();
        String template = """
                loomspan:
                  connections:
                    primary:
                      driver: openai
                      api-key: {$var: host.key}
                  models:
                    chosen:
                      connection: primary
                      provider-model: selected
                  session:
                    max-depth: %d
                    quotas:
                      max-provider-attempts: %d
                """;
        SkillGeneration first = manager.prepare(manager.capturePreparation("default"), List.of(new SkillDocument("leaf", "name: leaf\ndescription: fixture\nmodel: chosen\n")), new ExecutionConfiguration(template.formatted(3, 4)), ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of("host.key", "key-A"), null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, first);
        var owner = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("default:leaf"));
        SkillGeneration second = manager.prepare(manager.capturePreparation("default"), List.of(), new ExecutionConfiguration(template.formatted(7, 9)), ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of("host.key", "key-B"), null);
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, second);
        assertThat(owner.snapshot().entryGeneration().runtime().properties().getConnections().get("primary").getApiKey())
                .isEqualTo("key-A");
        assertThat(owner.snapshot().entryGeneration().runtime().properties().getSession().getMaxDepth()).isEqualTo(3);
        assertThat(owner.snapshot().entryGeneration().runtime().properties().getSession().getQuotas().getMaxProviderAttempts())
                .isEqualTo(4);
        assertThat(manager.active("default").runtime().properties().getConnections().get("primary").getApiKey())
                .isEqualTo("key-B");
        assertThat(manager.active("default").runtime().properties().getSession().getMaxDepth()).isEqualTo(7);
        assertThat(manager.active("default").runtime().properties().getSession().getQuotas().getMaxProviderAttempts())
                .isEqualTo(9);
        org.mockito.Mockito.verifyNoInteractions(registries.get(1));
        owner.lease().close();
        verify(registries.get(1)).destroy();
    }
    @Test
    void providerResourcesRetireAfterTheLastCapturedOwnerAndCloseOnce() throws Exception
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> catalog(), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        var firstRegistry = mock(ai.loomspan.internal.autoconfigure.NamedAiConnectionRegistry.class);
        var secondRegistry = mock(ai.loomspan.internal.autoconfigure.NamedAiConnectionRegistry.class);
        SkillGeneration first = new SkillGeneration("default", "first", Map.of("default:leaf", ai.loomspan.testkit.TestSkillGenerations.leaf()), Map.of(), null, null,
                new ExecutionRuntime(new LoomspanProperties(), ai.loomspan.internal.core.TracePersistencePolicy.ONERROR,
                        firstRegistry));
        SkillGeneration second = new SkillGeneration("default", "second", Map.of(), Map.of(), null, null,
                new ExecutionRuntime(new LoomspanProperties(), ai.loomspan.internal.core.TracePersistencePolicy.ONERROR,
                        secondRegistry));
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, first);
        var captured = manager.capture(ai.loomspan.internal.core.SkillIdentity.parse("default:leaf"));
        ai.loomspan.testkit.TestSkillGenerations.activate(manager, second);
        org.mockito.Mockito.verifyNoInteractions(firstRegistry);
        captured.lease().close();
        captured.lease().close();
        verify(firstRegistry).destroy();
        manager.destroy();
        manager.destroy();
        verify(secondRegistry).destroy();
    }

    @Test
    void validationReturnsCompleteSortedKindsForProposedCandidate(@TempDir Path directory) throws Exception
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of(javaSkill("z-java")));
        AtomicInteger executorCalls = new AtomicInteger();
        when(javaSkills.executors()).thenReturn(List.of(executor("sql", executorCalls)));
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        manager.afterSingletonsInstantiated();
        String activeId = manager.active("default").id();
        AtomicInteger retirements = new AtomicInteger();
        manager.onGenerationRetired(ignored -> retirements.incrementAndGet());
        var first = manager.validate(manager.capturePreparation("default"), List.of(
                new SkillDocument("opaque model source", "name: ayaml\ndescription: model\nmodel: model\n"),
                new SkillDocument("opaque executor source", "name: b-executor\ndescription: route\nexecutor: sql\n")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(first.valid()).isTrue();
        assertThat(first.skills()).containsExactly(
                new ValidatedSkill("default", "ayaml", SkillKind.YAML),
                new ValidatedSkill("default", "b-executor", SkillKind.JAVA),
                new ValidatedSkill("default", "z-java", SkillKind.JAVA));
        assertThat(first.skills()).extracting(ValidatedSkill::qualifiedName).doesNotHaveDuplicates();
        assertThat(manager.active("default").id()).isEqualTo(activeId);
        assertThat(manager.active("default").skillCatalog().skill("b-executor")).isEmpty();
        assertThat(executorCalls).hasValue(0);
        assertThat(retirements).hasValue(0);

        var replacement = manager.validate(manager.capturePreparation("default"), List.of(
                new SkillDocument("kind changed", "name: ayaml\ndescription: route\nexecutor: sql\n")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(replacement.skills()).containsExactly(
                new ValidatedSkill("default", "ayaml", SkillKind.JAVA),
                new ValidatedSkill("default", "z-java", SkillKind.JAVA));
        assertThat(first.skills()).containsExactly(
                new ValidatedSkill("default", "ayaml", SkillKind.YAML),
                new ValidatedSkill("default", "b-executor", SkillKind.JAVA),
                new ValidatedSkill("default", "z-java", SkillKind.JAVA));
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).skills()).containsExactly(new ValidatedSkill("default", "z-java", SkillKind.JAVA));
        assertThat(retirements).hasValue(0);
        assertThat(manager.prepare(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null).id()).endsWith("-2");
        assertThat(executorCalls).hasValue(0);
    }

    @Test
    void validationHasNoPartialMetadataOnErrorsAndConfiguredMatchesSupplied(@TempDir Path directory)
            throws Exception
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = manager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).skills()).isEmpty();
        String yaml = "name: only\ndescription: model\nmodel: model\n";
        Files.writeString(directory.resolve("configured.yaml"), yaml);
        var configured = manager.validate(manager.capturePreparation("default"), ai.loomspan.testkit.PublicationFixtures.documents(loadingProperties(directory)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        var supplied = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("diagnostic label", yaml)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(configured.skills()).containsExactly(new ValidatedSkill("default", "only", SkillKind.YAML));
        assertThat(supplied.skills()).isEqualTo(configured.skills());

        var malformed = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("good", yaml),
                new SkillDocument("bad", "invalid: [")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(malformed.valid()).isFalse();
        assertThat(malformed.skills()).isEmpty();
        assertThat(malformed.issues()).anySatisfy(issue -> assertThat(issue.sourceName()).isEqualTo("bad"));
        var duplicate = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("first", yaml),
                new SkillDocument("second", yaml)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(duplicate.valid()).isFalse();
        assertThat(duplicate.skills()).isEmpty();
        assertThat(duplicate.issues()).anySatisfy(issue -> assertThat(issue.message()).contains("only"));
        Files.writeString(directory.resolve("configured.yaml"), yaml.replace("only", "later"));
        assertThat(manager.validate(manager.capturePreparation("default"), ai.loomspan.testkit.PublicationFixtures.documents(loadingProperties(directory)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).skills()).containsExactly(new ValidatedSkill("default", "later", SkillKind.YAML));
        assertThat(configured.skills()).containsExactly(new ValidatedSkill("default", "only", SkillKind.YAML));
    }

    @Test
    void warningOnlyValidationRetainsCompleteMetadata(@TempDir Path directory) throws Exception
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of(javaSkill("fixed-java")));
        LoomspanProperties properties = loadingProperties(directory);
        properties.setModels(Map.of("gpt-5", properties.getModels().get("model")));
        SkillGenerationManager manager = manager(javaSkills, () -> new YamlSkillCatalog(properties));
        manager.afterSingletonsInstantiated();
        String yaml = Files.readString(Path.of("src/test/resources/skills/valid/output-schema-complex-skill.yaml"));
        var feedback = manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("complex draft", yaml)), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(feedback.valid()).isTrue();
        assertThat(feedback.issues()).isNotEmpty().allSatisfy(issue ->
                assertThat(issue.severity()).isEqualTo(SkillValidationIssue.Severity.WARNING));
        assertThat(feedback.skills()).containsExactly(
                new ValidatedSkill("default", "fixed-java", SkillKind.JAVA),
                new ValidatedSkill("default", "output-schema-complex-skill", SkillKind.YAML));
    }

    @Test
    void validationIsRepeatableAndLeavesIdsExecutorsAndFixedSnapshotUntouched(@TempDir Path directory)
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of(javaSkill("fixed-java")));
        AtomicInteger executorCalls = new AtomicInteger();
        when(javaSkills.executors()).thenReturn(List.of(executor("sql", executorCalls)));
        SkillGenerationManager manager = new SkillGenerationManager(javaSkills,
                () -> new YamlSkillCatalog(loadingProperties(directory)), new SkillInputContractResolver());
        assertThatThrownBy(() -> manager.validate(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("startup");
        manager.afterSingletonsInstantiated();
        String activeId = manager.active("default").id();
        List<SkillDocument> proposed = List.of(new SkillDocument("draft", "name: rest-skill\ndescription: model\nmodel: model\n"));
        var first = manager.validate(manager.capturePreparation("default"), proposed, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        var second = manager.validate(manager.capturePreparation("default"), proposed, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(first.valid()).isTrue();
        assertThat(second).isEqualTo(first);
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(new SkillDocument("bad", "invalid: [")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isFalse();
        assertThat(executorCalls).hasValue(0);
        assertThat(manager.active("default").id()).isEqualTo(activeId);
        assertThat(manager.prepare(manager.capturePreparation("default"), proposed, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null).id()).endsWith("-2");
        assertThat(executorCalls).hasValue(0);
        verify(javaSkills).capabilities();
    }

    @Test
    void validationMatchesPreparationForConflictsAndReferences(@TempDir Path directory)
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of(javaSkill("fixed-java")));
        SkillGenerationManager manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        List<SkillDocument> conflict = List.of(new SkillDocument("conflict", "name: fixed-java\ndescription: conflict\nmodel: model\n"));
        var conflictFeedback = manager.validate(manager.capturePreparation("default"), conflict, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(conflictFeedback.skills()).isEmpty();
        assertThat(conflictFeedback.issues()).anySatisfy(issue -> {
            assertThat(issue.severity()).isEqualTo(SkillValidationIssue.Severity.ERROR);
            assertThat(issue.fieldPath()).isEqualTo("name");
        });
        assertThatThrownBy(() -> manager.prepare(manager.capturePreparation("default"), conflict, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null)).hasMessageContaining("already registered");
        List<SkillDocument> missing = List.of(new SkillDocument("parent", "name: parent\ndescription: parent\nmodel: model\nallowed_skills:\n  - name: default:missing\n"));
        var missingFeedback = manager.validate(manager.capturePreparation("default"), missing, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(missingFeedback.skills()).isEmpty();
        assertThat(missingFeedback.issues()).extracting(issue -> issue.fieldPath())
                .contains("allowed_skills");
        assertThatThrownBy(() -> manager.prepare(manager.capturePreparation("default"), missing, ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null)).hasMessageContaining("Unknown child skill");
        assertThat(manager.validate(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE).valid()).isTrue();
        assertThat(manager.prepare(manager.capturePreparation("default"), List.of(), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, java.util.Map.of("fixture.key", "fixture"), null).capabilities()).extracting(CapabilityMetadata::name)
                .containsExactly("default:fixed-java");
    }

    @Test
    void removedRestSyntaxRejectsAtValidationAndPreparation(@TempDir Path directory)
    {
        var javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        var manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        var removedSyntax = List.of(new SkillDocument("removed", "name: leaf\ndescription: leaf\nrest: true\n"));
        var result = manager.validate(manager.capturePreparation("default"), removedSyntax,
                ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(result.skills()).isEmpty();
        assertThat(result.issues()).anySatisfy(issue -> assertThat(issue.message()).contains("unknown field"));
        assertThatThrownBy(() -> manager.prepare(manager.capturePreparation("default"), removedSyntax,
                ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE, Map.of(), null))
                .hasMessageContaining("unknown field");
    }

    @Test
    void failedNamedDocumentSuppressesOnlyDependentChildNoise(@TempDir Path directory)
    {
        SkillMethodBeanPostProcessor javaSkills = mock(SkillMethodBeanPostProcessor.class);
        when(javaSkills.capabilities()).thenReturn(List.of());
        SkillGenerationManager manager = manager(javaSkills, () -> new YamlSkillCatalog(loadingProperties(directory)));
        manager.afterSingletonsInstantiated();
        var result = manager.validate(manager.capturePreparation("default"), List.of(
                new SkillDocument("bad", "name: could-exist\ndescription: bad\nrest: true\nmodel: forbidden\n"),
                new SkillDocument("parent", "name: parent\ndescription: parent\nmodel: model\nallowed_skills:\n  - name: default:could-exist\n  - name: default:certainly-missing\n")), ai.loomspan.testkit.PublicationFixtures.configuration(), ai.loomspan.api.NamespaceVisibility.PRIVATE);
        assertThat(result.issues()).extracting(issue -> issue.message())
                .anySatisfy(message -> assertThat(message).contains("certainly-missing"))
                .noneSatisfy(message -> assertThat(message).contains("Unknown child skill 'could-exist'"));
    }
    private static SkillGenerationManager manager(SkillMethodBeanPostProcessor javaSkills,
            java.util.function.Supplier<YamlSkillCatalog> catalogs)
    {
        return new SkillGenerationManager(javaSkills, catalogs, new SkillInputContractResolver());
    }

    private static ai.loomspan.internal.core.SkillExecutorRegistration executor(String name, AtomicInteger calls) {
        return new ai.loomspan.internal.core.SkillExecutorRegistration(new ai.loomspan.internal.core.SkillIdentity("default", name), "",
                SkillAccessPolicy.unrestricted(), new SkillSource(null, "executor", "execute", null), invocation -> { calls.incrementAndGet(); return "ok"; });
    }

    private static LoomspanProperties loadingProperties(Path directory)
    {
        LoomspanProperties properties = new LoomspanProperties();
        LoomspanProperties.Skills skills = new LoomspanProperties.Skills();
        skills.setLocations(List.of(directory.toUri() + "*.yaml"));
        properties.setSkills(skills);
        LoomspanProperties.ConnectionProperties connection = new LoomspanProperties.ConnectionProperties();
        connection.setDriver(AiDriver.OPENAI);
        properties.setConnections(Map.of("connection", connection));
        LoomspanProperties.ModelCatalogEntry model = new LoomspanProperties.ModelCatalogEntry();
        model.setConnection("connection");
        model.setProviderModel("provider-model");
        model.setThinkingLevels(java.util.Set.of("medium"));
        properties.setModels(Map.of("model", model));
        return properties;
    }

    private static YamlSkillCatalog catalog(YamlSkillDefinition... definitions)
    {
        YamlSkillCatalog catalog = mock(YamlSkillCatalog.class);
        when(catalog.checkedConfigured(true)).thenReturn(
                new YamlSkillCatalog.CheckedDocuments(List.of(definitions), List.of()));
        return catalog;
    }

    private static CapabilityMetadata javaSkill(String name)
    {
        String canonical = "default:" + name;
        return new CapabilityMetadata("java:" + name, canonical, name, SkillExecutionDescriptor.none(),
                SkillAccessPolicy.unrestricted(), arguments -> name, SkillKind.JAVA,
                CapabilityToolDescriptor.generic(canonical, name),
                new SkillSource(null, "testBean", name + "()", null));
    }

    private static YamlSkillDefinition yamlSkill(String name, List<String> allowed)
    {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName(name);
        manifest.setDescription(name);
        manifest.setModel("model");
        manifest.setAllowedSkills(allowed.stream()
                .map(child -> new YamlSkillManifest.AllowedSkillManifest("default:" + child, null, null, null)).toList());
        byte[] yaml = ("name: " + name + "\ndescription: " + name + "\nmodel: model\n")
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayResource resource = new ByteArrayResource(yaml, name + ".yaml")
        {
            @Override public String getFilename() { return name + ".yaml"; }
        };
        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", resource, manifest,
                new EffectiveSkillExecutionConfiguration("model", "connection", AiDriver.OPENAI,
                        "provider-model", "medium"));
    }

}
