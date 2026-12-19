package ai.loomspan.internal.vfs;
import ai.loomspan.api.ResourceWriter;

import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.runtime.input.SkillInputContract;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefResolverTest {
    @Test void unavailableMarkedCallableReferenceReportsEscapedNestedPath() {
        var failure = new IllegalArgumentException("Unknown ref");
        var resolver = new DefaultRefResolver((LookupOnlyFileSystem) (session, ref) -> { throw failure; });
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("missing", "default:entry", 2);
        var schema = new ai.loomspan.internal.schema.StandardSchemaCompiler().compile("""
                {"type":"object","properties":{"a/b":{"type":"array","items":{"type":"string","x-loomspan-resource":true}}}}
                """, ai.loomspan.internal.schema.StandardSchemaCompiler.Role.INPUT,
                ai.loomspan.internal.schema.StandardSchemaCompiler.Origin.GENERATED);
        var contract = new SkillInputContract(SkillInputContract.SkillInputContractKind.JAVA_REFLECTED, schema);
        assertThatThrownBy(() -> resolver.resolveArguments(Map.of("a/b", List.of("ref://missing")), session, contract))
                .hasMessageContaining("/a~1b/0").hasCause(failure);
    }
    @Test void genericExecutorPreparationKeepsDirectHostValuesWithoutRegistration() {
        var source = new ByteArrayResource(new byte[]{1});
        var resolver = new DefaultRefResolver((LookupOnlyFileSystem) (session, ref) -> source);
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create("generic-host", "default:entry", 2);
        for (boolean transformed : List.of(false, true))
            assertThat(resolver.prepareExecutorInput(Map.of("host", source), session, SkillInputContract.genericObject(), transformed).get("host")).isSameAs(source);
    }
    @FunctionalInterface
    private interface LookupOnlyFileSystem extends VirtualFileSystem {
        @Override default StoredResource register(LoomspanSession session, org.springframework.core.io.Resource source, String fieldPath) { throw new UnsupportedOperationException(); }
        @Override default StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) {
            throw new UnsupportedOperationException("Lookup fixture");
        }
    }

    @Test
    void resolvesOnlyExactRefStrings() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-1", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) ->
                new ByteArrayResource(("resolved:" + ref.raw()).getBytes(StandardCharsets.UTF_8)));

        assertThat(readResource(resolver.resolveArgument("ref://artifacts/abc123", session)))
                .isEqualTo("resolved:ref://artifacts/abc123");
        assertThat(resolver.resolveArgument("prefix ref://artifacts/abc123", session))
                .isEqualTo("prefix ref://artifacts/abc123");
        assertThat(resolver.resolveArgument("ref://artifacts/abc123 trailing", session))
                .isEqualTo("ref://artifacts/abc123 trailing");
        assertThat(resolver.resolveArgument(" ref://artifacts/abc123", session))
                .isEqualTo(" ref://artifacts/abc123");
        assertThat(resolver.resolveArgument("hello", session)).isEqualTo("hello");
        assertThat(resolver.resolveArgument("ref://a\u00a0b", session)).isEqualTo("ref://a\u00a0b");
        assertThat(resolver.resolveArgument(42, session)).isEqualTo(42);
    }

    @Test
    void resolvesExactRefStringsInsideNestedMapsAndLists() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-1", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) ->
                new ByteArrayResource(("resolved:" + ref.raw()).getBytes(StandardCharsets.UTF_8)));

        Map<String, Object> resolved = resolver.resolveArguments(Map.of(
                "direct", "ref://artifacts/root.txt",
                "nested", Map.of(
                        "list", List.of(
                                "hello",
                                "ref://artifacts/child.txt",
                                Map.of("deep", "ref://artifacts/deep.txt")),
                        "unchanged", "prefix ref://artifacts/not-a-ref"),
                "array", new Object[]{"ref://artifacts/array.txt", 42}), session, SkillInputContract.genericObject());

        assertThat(readResource(resolved.get("direct"))).isEqualTo("resolved:ref://artifacts/root.txt");
        assertThat(readNestedResources(resolved.get("nested"))).isEqualTo(Map.of(
                "list", List.of(
                        "hello",
                        "resolved:ref://artifacts/child.txt",
                        Map.of("deep", "resolved:ref://artifacts/deep.txt")),
                "unchanged", "prefix ref://artifacts/not-a-ref"));
        assertThat(readNestedResources(resolved.get("array"))).isEqualTo(List.of("resolved:ref://artifacts/array.txt", 42));
    }

    @Test
    void preservesBinaryResourcePayloadsForLaterConsumers() throws Exception {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-binary", "test.entry", 2);
        byte[] expected = new byte[]{0x00, 0x01, (byte) 0xFE, (byte) 0xFF, 0x41};
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) -> new ByteArrayResource(expected));

        Object resolved = resolver.resolveArgument("ref://artifacts/raw.bin", session);

        assertThat(resolved).isInstanceOf(Resource.class);
        try (InputStream stream = ((Resource) resolved).getInputStream()) {
            assertThat(StreamUtils.copyToByteArray(stream)).containsExactly(expected);
        }
    }

    @Test
    void leavesNonLeafContainersUntouchedWhenNoExactRefLeafExists() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-nonleaf", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) ->
                new ByteArrayResource(("resolved:" + ref.raw()).getBytes(StandardCharsets.UTF_8)));

        Map<String, Object> resolved = resolver.resolveArguments(Map.of(
                "prefixed", "see ref://artifacts/not-exact",
                "nested", Map.of(
                        "spaced", "ref://artifacts/not exact",
                        "list", List.of("hello", "suffix ref://artifacts/nope")),
                "array", new Object[]{" ref://artifacts/nope", "ref://artifacts/real.txt "}), session,
                SkillInputContract.genericObject());

        assertThat(resolved).isEqualTo(Map.of(
                "prefixed", "see ref://artifacts/not-exact",
                "nested", Map.of(
                        "spaced", "ref://artifacts/not exact",
                        "list", List.of("hello", "suffix ref://artifacts/nope")),
                "array", List.of(" ref://artifacts/nope", "ref://artifacts/real.txt ")));
    }

    @Test
    void propagatesUnderlyingResolutionFailures() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-errors", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) -> {
            throw new IllegalArgumentException("Unknown ref '" + ref.raw() + "'");
        });

        assertThatThrownBy(() -> resolver.resolveArgument("ref://artifacts/missing.txt", session))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown ref");
    }

    @Test
    void exactRefLeavesDelegateWithoutDuplicateExistenceChecks() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-1", "test.entry", 2);
        Resource resource = new ByteArrayResource("resolved".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public boolean exists() {
                throw new AssertionError("DefaultRefResolver should not check resource existence");
            }
        };
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) -> resource);

        Object resolved = resolver.resolveArgument("ref://artifacts/root.txt", session);

        assertThat(resolved).isSameAs(resource);
    }

    @Test
    void nestedContainersStillResolveToResourceLeaves() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-nested", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) ->
                new ByteArrayResource(("resolved:" + ref.relativePath()).getBytes(StandardCharsets.UTF_8)));

        Map<String, Object> resolved = resolver.resolveArguments(Map.of(
                "nested", Map.of(
                        "list", List.of(
                                "ref://artifacts/child.txt",
                                Map.of("deep", "ref://artifacts/deep.txt"))),
                "array", new Object[]{"ref://artifacts/array.txt"}), session, SkillInputContract.genericObject());

        assertThat(readNestedResources(resolved)).isEqualTo(Map.of(
                "nested", Map.of(
                        "list", List.of(
                                "resolved:artifacts/child.txt",
                                Map.of("deep", "resolved:artifacts/deep.txt"))),
                "array", List.of("resolved:artifacts/array.txt")));
    }

    @Test
    void contractBackedResolutionPreservesRefStringsOutsideDedicatedRefNodes() {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId(
                "session-contract", "test.entry", 2);
        DefaultRefResolver resolver = new DefaultRefResolver((LookupOnlyFileSystem) (ignoredSession, ref) ->
                new ByteArrayResource(("resolved:" + ref.relativePath()).getBytes(StandardCharsets.UTF_8)));
        SkillInputContract contract = new SkillInputContractResolver().resolveFromToolSchema("""
                {
                  "type": "object",
                  "properties": {
                    "value": {},
                    "options": {
                      "type": "array",
                      "items": {
                        "type": "object",
                        "additionalProperties": {}
                      }
                    },
                    "payload": {
                      "type": "string",
                      "x-loomspan-resource": true
                    }
                  },
                  "additionalProperties": false
                }
                """);

        Map<String, Object> resolved = resolver.resolveArguments(Map.of(
                "value", "ref://artifacts/missing-value.txt",
                "options", List.of(Map.of("identifier", "ref://artifacts/missing-option.txt")),
                "payload", "ref://artifacts/payload.txt"), session, contract);

        assertThat(resolved.get("value")).isEqualTo("ref://artifacts/missing-value.txt");
        assertThat(resolved.get("options")).isEqualTo(
                List.of(Map.of("identifier", "ref://artifacts/missing-option.txt")));
        assertThat(readResource(resolved.get("payload"))).isEqualTo("resolved:artifacts/payload.txt");
    }

    private Object readNestedResources(Object value) {
        if (value instanceof Resource) {
            return readResource(value);
        }
        if (value instanceof Map<?, ?> map) {
            java.util.LinkedHashMap<Object, Object> converted = new java.util.LinkedHashMap<>();
            map.forEach((key, nested) -> converted.put(key, readNestedResources(nested)));
            return converted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(this::readNestedResources).toList();
        }
        return value;
    }

    private String readResource(Object value) {
        assertThat(value).isInstanceOf(Resource.class);
        try {
            return StreamUtils.copyToString(((Resource) value).getInputStream(), StandardCharsets.UTF_8);
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
