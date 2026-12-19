package ai.loomspan.autoconfigure;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LoomspanPropertiesTest {
    @Test void resourcePropertiesBindIndependently() {
        var runner = new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class);
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var r=context.getBean(LoomspanProperties.class).getResources();
            assertThat(r.getDirectory()).isEqualTo(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"),"loomspan-vfs"));
            assertThat(r.getMaxResourceSize().toBytes()).isZero();
            assertThat(r.getMaxSessionSize().toBytes()).isZero();
            assertThat(r.getMaxEngineSize().toBytes()).isZero();
            assertThat(r.getMaxResourcesPerSession()).isZero();
        });
        for(String key : java.util.List.of("max-resource-size","max-session-size","max-engine-size","max-resources-per-session")) {
            runner.withPropertyValues("loomspan.resources."+key+"="+(key.equals("max-resources-per-session")?"2":"2KB")).run(context -> {
                assertThat(context).hasNotFailed();var r=context.getBean(LoomspanProperties.class).getResources();
                assertThat(r.getMaxResourceSize().toBytes()).isEqualTo(key.equals("max-resource-size")?2048:0);
                assertThat(r.getMaxSessionSize().toBytes()).isEqualTo(key.equals("max-session-size")?2048:0);
                assertThat(r.getMaxEngineSize().toBytes()).isEqualTo(key.equals("max-engine-size")?2048:0);
                assertThat(r.getMaxResourcesPerSession()).isEqualTo(key.equals("max-resources-per-session")?2:0);
            });
            runner.withPropertyValues("loomspan.resources."+key+"=-1").run(context ->
                assertThat(context.getStartupFailure()).rootCause().hasMessageContaining("loomspan.resources."+key));
        }
        runner.withPropertyValues("loomspan.resources.directory=custom-root", "loomspan.resources.max-resource-size=0",
            "loomspan.resources.max-session-size=0","loomspan.resources.max-engine-size=0","loomspan.resources.max-resources-per-session=0")
            .run(context -> assertThat(context.getBean(LoomspanProperties.class).getResources().getDirectory()).isEqualTo(java.nio.file.Path.of("custom-root")));
    }

    @Test
    void executionTraceDirectoryDefaultsAndBindsAsHostRoot() {
        var expected = java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "loomspan-traces");
        assertThat(new ExecutionTraceProperties().getDirectory()).isEqualTo(expected);
        var runner = new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class);
        runner.run(context -> assertThat(context.getBean(LoomspanProperties.class).getExecutionTrace().getDirectory())
                .isEqualTo(expected));
        var root = expected.resolve("host root with spaces");
        runner.withPropertyValues("loomspan.execution-trace.directory=" + root).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(LoomspanProperties.class).getExecutionTrace().getDirectory()).isEqualTo(root);
        });
        assertThatThrownBy(() -> new ExecutionTraceProperties().setDirectory(null))
                .isInstanceOf(NullPointerException.class);
    }


    @Test
    void startupLiteralsBindAndRetiredCredentialUrisNeverLoad() throws Exception
    {
        String json = "{\n  \"type\": \"service_account\"\n}\n";
        new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class)
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(
                        new org.springframework.core.env.MapPropertySource("literal-json", java.util.Map.of(
                                "loomspan.connections.vertex.gemini.credentials-json", json))))
                .withPropertyValues("loomspan.connections.key.driver=openai",
                        "loomspan.connections.key.api-key=demo-key", "loomspan.connections.key.headers[X-Region]=west",
                        "loomspan.connections.vertex.driver=gemini", "loomspan.connections.vertex.gemini.vertex-ai=true",
                        "loomspan.connections.vertex.gemini.project-id=project", "loomspan.connections.vertex.gemini.location=west")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    var connections = context.getBean(LoomspanProperties.class).getConnections();
                    assertThat(connections.get("key").getApiKey()).isEqualTo("demo-key");
                    assertThat(connections.get("key").getHeaders()).containsEntry("X-Region", "west");
                    assertThat(connections.get("vertex").getGemini().getCredentialsJson()).isEqualTo(json);
                });
        try (var server = new okhttp3.mockwebserver.MockWebServer())
        {
            server.start();
            for (String uri : java.util.List.of("file:unread-credential.json", server.url("/credentials").toString()))
            {
                var reads = new java.util.concurrent.atomic.AtomicInteger();
                var constructions = new java.util.concurrent.atomic.AtomicInteger();
                new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class)
                        .withInitializer(context -> context.addProtocolResolver((location, loader) -> {
                            if (!location.equals(uri)) return null;
                            reads.incrementAndGet();
                            throw new AssertionError("Credential resource access");
                        }))
                        .withBean("providerProbe", Object.class, () -> {
                            constructions.incrementAndGet();
                            return new Object();
                        }, definition -> definition.setDependsOn("loomspan-ai.loomspan.autoconfigure.LoomspanProperties"))
                        .withPropertyValues("loomspan.connections.vertex.driver=gemini",
                                "loomspan.connections.vertex.gemini.vertex-ai=true",
                                "loomspan.connections.vertex.gemini.project-id=project",
                                "loomspan.connections.vertex.gemini.location=west",
                                "loomspan.connections.vertex.gemini.credentials-uri=" + uri)
                        .run(context -> assertThat(context.getStartupFailure()).rootCause()
                                .hasMessageContaining("loomspan.connections.vertex.gemini.credentials-uri"));
                assertThat(reads).hasValue(0);
                assertThat(constructions).hasValue(0);
            }
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test void startupRejectsRemovedTypeSafeDriver() {
        new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class)
                .withPropertyValues("loomspan.connections.named.driver=typesafe", "loomspan.connections.named.api-key=fixture")
                .run(context -> assertThat(context.getStartupFailure()).isNotNull()
                        .hasStackTraceContaining("loomspan.connections.named.driver"));
    }

    @Test
    void requestTimeoutBindsAcrossSupportedDriversAndPreservesOmission()
    {
        var bindingRunner = new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class);
        for (String driver : java.util.List.of("openai", "anthropic", "gemini"))
            for (String value : java.util.List.of("1ms", "240s", "PT0.001S", "2147483647ms"))
                bindingRunner.withPropertyValues("loomspan.connections.named.driver=" + driver,
                        "loomspan.connections.named.api-key=fake-key",
                        "loomspan.connections.named.request-timeout=" + value).run(context -> {
                            assertThat(context).hasNotFailed();
                            assertThat(context.getBean(LoomspanProperties.class).getConnections().get("named")
                                    .getRequestTimeout()).isPositive();
                        });
        bindingRunner.withPropertyValues("loomspan.connections.named.driver=gemini",
                "loomspan.connections.named.gemini.vertex-ai=true",
                "loomspan.connections.named.gemini.project-id=project",
                "loomspan.connections.named.gemini.location=us-central1",
                "loomspan.connections.named.request-timeout=240s").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(LoomspanProperties.class).getConnections().get("named")
                            .getRequestTimeout()).isEqualTo(java.time.Duration.ofSeconds(240));
                });
        assertThat(new LoomspanProperties.ConnectionProperties().getRequestTimeout()).isNull();
    }

    @Test
    void invalidTimeoutStartupBindingReportsItsFullPath()
    {
        var bindingRunner = new ApplicationContextRunner().withUserConfiguration(TimeoutBinding.class);
        for (String value : java.util.List.of("0ms", "-1ms", "PT0.000999999S", "PT0.0015S",
                "2147483648ms", "PT9223372036854775807S", "malformed"))
            bindingRunner.withPropertyValues("loomspan.connections.named.driver=openai",
                    "loomspan.connections.named.api-key=credential-secret-sentinel",
                    "loomspan.connections.named.request-timeout=" + value).run(context ->
                    assertThat(context.getStartupFailure()).isNotNull()
                            .hasStackTraceContaining("loomspan.connections.named.request-timeout")
                            .hasMessageNotContaining("credential-secret-sentinel"));
        bindingRunner.withPropertyValues("loomspan.connections.named.driver=ollama",
                "loomspan.connections.named.base-url=http://localhost:11434/v1")
                .run(context -> assertThat(context.getStartupFailure()).isNotNull()
                        .hasStackTraceContaining("loomspan.connections.named.driver"));
    }

    @org.springframework.context.annotation.Configuration(proxyBeanMethods = false)
    @org.springframework.boot.context.properties.EnableConfigurationProperties(LoomspanProperties.class)
    static class TimeoutBinding {}

    @Test
    void rejectsInvalidRequestTimeoutBeforeLossyOrOverflowingConversion()
    {
        var connection = new LoomspanProperties.ConnectionProperties();
        connection.setDriver(AiDriver.OPENAI);
        connection.setApiKey("secret-sentinel");
        var properties = new LoomspanProperties();
        properties.setConnections(java.util.Map.of("named", connection));
        for (java.time.Duration value : java.util.List.of(java.time.Duration.ZERO,
                java.time.Duration.ofMillis(-1), java.time.Duration.ofNanos(999999),
                java.time.Duration.ofNanos(1500000), java.time.Duration.ofMillis(2147483648L),
                java.time.Duration.ofSeconds(Long.MAX_VALUE)))
        {
            connection.setRequestTimeout(value);
            assertThatThrownBy(properties::afterPropertiesSet)
                    .hasMessageContaining("loomspan.connections.named.request-timeout")
                    .hasMessageContaining("whole-millisecond").hasMessageNotContaining("secret-sentinel");
        }
    }

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    ConfigurationPropertiesAutoConfiguration.class,
                    ai.loomspan.autoconfigure.LoomspanJacksonAutoConfiguration.class,
                    LoomspanAutoConfiguration.class,
                    ai.loomspan.autoconfigure.LoomspanAiAutoConfiguration.class))
            .withPropertyValues("loomspan.skills.locations=classpath:/skills/none/**/*.yaml")
            .withInitializer(context -> {
                if (context.getEnvironment() instanceof StandardEnvironment env) {
                    env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
                }
            });

    @Test
    void bindsDisabledObservabilityDefaultsAndValidExternalizedValues()
    {
        contextRunner.run(context ->
        {
            LoomspanProperties.Observability value =
                    context.getBean(LoomspanProperties.class).getObservability();
            assertThat(value.isEnabled()).isFalse();
            assertThat(value.getCompletionGraceTtl()).isEqualTo(java.time.Duration.ofMinutes(15));
            assertThat(value.getTraceCatalogMetadataTtl()).isEqualTo(java.time.Duration.ofHours(24));
        });

        contextRunner.withPropertyValues(
                "loomspan.observability.enabled=false",
                "loomspan.observability.auth.api-key=secret-sentinel-value-that-is-long",
                "loomspan.observability.completion-grace-ttl=0s",
                "loomspan.observability.trace-catalog-metadata-ttl=2h")
                .run(context ->
                {
                    LoomspanProperties.Observability value =
                            context.getBean(LoomspanProperties.class).getObservability();
                    assertThat(value.getCompletionGraceTtl()).isZero();
                    assertThat(value.getTraceCatalogMetadataTtl()).isEqualTo(java.time.Duration.ofHours(2));
                    assertThat(value.toString()).doesNotContain("secret-sentinel");
                    assertThat(value.getAuth().toString()).doesNotContain("secret-sentinel");
                });
    }

    @Test
    void rejectsSseTuningPropertiesBecauseDeliveryLimitsAreFixed()
    {
        contextRunner
                .withPropertyValues("loomspan.observability.sse.pending=128")
                .run(context -> assertThat(context.getStartupFailure())
                        .isNotNull()
                        .rootCause()
                        .hasMessageContaining("loomspan.observability.sse.pending"));
    }

    @Test
    void bindsKnownUnifiedRootAndRejectsUnknownConnectionFields() {
        contextRunner
                .withPropertyValues(
                        "loomspan.session.max-depth=7",
                        "loomspan.connections.openai-main.driver=openai",
                        "loomspan.connections.openai-main.api-key=test-key",
                        "loomspan.connections.openrouter.driver=openai",
                        "loomspan.connections.openrouter.api-key=test-key-2",
                        "loomspan.models.fast.connection=openai-main",
                        "loomspan.models.fast.provider-model=gpt-fast",
                        "loomspan.models.routed.connection=openrouter",
                        "loomspan.models.routed.provider-model=gpt-routed")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    LoomspanProperties properties = context.getBean(LoomspanProperties.class);
                    assertThat(properties.getSession().getMaxDepth()).isEqualTo(7);
                    assertThat(properties.getConnections()).containsOnlyKeys("openai-main", "openrouter");
                    assertThat(properties.getModels()).containsOnlyKeys("fast", "routed");
                });

        contextRunner
                .withPropertyValues(
                        "loomspan.connections.primary.driver=openai",
                        "loomspan.connections.primary.api-key=test-key",
                        "loomspan.connections.primary.unknown-transport-field=value")
                .run(context -> assertThat(context.getStartupFailure())
                        .isNotNull()
                        .rootCause()
                        .hasMessageContaining("loomspan.connections.primary.unknown-transport-field"));
    }

    @Test
    void bindsSharedOpenAiConnectionAndProviderRetryDefaults()
    {
        contextRunner.withPropertyValues(
                "loomspan.connections.openrouter.driver=openai",
                "loomspan.connections.openrouter.api-key=test-key")
                .run(context ->
                {
                    assertThat(context).hasNotFailed();
                    LoomspanProperties properties = context.getBean(LoomspanProperties.class);
                    LoomspanProperties.ConnectionProperties connection = properties.getConnections().get("openrouter");
                    assertThat(connection.getProviderRetry().isEnabled()).isTrue();
                    assertThat(connection.getProviderRetry().getMaxAttempts()).isEqualTo(3);
                    assertThat(connection.getProviderRetry().getInitialBackoff()).isEqualTo(java.time.Duration.ofMillis(500));
                    assertThat(connection.getProviderRetry().getMultiplier()).isEqualTo(2.0d);
                    assertThat(connection.getProviderRetry().getMaxBackoff()).isEqualTo(java.time.Duration.ofSeconds(5));
                    assertThat(connection.getProviderRetry().getJitter()).isEqualTo(0.2d);
                    assertThat(properties.getSession().getQuotas().getMaxProviderAttempts()).isEqualTo(192);
                });
    }

    @Test
    void rejectsRemovedProviderFieldsWithTheirFullPaths()
    {
        for (String removed : java.util.List.of(
                "openai.compatibility-profile=openrouter",
                "openai.chat-" + "completions-path=/custom/chat/completions",
                "anthropic." + "completions-path=/custom/messages",
                "anthropic." + "version=2026-01-01",
                "anthropic." + "beta-version=test-beta")) {
            String driver = removed.startsWith("openai") ? "openai" : "anthropic";
            String fullPath = "loomspan.connections.removed." + removed.substring(0, removed.indexOf('='));
            contextRunner.withPropertyValues(
                    "loomspan.connections.removed.driver=" + driver,
                    "loomspan.connections.removed.api-key=test-key",
                    "loomspan.connections.removed." + removed)
                    .run(context -> assertThat(context.getStartupFailure())
                            .rootCause().hasMessageContaining(fullPath));
        }
    }

    @Test
    void rejectsRemovedProviderAndUnknownConnectionReferencesWithExactPaths() {
        contextRunner
                .withPropertyValues(
                        "loomspan.connections.primary.driver=openai",
                        "loomspan.connections.primary.api-key=test-key",
                        "loomspan.models.fast.provider=openai",
                        "loomspan.models.fast.connection=primary",
                        "loomspan.models.fast.provider-model=gpt-fast")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("loomspan.models.fast.provider"));

        contextRunner
                .withPropertyValues(
                        "loomspan.models.fast.connection=missing",
                        "loomspan.models.fast.provider-model=gpt-fast")
                .run(context -> assertThat(context.getStartupFailure()).rootCause()
                        .hasMessageContaining("loomspan.models.fast.connection")
                        .hasMessageNotContaining("test-key"));
    }

    @Test
    void validatesDriverSpecificFieldsAndRedactsSensitiveConnectionValues() {
        LoomspanProperties properties = new LoomspanProperties();
        LoomspanProperties.ConnectionProperties connection = new LoomspanProperties.ConnectionProperties();
        connection.setDriver(AiDriver.GEMINI);
        connection.setBaseUrl("https://secret-endpoint.example");
        connection.setApiKey("secret-api-key");
        connection.setHeaders(java.util.Map.of("X-Secret", "secret-header-value"));
        properties.setConnections(java.util.Map.of("local", connection));

        assertThatThrownBy(properties::afterPropertiesSet)
                .hasMessageContaining("loomspan.connections.local.base-url")
                .hasMessageNotContaining("secret-api-key")
                .hasMessageNotContaining("secret-header-value")
                .hasMessageNotContaining("secret-endpoint.example");

        connection.setBaseUrl(null);
        assertThatThrownBy(properties::afterPropertiesSet)
                .hasMessageContaining("loomspan.connections.local.headers")
                .hasMessageNotContaining("secret-header-value")
                .hasMessageNotContaining("secret-endpoint.example");
        assertThat(connection.toString())
                .doesNotContain("secret-api-key", "secret-header-value", "secret-endpoint.example");
    }

    @Test
    void rejectsCommonFieldsThatTheSelectedDriverDoesNotConsume() {
        LoomspanProperties.ConnectionProperties gemini = new LoomspanProperties.ConnectionProperties();
        gemini.setDriver(AiDriver.GEMINI);
        gemini.setApiKey("test-key");
        gemini.setBaseUrl("https://internal-gemini.example");

        LoomspanProperties geminiProperties = new LoomspanProperties();
        geminiProperties.setConnections(java.util.Map.of("internal", gemini));
        assertThatThrownBy(geminiProperties::afterPropertiesSet)
                .hasMessageContaining("loomspan.connections.internal.base-url")
                .hasMessageContaining("not supported for driver GEMINI")
                .hasMessageNotContaining("internal-gemini.example");
    }

    @Test
    void acceptsCommonHeadersOnlyForOpenAiAndAnthropic()
    {
        for (AiDriver driver : java.util.List.of(AiDriver.OPENAI, AiDriver.ANTHROPIC))
        {
            LoomspanProperties.ConnectionProperties connection = new LoomspanProperties.ConnectionProperties();
            connection.setDriver(driver);
            connection.setApiKey("test-key");
            connection.setHeaders(java.util.Map.of("X-Provider-Feature", "enabled"));

            LoomspanProperties properties = new LoomspanProperties();
            properties.setConnections(java.util.Map.of(driver.name().toLowerCase(), connection));
            assertThatCode(properties::afterPropertiesSet).doesNotThrowAnyException();
        }

        for (AiDriver driver : java.util.List.of(AiDriver.GEMINI))
        {
            LoomspanProperties.ConnectionProperties connection = new LoomspanProperties.ConnectionProperties();
            connection.setDriver(driver);
            connection.setHeaders(java.util.Map.of("X-Provider-Feature", "enabled"));
            connection.setApiKey("test-key");

            LoomspanProperties properties = new LoomspanProperties();
            properties.setConnections(java.util.Map.of(driver.name().toLowerCase(), connection));
            assertThatThrownBy(properties::afterPropertiesSet)
                    .hasMessageContaining(".headers")
                    .hasMessageContaining("only supported for drivers OPENAI and ANTHROPIC");
        }
    }

    @Test
    void validatesGeminiCredentialModesWithoutIgnoringTypedOptions() {
        LoomspanProperties.ConnectionProperties mixedMode = new LoomspanProperties.ConnectionProperties();
        mixedMode.setDriver(AiDriver.GEMINI);
        mixedMode.setApiKey("test-key");
        LoomspanProperties.GeminiOptions vertex = new LoomspanProperties.GeminiOptions();
        vertex.setVertexAi(true);
        vertex.setProjectId("project");
        vertex.setLocation("us-central1");
        mixedMode.setGemini(vertex);

        LoomspanProperties mixedProperties = new LoomspanProperties();
        mixedProperties.setConnections(java.util.Map.of("mixed", mixedMode));
        assertThatThrownBy(mixedProperties::afterPropertiesSet)
                .hasMessageContaining("loomspan.connections.mixed")
                .hasMessageContaining("exactly one");

        LoomspanProperties.ConnectionProperties ignoredOptions = new LoomspanProperties.ConnectionProperties();
        ignoredOptions.setDriver(AiDriver.GEMINI);
        ignoredOptions.setApiKey("test-key");
        ignoredOptions.setGemini(new LoomspanProperties.GeminiOptions());

        LoomspanProperties ignoredProperties = new LoomspanProperties();
        ignoredProperties.setConnections(java.util.Map.of("api", ignoredOptions));
        assertThatThrownBy(ignoredProperties::afterPropertiesSet)
                .hasMessageContaining("loomspan.connections.api.gemini")
                .hasMessageContaining("only supported when gemini.vertex-ai=true");
    }
}
