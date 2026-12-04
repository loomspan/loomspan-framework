package ai.loomspan.internal.observability.web;

import ai.loomspan.internal.core.FinalizedTraceArtifact;
import ai.loomspan.internal.core.CapturedNamespaceMetadata;
import ai.loomspan.internal.core.SkillIdentity;
import ai.loomspan.internal.core.TraceOutcome;
import ai.loomspan.internal.core.TracePersistencePolicy;
import ai.loomspan.internal.observability.ObservabilityActivationCoordinator;
import ai.loomspan.internal.skill.SkillGenerationManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.security.autoconfigure.SecurityAutoConfiguration;
import org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
        classes = ObservabilityArtifactIntegrationTest.TestApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "loomspan.observability.enabled=true",
                "loomspan.observability.auth.api-key=0123456789abcdef0123456789abcdef",
                "loomspan.skills.locations=classpath:/observability-test/*.yaml",
                "loomspan.connections.local.driver=openai",
                "loomspan.connections.local.api-key=ollama",
                "loomspan.connections.local.base-url=http://localhost:11434/v1",
                "loomspan.models.test.connection=local",
                "loomspan.models.test.provider-model=test-model"
        })
class ObservabilityArtifactIntegrationTest
{
    private static final String KEY = "0123456789abcdef0123456789abcdef";

    @LocalServerPort
    int port;

    @Autowired
    ObservabilityActivationCoordinator activation;

    @Autowired
    SkillGenerationManager generations;

