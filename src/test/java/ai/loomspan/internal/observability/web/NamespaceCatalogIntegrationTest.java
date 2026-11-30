package ai.loomspan.internal.observability.web;

import ai.loomspan.api.ExecutionConfiguration;
import ai.loomspan.api.NamespaceVisibility;
import ai.loomspan.api.SkillDocument;
import ai.loomspan.api.SkillExecutor;
import ai.loomspan.api.SkillMethod;
import ai.loomspan.api.SkillReloader;
import ai.loomspan.api.extensions.v1.SkillExecutorInvocation;
import jakarta.annotation.security.DenyAll;
import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class NamespaceCatalogIntegrationTest
{
    private static final String KEY = "0123456789abcdef0123456789abcdef";
    private static final String ROOT = ObservabilityApiPaths.ROOT + "/namespaces/";
    private static final ExecutionConfiguration EMPTY = new ExecutionConfiguration("loomspan: {}");
    private static final ExecutionConfiguration MODELS = new ExecutionConfiguration("""
            loomspan:
              connections:
                primary: {driver: openai, api-key: test-key}
              models:
                chosen: {connection: primary, provider-model: fixture-model}
            """);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void returnsCompleteCatalogForServingNamespace() throws Exception
    {
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var reload = context.getBean(SkillReloader.class);
            String installed = publish(reload, "sales", "P1", List.of(
                    leaf("foreign", "infra:write", "[SALES, SUPPORT]", "string"),
                    leaf("local", "write", "[]", "string"),
                    new SkillDocument("model", "name: model\ndescription: Model ☃\nmodel: chosen\nrbac_roles: [READER]\n")), MODELS);
            var catalog = success(request(context, client, ROOT + "sales/catalog", KEY));
            assertThat(catalog.propertyNames()).containsExactlyInAnyOrder("namespace", "instanceId", "generationId", "publicationVersion", "entries");
            assertThat(catalog.path("namespace").asString()).isEqualTo("sales");
            assertThat(catalog.path("generationId").asString()).isEqualTo(installed);
            assertThat(catalog.path("publicationVersion").asString()).isEqualTo("P1");
            var instance = success(request(context, client, ObservabilityApiPaths.INSTANCE, KEY));
            assertThat(catalog.path("instanceId")).isEqualTo(instance.path("instanceId"));
            assertThat(instance.path("consoleCompatibilityVersion").asString()).isEqualTo("1.0.0-beta.10-SNAPSHOT");
            assertThat(names(catalog)).containsExactly("sales:denied", "sales:empty-roles", "sales:foreign", "sales:java", "sales:local", "sales:model", "sales:open", "sales:permit");
            for (var entry : catalog.path("entries")) {
                assertThat(entry.propertyNames()).containsExactlyInAnyOrder("name", "description", "inputSchema", "outputSchema", "accessPolicy");
                assertThat(entry.path("inputSchema").isString()).isTrue();
                var descriptor = reload.snapshot("sales").skill(entry.path("name").asString().substring("sales:".length())).orElseThrow();
                assertThat(entry.path("description").asString()).isEqualTo(descriptor.description());
                assertThat(entry.path("inputSchema").asString()).isEqualTo(descriptor.inputSchema());
                if (descriptor.outputSchema() == null) assertThat(entry.path("outputSchema").isNull()).isTrue();
                else assertThat(entry.path("outputSchema").asString()).isEqualTo(descriptor.outputSchema());
            }
            assertThat(entry(catalog, "sales:foreign").path("accessPolicy")).isEqualTo(JSON.readTree(
                    "{\"allOf\":[{\"kind\":\"ROLES\",\"roles\":[\"SALES\",\"SUPPORT\"]},{\"kind\":\"ROLES\",\"roles\":[\"DATABASE_WRITE\"]}]}"));
            assertThat(entry(catalog, "sales:local").at("/accessPolicy/allOf/0/kind").asString()).isEqualTo("UNRESTRICTED");
            assertThat(entry(catalog, "sales:local").at("/accessPolicy/allOf/1/kind").asString()).isEqualTo("DENIED");
            assertThat(entry(catalog, "sales:denied").at("/accessPolicy/allOf/0/kind").asString()).isEqualTo("DENIED");
            assertThat(entry(catalog, "sales:empty-roles").at("/accessPolicy/allOf/0/kind").asString()).isEqualTo("ROLES");
            assertThat(entry(catalog, "sales:empty-roles").at("/accessPolicy/allOf/0/roles").size()).isZero();
            for (String name : List.of("sales:open", "sales:permit"))
                assertThat(entry(catalog, name).at("/accessPolicy/allOf/0/kind").asString()).isEqualTo("UNRESTRICTED");
            assertThat(entry(catalog, "sales:model").path("description").asString()).isEqualTo("Model ☃");
            assertThat(entry(catalog, "sales:model").path("outputSchema").isNull()).isTrue();
            var descriptor = reload.snapshot("sales").skill("foreign").orElseThrow();
            assertThat(entry(catalog, "sales:foreign").path("inputSchema").asString()).isEqualTo(descriptor.inputSchema());
            assertThat(entry(catalog, "sales:foreign").path("outputSchema").asString()).isEqualTo(descriptor.outputSchema());
            assertThat(instance.path("activeExecutionCount").asInt()).isZero();
            assertThat(instance.path("catalogedTraceCount").asInt()).isZero();
        }
    }

    @Test
    void authenticatesAndValidatesRequests() throws Exception
    {
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            for (String key : new String[] {null, "wrong"})
                assertProblem(request(context, client, ROOT + "sales/catalog", key), 401, "LOOMSPAN_API_KEY_REJECTED");
            var duplicate = builder(context, ROOT + "sales/catalog").header(ObservabilityApiKeyFilter.API_KEY_HEADER, KEY)
                    .header(ObservabilityApiKeyFilter.API_KEY_HEADER, KEY).GET().build();
            assertProblem(client.send(duplicate, HttpResponse.BodyHandlers.ofString()), 401, "LOOMSPAN_API_KEY_REJECTED");
            for (String query : List.of("?pageSize=1", "?cursor=ignored", "?unknown=value"))
                assertProblem(request(context, client, ROOT + "sales/catalog" + query, KEY), 400, "INVALID_REQUEST");
            assertProblem(request(context, client, ROOT + "Bad_Name/catalog", KEY), 400, "INVALID_REQUEST");
            assertProblem(request(context, client, ROOT + "missing/catalog", KEY), 404, "NOT_FOUND");
            var post = builder(context, ROOT + "sales/catalog").header(ObservabilityApiKeyFilter.API_KEY_HEADER, KEY)
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            assertProblem(client.send(post, HttpResponse.BodyHandlers.ofString()), 400, "INVALID_REQUEST");
        }
    }

    @Test
    void readsServingGenerationThroughStagingCutoverAndRestart() throws Exception
    {
        String oldInstance;
        String oldGeneration;
        JsonNode stableEntries;
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var reload = context.getBean(SkillReloader.class);
            oldGeneration = publish(reload, "catalog", "same", List.of(leaf("leaf", "infra:write", "[A]", "string")), EMPTY);
            var a = success(request(context, client, ROOT + "catalog/catalog", KEY));
            oldInstance = a.path("instanceId").asString();
            stableEntries = a.path("entries");
            try (var staged = reload.prepare("catalog", "B", List.of(leaf("leaf", "infra:write", "[B]", "number")), EMPTY, NamespaceVisibility.PRIVATE)) {
                assertThat(success(request(context, client, ROOT + "catalog/catalog", KEY))).isEqualTo(a);
                var expectedB = ((ObjectNode) a).deepCopy();
                expectedB.put("generationId", staged.generationId());
                expectedB.put("publicationVersion", "B");
                var descriptor = staged.snapshot().skill("leaf").orElseThrow();
                var expectedEntry = (ObjectNode) expectedB.path("entries").get(0);
                expectedEntry.put("description", descriptor.description());
                expectedEntry.put("inputSchema", descriptor.inputSchema());
                expectedEntry.put("outputSchema", descriptor.outputSchema());
                expectedEntry.set("accessPolicy", JSON.readTree(
                        "{\"allOf\":[{\"kind\":\"ROLES\",\"roles\":[\"B\"]},{\"kind\":\"ROLES\",\"roles\":[\"DATABASE_WRITE\"]}]}"));
                var start = new CountDownLatch(1);
                try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
                    var publishing = workers.submit(() -> { assertThat(start.await(5, TimeUnit.SECONDS)).isTrue(); reload.publish(staged); return null; });
                    start.countDown();
                    for (int i = 0; i < 20; i++) {
                        var observed = success(request(context, client, ROOT + "catalog/catalog", KEY));
                        assertThat(observed).isIn(a, expectedB);
                    }
                    publishing.get(5, TimeUnit.SECONDS);
                }
                assertThat(success(request(context, client, ROOT + "catalog/catalog", KEY))).isEqualTo(expectedB);
            }
        }
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var reload = context.getBean(SkillReloader.class);
            var installed = publish(reload, "catalog", "same", List.of(leaf("leaf", "infra:write", "[A]", "string")), EMPTY);
            var restarted = success(request(context, client, ROOT + "catalog/catalog", KEY));
            assertThat(restarted.path("generationId").asString()).isEqualTo(installed).isNotEqualTo(oldGeneration);
            assertThat(restarted.path("instanceId").asString()).isNotEqualTo(oldInstance);
            assertThat(restarted.path("entries")).isEqualTo(stableEntries);
            assertThat(restarted.path("publicationVersion").asString()).isEqualTo("same");
            assertThat(success(request(context, client, ObservabilityApiPaths.INSTANCE, KEY)).path("instanceId")).isEqualTo(restarted.path("instanceId"));
        }
    }

    @Test
    void distinguishesActiveEmptyMissingAndRemovedNamespacesAndExactLabels() throws Exception
    {
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var reload = context.getBean(SkillReloader.class);
            for (String label : new String[] {null, "", " \t\n", "<P7>\"☃"}) {
                var id = publish(reload, "empty", label, List.of(), EMPTY);
                var catalog = success(request(context, client, ROOT + "empty/catalog", KEY));
                assertThat(catalog.path("generationId").asString()).isEqualTo(id);
                assertThat(catalog.path("entries").size()).isZero();
                assertThat(catalog.has("publicationVersion")).isTrue();
                if (label == null) assertThat(catalog.path("publicationVersion").isNull()).isTrue();
                else assertThat(catalog.path("publicationVersion").asString()).isEqualTo(label);
            }
            reload.remove("empty", reload.snapshot("empty").generationId());
            assertProblem(request(context, client, ROOT + "empty/catalog", KEY), 404, "NOT_FOUND");
        }
    }

    @Test
    void returnsEveryEntryBeyondTheExistingListPageSize() throws Exception
    {
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var docs = new ArrayList<SkillDocument>();
            for (int i = 0; i < 1001; i++) docs.add(leaf("leaf-" + i, "infra:write", "[]", "string"));
            publish(context.getBean(SkillReloader.class), "large", "P1", docs, EMPTY);
            var catalog = success(request(context, client, ROOT + "large/catalog", KEY));
            assertThat(names(catalog)).hasSize(1001).isSorted().contains("large:leaf-0", "large:leaf-1000");
            assertThat(catalog.has("hasMore")).isFalse();
        }
    }

    static SkillDocument leaf(String name, String executor, String roles, String type)
    {
        return new SkillDocument(name, "name: " + name + "\ndescription: Exact description ☃\nexecutor: " + executor
                + "\nrbac_roles: " + roles + "\ninput_schema: {type: object, properties: {value: {type: " + type
                + "}}, additionalProperties: false}\noutput_schema: {type: object, properties: {result: {type: " + type + "}}, additionalProperties: false}\n");
    }

    @Test
    void productionRouteMatchesSharedFixture() throws Exception
    {
        try (var context = engine(); var client = HttpClient.newHttpClient()) {
            var reload = context.getBean(SkillReloader.class);
            var id = publish(reload, "fixture", null, List.of(leaf("leaf", "infra:write", "[SALES, SUPPORT]", "string"),
                    new SkillDocument("model", "name: model\ndescription: Fixture model\nmodel: chosen\n")), MODELS);
            var actual = (ObjectNode) success(request(context, client, ROOT + "fixture/catalog", KEY));
            assertThat(actual.path("generationId").asString()).isEqualTo(id);
            var instance = success(request(context, client, ObservabilityApiPaths.INSTANCE, KEY));
            assertThat(actual.path("instanceId")).isEqualTo(instance.path("instanceId"));
            actual.put("instanceId", "11111111-1111-4111-8111-111111111111");
            actual.put("generationId", "generation-fixture");
            var committed = JSON.readTree(Files.readString(Path.of("loomspan-console-fixtures/application-rest/namespace-catalog.json")));
            assertThat(actual).isEqualTo(committed);
        }
    }

    private static String publish(SkillReloader reload, String namespace, String label, List<SkillDocument> docs, ExecutionConfiguration config)
    {
        try (var staged = reload.prepare(namespace, label, docs, config, NamespaceVisibility.PRIVATE)) {
            reload.publish(staged);
            return staged.generationId();
        }
    }

    private static ConfigurableApplicationContext engine()
    {
        var context = new SpringApplicationBuilder(ObservabilityRestIntegrationTest.TestApplication.class, Declarations.class)
                .web(WebApplicationType.SERVLET).properties("server.port=0", "spring.main.banner-mode=off",
                        "loomspan.observability.enabled=true", "loomspan.observability.auth.api-key=" + KEY,
                        "loomspan.skills.locations=classpath:/publication-no-files/*.yaml").run();
        var reload = context.getBean(SkillReloader.class);
        try (var staged = reload.prepare("infra", "infra", List.of(), EMPTY, NamespaceVisibility.PUBLIC)) { reload.publish(staged); }
        return context;
    }

    private static HttpRequest.Builder builder(ConfigurableApplicationContext context, String path)
    {
        int port = ((WebServerApplicationContext) context).getWebServer().getPort();
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
    }

    private static HttpResponse<String> request(ConfigurableApplicationContext context, HttpClient client, String path, String key) throws Exception
    {
        var request = builder(context, path);
        if (key != null) request.header(ObservabilityApiKeyFilter.API_KEY_HEADER, key);
        return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode success(HttpResponse<String> response) throws Exception
    {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/json");
        var result = JSON.readTree(response.body());
        assertThat(response.headers().firstValue(ObservabilityApiKeyFilter.INSTANCE_HEADER)).contains(result.path("instanceId").asString());
        return result;
    }

    private static void assertProblem(HttpResponse<String> response, int status, String code) throws Exception
    {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(JSON.readTree(response.body()).path("code").asString()).isEqualTo(code);
    }

    private static List<String> names(JsonNode catalog)
    {
        var result = new ArrayList<String>();
        catalog.path("entries").forEach(entry -> result.add(entry.path("name").asString()));
        return result;
    }

    private static JsonNode entry(JsonNode catalog, String name)
    {
        for (var entry : catalog.path("entries")) if (entry.path("name").asString().equals(name)) return entry;
        throw new AssertionError("Missing entry " + name);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity(jsr250Enabled = true)
    static class Declarations
    {
        @Bean CatalogSkills catalogSkills() { return new CatalogSkills(); }
    }

    static class CatalogSkills
    {
        @SkillMethod(namespace = "sales", name = "open", description = "Open description")
        public String open() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillMethod(namespace = "sales", name = "permit", description = "Permit description")
        @PermitAll
        public String permit() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillMethod(namespace = "infra", name = "java", description = "Other namespace")
        public String otherNamespace() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillMethod(namespace = "sales", name = "java", description = "Java description")
        @RolesAllowed({"SALES", "SUPPORT"})
        public String javaSkill() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillMethod(namespace = "sales", name = "denied", description = "Denied description")
        @DenyAll
        public String denied() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillMethod(namespace = "sales", name = "empty-roles", description = "Empty role description")
        @RolesAllowed({})
        public String emptyRoles() { throw new AssertionError("Metadata must not execute a skill"); }

        @SkillExecutor(namespace = "sales", name = "write")
        @DenyAll
        public String local(SkillExecutorInvocation invocation) { throw new AssertionError("Metadata must not execute an executor"); }

        @SkillExecutor(namespace = "infra", name = "write")
        @RolesAllowed("DATABASE_WRITE")
        public String foreign(SkillExecutorInvocation invocation) { throw new AssertionError("Metadata must not execute an executor"); }
    }
}
