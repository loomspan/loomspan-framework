package ai.loomspan.internal.core;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import ai.loomspan.api.SkillMethod;
import ai.loomspan.internal.runtime.input.SkillInputContract;
import ai.loomspan.internal.schema.StandardSchemaCompiler;
import org.junit.jupiter.api.Test;
import ai.loomspan.api.SkillParam;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SkillMethodBeanPostProcessorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final StaticListableBeanFactory beanFactory = new StaticListableBeanFactory();

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"return", "invoke-failure", "binding-failure"})
    void managedBindingReadersExpireOnEveryExit(String mode, @org.junit.jupiter.api.io.TempDir java.nio.file.Path root) throws Exception
    {
        var registry = new DeclarationRegistry();
        var bean = new ManagedStreamBean();
        bean.fail = mode.equals("invoke-failure");
        process(processor(registry), bean, "managedStream");
        var session = TestLoomspanSessions.withId("binding-resources", "default:entry", 2);
        var vfs = new ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem(root);
        var opened = new java.util.concurrent.atomic.AtomicReference<InputStream>();
        TestExecutionBindings.callWithSession(session, () -> {
            var stored = vfs.create(session, "file", null, output -> output.write(1));
            Resource input = new org.springframework.core.io.AbstractResource() {
                @Override public String getDescription() { return "managed input"; }
                @Override public InputStream getInputStream() throws IOException {
                    var stream = stored.getInputStream(); opened.set(stream); return stream;
                }
            };
            var arguments = Map.<String, Object>of("payload", input,
                    "count", mode.equals("binding-failure") ? "invalid-integer" : 1);
            var invoker = registry.getCapability("default:managed-stream").invoker();
            if (mode.equals("return")) assertThat(invoker.invoke(arguments)).isEqualTo("result");
            else assertThatThrownBy(() -> invoker.invoke(arguments)).isInstanceOf(RuntimeException.class);
            assertThat(opened.get()).isNotNull();
            assertThatThrownBy(opened.get()::read).isInstanceOf(IOException.class);
            // Closing a binding reader does not expire the enclosing invocation's handle.
            try (var independent = stored.getInputStream()) { assertThat(independent.read()).isEqualTo(1); }
            return null;
        });
    }

    static class ManagedStreamBean {
        boolean fail;
        @SkillMethod(name = "managed-stream", description = "Managed input")
        String managed(InputStream payload, int count) {
            if (fail) throw new IllegalStateException("invoke failure");
            return "result";
        }
    }

    @Test
    void preservesExactStringResult() {
        var registry = new DeclarationRegistry();
        var processor = processor(registry);
        process(processor, new ExactTextBean(), "exactText");
        assertThat(registry.getCapability("default:exact-text").invoker().invoke(Map.of()))
                .isEqualTo("  text\n");
    }

    static class ExactTextBean {
        @SkillMethod(name = "exact-text", description = "Exact text")
        public String exactText() { return "  text\n"; }
    }

    @Test
    void registersAnnotatedMethodAsCallableSkill() {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new RegistrationBean(), "registrationBean");

        CapabilityMetadata metadata = registry.getCapability("default:declared-operation");
        assertThat(metadata).isNotNull();
        assertThat(metadata.name()).isEqualTo("default:declared-operation");
        assertThat(metadata.description()).isEqualTo("Test desc");
        assertThat(registry.getCapability("nonSkillOperation")).isNull();
        assertThat(registry.getAllCapabilities()).hasSize(1);
    }

    @Test
    void registersDifferentlyNamedAnnotatedMethodsOnOneBean() {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new MultipleMethodsBean(), "multipleMethodsBean");

        assertThat(registry.getAllCapabilities())
                .extracting(CapabilityMetadata::name)
                .containsExactlyInAnyOrder("default:first", "default:second");
    }

    @Test
    void inheritedSkillUsesSpringDeclaringClassPolicySemantics()
    {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext())
        {
            context.register(InheritedSecurity.class);
            context.registerBean(SecuredSubclass.class);
            context.refresh();
            var registry = new DeclarationRegistry();
            process(processor(registry), context.getBean(SecuredSubclass.class), "securedSubclass");
            // Spring searches the inherited method's declaring class, not a subclass that does not override it.
            assertThat(registry.getCapability("default:inherited").accessPolicy())
                    .isEqualTo(ai.loomspan.internal.security.SkillAccessPolicy.unrestricted());
            try (var ignored = new ai.loomspan.internal.security.ScopedAuthentication(null).open(null))
            {
                assertThat(context.getBean(SecuredSubclass.class).inherited()).isEqualTo("ok");
            }
        }
    }

    static class InheritedSkill
    {
        @SkillMethod(description = "Inherited skill") public String inherited() { return "ok"; }
    }

    @jakarta.annotation.security.RolesAllowed("READ")
    static class SecuredSubclass extends InheritedSkill { }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity(jsr250Enabled = true, proxyTargetClass = true)
    static class InheritedSecurity { }

    @Test
    void rejectsDefaultNamedOverloads() {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                process(processor, new OverloadedMethodsBean(), "overloadedMethodsBean"))
                .isInstanceOf(CapabilityCollisionException.class)
                .hasMessageContaining("overloadedMethodsBean")
                .hasMessageContaining("lookup")
                .hasMessageContaining("already registered")
                .hasMessageContaining("conflicting declaration");
    }

    @Test
    void invokesCapabilityUsingEnvelopeMap() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new InvocationBean(), "invocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:combine-values");
        Method method = getDeclaredMethod(InvocationBean.class, "combineValues", String.class, Boolean.class);
        Map<String, Object> arguments = Map.of(
                method.getParameters()[0].getName(), "alpha",
                method.getParameters()[1].getName(), true);

        Object rawResult = metadata.invoker().invoke(arguments);

        assertThat(rawResult).isInstanceOf(String.class);
        assertThat(rawResult).isEqualTo("alpha:true");
    }

    @Test
    void handlesMissingOptionalParameterWithoutCrashing() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new OptionalInvocationBean(), "optionalInvocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:optional-values");
        Method method = getDeclaredMethod(OptionalInvocationBean.class, "optionalValues", String.class, String.class);
        Map<String, Object> arguments = Map.of(method.getParameters()[0].getName(), "base");

        Object rawResult = metadata.invoker().invoke(arguments);

        assertThat(rawResult).isInstanceOf(String.class);
        assertThat(rawResult).isEqualTo("base:default");
    }

    @Test
    void publishesDescriptionsAndBindsUnconstrainedReflectedInputs() throws JacksonException
    {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);
        process(processor, new UnconstrainedInvocationBean(), "unconstrainedInvocationBean");

        CapabilityMetadata target = registry.getCapability("default:accept-values");
        Method method = getDeclaredMethod(UnconstrainedInvocationBean.class, "acceptValues", Object.class, List.class);
        String valueName = method.getParameters()[0].getName();
        String optionsName = method.getParameters()[1].getName();
        tools.jackson.databind.JsonNode schema = objectMapper.readTree(target.tool().inputSchema());

        assertThat(schema.path("properties").path(valueName).has("type")).isFalse();
        assertThat(schema.path("properties").path(valueName).path("description").asText())
                .isEqualTo("Any JSON-compatible value");
        assertThat(schema.path("required").size()).isEqualTo(1);
        assertThat(schema.path("required").get(0).asText()).isEqualTo(optionsName);
        assertThat(target.inputContract().schema().tree().path("properties").path(valueName).has("type")).isFalse();
        assertThat(target.inputContract().schema().tree().path("properties").path(optionsName)
                .path("items").path("additionalProperties").isEmpty()).isTrue();

        Map<String, Object> arguments = Map.of(
                valueName, List.of("alpha", 2, true),
                optionsName, List.of(Map.of("operator", "Northeast Regional", "price", 69.0)));
        tools.jackson.databind.JsonNode result = objectMapper.readTree((String) target.invoker().invoke(arguments));
        assertThat(result.path("value").get(1).isIntegralNumber()).isTrue();
        assertThat(result.path("options").get(0).path("operator").asText()).isEqualTo("Northeast Regional");
        assertThat(result.path("options").get(0).path("price").isFloatingPointNumber()).isTrue();
    }

    @Test
    void rejectsOptionalPrimitiveParameterDuringSkillDiscovery()
    {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                process(processor, new OptionalPrimitiveBean(), "optionalPrimitiveBean"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Invalid @SkillParam contract")
                .hasMessageContaining("optionalPrimitiveBean")
                .hasMessageContaining("optionalCount")
                .hasMessageContaining("required=false")
                .hasMessageContaining("primitive int")
                .hasMessageContaining("boxed type");
        assertThat(registry.getAllCapabilities()).isEmpty();
    }

    @Test
    void propagatesBusinessWrapperAndItsDiagnosticCause() {
        var registry = new DeclarationRegistry();
        var processor = processor(registry);
        process(processor, new ThrowingInvocationBean(), "throwingInvocationBean");
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                registry.getCapability("default:throwing-operation").invoker().invoke(Map.of()))
                .isInstanceOf(IllegalStateException.class).hasMessage("wrapper")
                .hasCauseInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsResourceBackedRefsIntoStringParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new RefStringInvocationBean(), "refStringInvocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:read-ref-as-string");
        Method method = getDeclaredMethod(RefStringInvocationBean.class, "readRefAsString", String.class);
        TrackingResource resource = new TrackingResource("hello text".getBytes(StandardCharsets.UTF_8), false);
        Object rawResult = metadata.invoker().invoke(Map.of(
                method.getParameters()[0].getName(),
                resource));

        assertThat(rawResult).isEqualTo("hello text");
        assertThat(resource.closeCount).isEqualTo(1);
    }

    @Test
    void readsResourceBackedRefsIntoByteArrayParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new RefBytesInvocationBean(), "refBytesInvocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:read-ref-as-bytes");
        Method method = getDeclaredMethod(RefBytesInvocationBean.class, "readRefAsBytes", byte[].class);
        TrackingResource resource = new TrackingResource(new byte[]{0x01, 0x02, 0x03}, false);
        Object rawResult = metadata.invoker().invoke(Map.of(
                method.getParameters()[0].getName(),
                resource));

        assertThat(rawResult).isEqualTo("010203");
        assertThat(resource.closeCount).isEqualTo(1);
    }

    @Test
    void closesEagerConversionStreamsWhenReadingFails() {
        var registry = new DeclarationRegistry();
        var processor = processor(registry);
        process(processor, new RefStringInvocationBean(), "textBean");
        process(processor, new RefBytesInvocationBean(), "bytesBean");
        process(processor, new NestedRecordInvocationBean(), "nestedBean");

        for (String capability : List.of("default:read-ref-as-string", "default:read-ref-as-bytes",
                "default:read-nested-record")) {
            var resource = new TrackingResource(new byte[]{1}, true);
            Object payload = capability.equals("default:read-nested-record")
                    ? Map.of("document", Map.of("title", "title", "attachments", List.of(resource)))
                    : resource;
            org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                    registry.getCapability(capability).invoker().invoke(Map.of("payload", payload)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasCause(resource.readFailure);
            assertThat(resource.closeCount).as(capability).isEqualTo(1);
        }
    }

    private static final class TrackingResource extends ByteArrayResource {
        private final boolean failRead;
        private final IOException readFailure = new IOException("fixture read failure");
        private int closeCount;

        private TrackingResource(byte[] bytes, boolean failRead) {
            super(bytes);
            this.failRead = failRead;
        }

        @Override
        public InputStream getInputStream() throws IOException {
            return new java.io.FilterInputStream(super.getInputStream()) {
                @Override
                public int read() throws IOException {
                    if (failRead) throw readFailure;
                    return super.read();
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    if (failRead) throw readFailure;
                    return super.read(bytes, offset, length);
                }

                @Override
                public void close() throws IOException {
                    closeCount++;
                    super.close();
                }
            };
        }
    }

    @Test
    void passesResourceBackedRefsThroughResourceAndInputStreamParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new RefResourceInvocationBean(), "refResourceInvocationBean");
        process(processor, new RefStreamInvocationBean(), "refStreamInvocationBean");

        CapabilityMetadata resourceMetadata = registry.getCapability("default:read-ref-as-resource");
        CapabilityMetadata streamMetadata = registry.getCapability("default:read-ref-as-stream");
        Method resourceMethod = getDeclaredMethod(RefResourceInvocationBean.class, "readRefAsResource", Resource.class);
        Method streamMethod = getDeclaredMethod(RefStreamInvocationBean.class, "readRefAsStream", InputStream.class);

        Object resourceResult = resourceMetadata.invoker().invoke(Map.of(
                resourceMethod.getParameters()[0].getName(),
                new ByteArrayResource("hello resource".getBytes(StandardCharsets.UTF_8))));
        Object streamResult = streamMetadata.invoker().invoke(Map.of(
                streamMethod.getParameters()[0].getName(),
                new ByteArrayResource("hello stream".getBytes(StandardCharsets.UTF_8))));

        assertThat(resourceResult).isEqualTo("hello resource");
        assertThat(streamResult).isEqualTo("hello stream");
    }

    @Test
    void publishesRefFriendlyInputSchemasForRefCapableParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new RefBytesInvocationBean(), "refBytesInvocationBean");
        process(processor, new RefResourceInvocationBean(), "refResourceInvocationBean");
        process(processor, new RefStreamInvocationBean(), "refStreamInvocationBean");
        process(processor, new NestedRecordInvocationBean(), "nestedRecordInvocationBean");

        assertThat(readPayloadPropertyType(registry.getCapability("default:read-ref-as-bytes"))).isEqualTo("string");
        assertThat(readPayloadPropertyType(registry.getCapability("default:read-ref-as-resource"))).isEqualTo("string");
        assertThat(readPayloadPropertyType(registry.getCapability("default:read-ref-as-stream"))).isEqualTo("string");
        assertThat(readNestedAttachmentItemType(registry.getCapability("default:read-nested-record"))).isEqualTo("string");
        assertThat(readPayloadPropertyRefMarker(registry.getCapability("default:read-ref-as-bytes"))).isTrue();
        assertThat(readPayloadPropertyRefMarker(registry.getCapability("default:read-ref-as-resource"))).isTrue();
        assertThat(readPayloadPropertyRefMarker(registry.getCapability("default:read-ref-as-stream"))).isTrue();
        assertThat(readNestedAttachmentItemRefMarker(registry.getCapability("default:read-nested-record"))).isTrue();
    }

    @Test
    void materializesNestedResourceLeavesInsideTypedRecordParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new NestedRecordInvocationBean(), "nestedRecordInvocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:read-nested-record");
        Method method = getDeclaredMethod(NestedRecordInvocationBean.class, "readNestedRecord", NestedPayload.class);
        var title = new TrackingResource("hello title".getBytes(StandardCharsets.UTF_8), false);
        var first = new TrackingResource(new byte[]{0x01, 0x02}, false);
        var second = new TrackingResource(new byte[]{0x0A, 0x0B}, false);
        Object rawResult = metadata.invoker().invoke(Map.of(
                method.getParameters()[0].getName(),
                Map.of(
                        "document", Map.of(
                                "title", title,
                                "attachments", List.of(first, second)))));

        assertThat(rawResult).isEqualTo("hello title|0102,0a0b");
        assertThat(List.of(title.closeCount, first.closeCount, second.closeCount)).containsExactly(1, 1, 1);
    }

    @Test
    void materializesResourceLeavesInsideTypedCollectionParameters() throws JacksonException {
        DeclarationRegistry registry = new DeclarationRegistry();
        SkillMethodBeanPostProcessor processor = processor(registry);

        process(processor, new TypedCollectionInvocationBean(), "typedCollectionInvocationBean");

        CapabilityMetadata metadata = registry.getCapability("default:read-typed-collection");
        Method method = getDeclaredMethod(TypedCollectionInvocationBean.class, "readTypedCollection", List.class);
        Object rawResult = metadata.invoker().invoke(Map.of(
                method.getParameters()[0].getName(),
                List.of(
                        new ByteArrayResource("alpha".getBytes(StandardCharsets.UTF_8)),
                        new ByteArrayResource("beta".getBytes(StandardCharsets.UTF_8)),
                        new ByteArrayResource("gamma".getBytes(StandardCharsets.UTF_8)))));

        assertThat(rawResult).isEqualTo("alpha|beta|gamma");
    }

    @Test
    void preservesObjectValuedAdditionalPropertiesWhenResolvingInputContracts() {
        SkillInputContract contract = authoredContract("""
                {
                  "type": "object",
                  "properties": {
                    "payload": {
                      "type": "object",
                      "additionalProperties": {
                        "type": "string"
                      }
                    }
                  },
                  "required": ["payload"],
                  "additionalProperties": false
                }
                """);

        assertThat(contract.schema().tree().path("properties").path("payload").get("additionalProperties")).isNotNull();
        assertThat(contract.schema().tree().path("properties").path("payload").get("additionalProperties").path("type").asText()).isEqualTo("string");
        assertThat(contract.isGeneric()).isFalse();
    }

    @Test
    void treatsStrictEmptyObjectSchemaAsConcreteContract() {
        SkillInputContract contract = authoredContract("""
                {
                  "type": "object",
                  "additionalProperties": false
                }
                """);

        assertThat(contract.isGeneric()).isFalse();
        assertThat(contract.schema().tree().path("additionalProperties").asBoolean()).isFalse();
    }

    @Test void registersPortablePairsInIndependentIndexes() {
        var registry = new DeclarationRegistry();
        var processor = processor(registry);
        process(processor, new PortableBean(), "portable");
        assertThat(processor.capabilities()).extracting(CapabilityMetadata::name).containsExactlyInAnyOrder(
                "default:search", "default:empty", "order-support:lookup-3pl", "other:lookup-3pl", "a-b:c", "a:b-c");
        assertThat(processor.executors()).extracting(value -> value.identity().toString()).containsExactlyInAnyOrder(
                "default:execute", "default:empty", "order-support:lookup-3pl", "other:lookup-3pl", "a-b:c", "a:b-c");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> process(processor, new DuplicateCallable(), "duplicate"))
                .isInstanceOf(CapabilityCollisionException.class).hasMessageContaining("portable", "duplicate", "order-support:lookup-3pl");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> process(processor, new DuplicateExecutor(), "duplicateExecutor"))
                .isInstanceOf(CapabilityCollisionException.class).hasMessageContaining("portable", "duplicateExecutor", "order-support:lookup-3pl");
    }
    @Test void invalidJavaNamesIdentifyMethodAndCorrection() {
        for (Object bean : List.of(new BadCallable(), new BadExecutor(), new PaddedCallable(), new PaddedExecutor(), new BadOwnerCallable(), new BadOwnerExecutor())) {
            var processor = processor(new DeclarationRegistry());
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> process(processor, bean, "invalidBean"))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("invalidBean", "annotation name", "rename the Java method", "namespace");
        }
    }
    @Test void callableAndExecutorUseTheSamePairLengthLimit() {
        var processor = processor(new DeclarationRegistry());
        process(processor, new AcceptedLimits(), "accepted");
        assertThat(processor.capabilities().getFirst().identity().localName()).hasSize(49);
        assertThat(processor.executors().getFirst().identity().localName()).hasSize(49);
        for (Object bean : List.of(new OversizedCallable(), new OversizedExecutor())) {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> process(processor, bean, "oversized"))
                    .hasMessageContaining("length 65", "limit 64", "oversized");
        }
    }
    static class PortableBean {
        @SkillMethod(description="default") String search() { return "ok"; }
        @SkillMethod(name="", description="empty") String empty() { return "ok"; }
        @SkillMethod(namespace="order-support", name="lookup-3pl", description="explicit") String findOrder() { return "ok"; }
        @SkillMethod(namespace="other", name="lookup-3pl", description="other") String other() { return "ok"; }
        @SkillMethod(namespace="a-b", name="c", description="first") String firstPair() { return "ok"; }
        @SkillMethod(namespace="a", name="b-c", description="second") String secondPair() { return "ok"; }
        @ai.loomspan.api.SkillExecutor String execute(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
        @ai.loomspan.api.SkillExecutor(name="") String empty(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
        @ai.loomspan.api.SkillExecutor(namespace="order-support", name="lookup-3pl") String executeOrder(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
        @ai.loomspan.api.SkillExecutor(namespace="other", name="lookup-3pl") String executeOther(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
        @ai.loomspan.api.SkillExecutor(namespace="a-b", name="c") String executeFirst(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
        @ai.loomspan.api.SkillExecutor(namespace="a", name="b-c") String executeSecond(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
    }
    static class DuplicateCallable {
        @SkillMethod(namespace="order-support", name="lookup-3pl", description="duplicate") String duplicate() { return "ok"; }
    }
    static class DuplicateExecutor {
        @ai.loomspan.api.SkillExecutor(namespace="order-support", name="lookup-3pl") String duplicate(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
    }
    static class BadCallable { @SkillMethod(description="bad") String findOrder() { return "ok"; } }
    static class BadExecutor { @ai.loomspan.api.SkillExecutor String findOrder(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; } }
    static class PaddedCallable { @SkillMethod(name=" lookup ", description="bad") String lookup() { return "ok"; } }
    static class PaddedExecutor { @ai.loomspan.api.SkillExecutor(name=" lookup ") String lookup(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; } }
    static class BadOwnerCallable { @SkillMethod(namespace="Orders", description="bad") String lookup() { return "ok"; } }
    static class BadOwnerExecutor { @ai.loomspan.api.SkillExecutor(namespace="Orders") String lookup(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; } }
    static final String LIMIT_49 = "sssssssssssssssssssssssssssssssssssssssssssssssss";
    static final String LIMIT_50 = LIMIT_49 + "s";
    static class AcceptedLimits {
        @SkillMethod(namespace="order-support", name=LIMIT_49, description="accepted") String callable() { return "ok"; }
        @ai.loomspan.api.SkillExecutor(namespace="order-support", name=LIMIT_49) String executor(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; }
    }
    static class OversizedCallable { @SkillMethod(namespace="order-support", name=LIMIT_50, description="bad") String callable() { return "ok"; } }
    static class OversizedExecutor { @ai.loomspan.api.SkillExecutor(namespace="order-support", name=LIMIT_50) String executor(ai.loomspan.api.extensions.v1.SkillExecutorInvocation invocation) { return "ok"; } }
    // Read the real producer directly; no catalog/runtime replacement is used by these declaration tests.
    private static final class DeclarationRegistry {
        private SkillMethodBeanPostProcessor processor;
        void bind(SkillMethodBeanPostProcessor value) { processor = value; }
        List<CapabilityMetadata> getAllCapabilities() { return processor.capabilities(); }
        CapabilityMetadata getCapability(String name) {
            return processor.capabilities().stream().filter(capability -> capability.name().equals(name)).findFirst().orElse(null);
        }
    }
    private SkillInputContract authoredContract(String schema) {
        return new SkillInputContract(SkillInputContract.SkillInputContractKind.YAML_EXPLICIT,
                new StandardSchemaCompiler().compile(schema, StandardSchemaCompiler.Role.INPUT, StandardSchemaCompiler.Origin.AUTHORED));
    }

    private SkillMethodBeanPostProcessor processor(DeclarationRegistry registry) {
        SkillMethodBeanPostProcessor processor = new SkillMethodBeanPostProcessor();
        registry.bind(processor);
        processor.setBeanFactory(beanFactory);
        return processor;
    }

    private void process(SkillMethodBeanPostProcessor processor, Object bean, String beanName) {
        beanFactory.addBean(beanName, bean);
        processor.postProcessAfterInitialization(bean, beanName);
    }

    private static Method getDeclaredMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        try {
            return type.getDeclaredMethod(name, parameterTypes);
        }
        catch (NoSuchMethodException ex) {
            throw new IllegalStateException("Test fixture method lookup failed", ex);
        }
    }

    static class RegistrationBean {

        @SkillMethod(name = "declared-operation", description = "Test desc")
        String declaredOperation() {
            return "ok";
        }

        void nonSkillOperation() {
        }
    }

    static class InvocationBean {

        @SkillMethod(name = "combine-values", description = "Combine values")
        String combineValues(String left, Boolean right) {
            return left + ":" + right;
        }
    }

    static class MultipleMethodsBean {
        @SkillMethod(description = "First")
        String first() { return "default-first"; }

        @SkillMethod(description = "Second")
        String second() { return "second"; }
    }

    static class OverloadedMethodsBean {
        @SkillMethod(description = "Lookup text")
        String lookup(String value) { return value; }

        @SkillMethod(description = "Lookup number")
        String lookup(long value) { return Long.toString(value); }

        @SkillMethod(description = "Unique")
        String unique() { return "unique"; }
    }

    static class OptionalInvocationBean {

        @SkillMethod(name = "optional-values", description = "Optional values")
        String optionalValues(String required, @SkillParam(required = false) String optional) {
            return required + ":" + (optional == null ? "default" : optional);
        }
    }

    static class OptionalPrimitiveBean {

        @SkillMethod(description = "Invalid optional primitive")
        String invalid(@SkillParam(required = false) int optionalCount) {
            return Integer.toString(optionalCount);
        }
    }

    static class ThrowingInvocationBean {

        @SkillMethod(name = "throwing-operation", description = "Throwing operation")
        String throwingOperation() {
            throw new IllegalStateException("wrapper", new IllegalArgumentException("boom"));
        }
    }

    static class RefStringInvocationBean {

        @SkillMethod(name = "read-ref-as-string", description = "Read ref as string")
        String readRefAsString(String payload) {
            return payload;
        }
    }

    static class RefBytesInvocationBean {

        @SkillMethod(name = "read-ref-as-bytes", description = "Read ref as bytes")
        String readRefAsBytes(byte[] payload) {
            StringBuilder builder = new StringBuilder();
            for (byte value : payload) {
                builder.append(String.format("%02x", value));
            }
            return builder.toString();
        }
    }

    static class RefResourceInvocationBean {

        @SkillMethod(name = "read-ref-as-resource", description = "Read ref as resource")
        String readRefAsResource(Resource payload) {
            try {
                return StreamUtils.copyToString(payload.getInputStream(), StandardCharsets.UTF_8);
            }
            catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    static class RefStreamInvocationBean {

        @SkillMethod(name = "read-ref-as-stream", description = "Read ref as stream")
        String readRefAsStream(InputStream payload) {
            try {
                return StreamUtils.copyToString(payload, StandardCharsets.UTF_8);
            }
            catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    static class NestedRecordInvocationBean {

        @SkillMethod(name = "read-nested-record", description = "Read nested record")
        String readNestedRecord(NestedPayload payload) {
            return payload.document().title() + "|" + payload.document().attachments().stream()
                    .map(bytes -> {
                        StringBuilder builder = new StringBuilder();
                        for (byte value : bytes) {
                            builder.append(String.format("%02x", value));
                        }
                        return builder.toString();
                    })
                    .reduce((left, right) -> left + "," + right)
                    .orElse("");
        }
    }

    static class TypedCollectionInvocationBean {

        @SkillMethod(name = "read-typed-collection", description = "Read typed collection")
        String readTypedCollection(List<String> payload) {
            return String.join("|", payload);
        }
    }

    static class UnconstrainedInvocationBean
    {
        @SkillMethod(name = "accept-values", description = "Accept unconstrained values")
        Map<String, Object> acceptValues(
                @SkillParam(description = "Any JSON-compatible value", required = false) Object value,
                @SkillParam(description = "Scalar-valued option maps") List<Map<String, Object>> options)
        {
            return Map.of("value", value, "options", options);
        }
    }

    record NestedPayload(NestedDocument document) {
    }

    record NestedDocument(String title, List<byte[]> attachments) {
    }

    private String readPayloadPropertyType(CapabilityMetadata metadata) throws JacksonException {
        return objectMapper.readTree(metadata.tool().inputSchema())
                .path("properties")
                .path("payload")
                .path("type")
                .asText();
    }

    private String readNestedAttachmentItemType(CapabilityMetadata metadata) throws JacksonException {
        return objectMapper.readTree(metadata.tool().inputSchema())
                .path("properties")
                .path("payload")
                .path("properties")
                .path("document")
                .path("properties")
                .path("attachments")
                .path("items")
                .path("type")
                .asText();
    }

    private boolean readPayloadPropertyRefMarker(CapabilityMetadata metadata) throws JacksonException {
        return objectMapper.readTree(metadata.tool().inputSchema())
                .path("properties")
                .path("payload")
                .path("x-loomspan-runtime-ref-capable")
                .asBoolean(false);
    }

    private boolean readNestedAttachmentItemRefMarker(CapabilityMetadata metadata) throws JacksonException {
        return objectMapper.readTree(metadata.tool().inputSchema())
                .path("properties")
                .path("payload")
                .path("properties")
                .path("document")
                .path("properties")
                .path("attachments")
                .path("items")
                .path("x-loomspan-runtime-ref-capable")
                .asBoolean(false);
    }

}