    @org.junit.jupiter.api.io.TempDir
    Path tempDir;

    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = TracePersistencePolicy.class, names = {"ALWAYS", "NEVER"})
    void downloadsRealPublishedTraceByTraceId(TracePersistencePolicy policy) throws Exception
    {
        var runtime = activation.runtime().orElseThrow();
        String sessionId = "published-" + java.util.UUID.randomUUID();
        String entry = "default:check-dns";
        var observation = runtime.observationFactory().create(sessionId, entry);
        var captured = generations.capture(SkillIdentity.parse(entry));
        String endpoint;
        Path active;
        FinalizedTraceArtifact artifact;
        try (var owner = captured.lease()) {
            var handle = new ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle(
                    sessionId, entry, CapturedNamespaceMetadata.from(captured.snapshot()), tempDir,
                    policy, runtime.clock(), observation, runtime.completionRetention());
            endpoint = ObservabilityApiPaths.TRACES + "/" + handle.snapshot().traceId() + "/artifact";
            active = handle.tracePath();
            handle.append(ai.loomspan.internal.core.TraceRecordType.MODEL_REQUEST_SENT, java.util.Map.of(), "exact request");
            assertThat(send(endpoint, "application/x-ndjson").statusCode()).isEqualTo(404);
            artifact = handle.finalizeTrace(new ai.loomspan.internal.core.TraceCompletion(
                    TraceOutcome.SUCCEEDED, ai.loomspan.internal.runtime.usage.SessionUsageSnapshot.empty(), null,
                    java.util.Map.of())).orElseThrow();
        }
        observation.close(new ai.loomspan.internal.runtime.observation.ObservationCompletionDisposition(
                ai.loomspan.internal.runtime.observation.ObservationCompletionDisposition.Status.CORE_FINALIZATION_SUCCEEDED,
                TraceOutcome.SUCCEEDED, runtime.clock().instant(), java.util.Optional.of(artifact)));
        var response = send(endpoint, "application/x-ndjson");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(Files.readAllBytes(artifact.artifactPath()));
        assertThat(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8)).contains("TRACE_COMPLETED");
        assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(artifact.sizeBytes());
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).contains("application/x-ndjson");
        assertThat(response.headers().firstValue("Content-Disposition").orElseThrow()).contains(artifact.traceId());
        assertThat(response.headers().firstValue(ObservabilityApiKeyFilter.INSTANCE_HEADER))
                .hasValue(runtime.instanceId().toString());
        assertThat(active).doesNotExist();
        assertThat(artifact.artifactPath().getFileName().toString()).endsWith(".execution-trace.ndjson");
    }

    @Test
    void failedRenameHasNoDownloadableCatalogEntry() throws Exception
    {
        var runtime = activation.runtime().orElseThrow();
        String sessionId = "rename-failure-" + java.util.UUID.randomUUID();
        var observation = runtime.observationFactory().create(sessionId, "default:entry");
        var handle = new ai.loomspan.internal.runtime.trace.DefaultExecutionTraceHandle(
                sessionId, "default:entry", new ai.loomspan.internal.core.CapturedNamespaceMetadata(
                        "default", "generation", java.util.Map.of("default", "generation")), tempDir,
                TracePersistencePolicy.ALWAYS, runtime.clock(), observation, runtime.completionRetention());
        Path active = handle.tracePath();
        Path completed = active.resolveSibling(active.getFileName().toString().replace(".in-progress", ""));
        Files.createDirectory(completed);
        Files.writeString(completed.resolve("marker"), "owned");
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> handle.finalizeTrace(new ai.loomspan.internal.core.TraceCompletion(
                        TraceOutcome.SUCCEEDED, ai.loomspan.internal.runtime.usage.SessionUsageSnapshot.empty(), null, java.util.Map.of())));
        observation.close(new ai.loomspan.internal.runtime.observation.ObservationCompletionDisposition(
                ai.loomspan.internal.runtime.observation.ObservationCompletionDisposition.Status.CORE_FINALIZATION_FAILED,
                TraceOutcome.SUCCEEDED, runtime.clock().instant()));
        assertThat(send(ObservabilityApiPaths.TRACES + "/" + handle.snapshot().traceId() + "/artifact",
                "application/x-ndjson").statusCode()).isEqualTo(404);
        assertThat(active).exists();
    }

    @Test
    @Timeout(20)
    void downloadsExactFinalizedArtifactWithRequiredHeaders() throws Exception
    {
        Path fixture = fixtureRoot().resolve("traces/single-attempt-success.ndjson");
        publish("trace-1", fixture);

        HttpResponse<byte[]> response = send(
                ObservabilityApiPaths.TRACES + "/trace-1/artifact",
                "application/x-ndjson");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(Files.readAllBytes(fixture));
        assertThat(response.headers().firstValue("Content-Type").orElseThrow().toLowerCase())
                .isEqualTo("application/x-ndjson;charset=utf-8");
        assertThat(response.headers().firstValue("Content-Disposition").orElseThrow())
                .contains("attachment")
                .contains("loomspan-trace-trace-1.ndjson")
                .doesNotContain(fixture.toString());
        assertThat(response.headers().firstValueAsLong("Content-Length")).hasValue(Files.size(fixture));
        assertThat(response.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(response.headers().firstValue(ObservabilityApiKeyFilter.INSTANCE_HEADER))
                .hasValue(activation.runtime().orElseThrow().instanceId().toString());
        // The client can receive Content-Length bytes before the async worker releases its slot.
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (activation.runtime().orElseThrow().artifactDelivery().admittedCount() != 0
                && System.nanoTime() < deadline)
        {
            Thread.sleep(10);
        }
        assertThat(activation.runtime().orElseThrow().artifactDelivery().admittedCount()).isZero();
    }

    @Test
    void rejectsUnsupportedShapesAndUnknownArtifactsBeforeCommit() throws Exception
    {
        HttpResponse<byte[]> unknown = send(
                ObservabilityApiPaths.TRACES + "/missing/artifact",
                "application/x-ndjson");
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(new String(unknown.body(), java.nio.charset.StandardCharsets.UTF_8))
                .contains("\"code\":\"NOT_FOUND\"");

        HttpResponse<byte[]> incompatible = send(
                ObservabilityApiPaths.TRACES + "/missing/artifact",
                "application/json");
        assertThat(incompatible.statusCode()).isEqualTo(400);
        assertThat(new String(incompatible.body(), java.nio.charset.StandardCharsets.UTF_8))
                .contains("\"code\":\"INVALID_REQUEST\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "single-attempt-success.ndjson",
            "runtime-terminal-failure.ndjson",
            "runtime-terminal-abort.ndjson",
            "advisor-retry.ndjson",
            "chunked-payload.ndjson",
            "unattributed-usage.ndjson",
            "malformed-json.ndjson",
            "incomplete-chunks.ndjson"
    })
    void streamsRepresentativeFixtureByteForByte(String name) throws Exception
    {
        Path fixture = fixtureRoot().resolve("traces").resolve(name);
        String traceId = name.substring(0, name.length() - ".ndjson".length());
        publish(traceId, fixture);

        HttpResponse<byte[]> response = send(
                ObservabilityApiPaths.TRACES + "/" + traceId + "/artifact",
                "application/x-ndjson");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(Files.readAllBytes(fixture));
    }

    private void publish(String traceId, Path path) throws Exception
    {
        activation.runtime().orElseThrow().traces().publish(new FinalizedTraceArtifact(
                traceId, "session-" + traceId, "test.entry", "generation-test", "default", java.util.Map.of("default", "generation-test"), TraceOutcome.SUCCEEDED, Instant.now(),
                path, Files.size(path), TracePersistencePolicy.ALWAYS, null));
    }

    private HttpResponse<byte[]> send(String path, String accept) throws Exception
    {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + path))
                .header(ObservabilityApiKeyFilter.API_KEY_HEADER, KEY)
                .header("Accept", accept)
                .GET()
                .build();
        return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static Path fixtureRoot()
    {
        Path cwd = Path.of("").toAbsolutePath();
        Path direct = cwd.resolve("loomspan-console-fixtures");
        return Files.isDirectory(direct) ? direct : cwd.getParent().resolve("loomspan-console-fixtures");
    }

    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = { SecurityAutoConfiguration.class,
            org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration.class,
            ServletWebSecurityAutoConfiguration.class }, excludeName =
            "org.springframework.boot.security.autoconfigure.actuate.web.servlet.ManagementWebSecurityAutoConfiguration")
    static class TestApplication
    {
    }
}
