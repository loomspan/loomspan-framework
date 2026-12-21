package ai.loomspan.integration;

import ai.loomspan.api.*;
import ai.loomspan.autoconfigure.*;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.*;

class BinaryResourceWorkflowIntegrationTest {
 @TempDir Path directory;
 static class Application {
  SkillResource produced, consumed; SkillResources owner, receiver; InputStream reader;
  byte[] durable;
  @SkillMethod(namespace="generation", description="Generate report")
  public Object generate(SkillResources resources) throws IOException {
   owner=resources; produced=resources.create(null,null,out->out.write("report bytes".getBytes()));
   return Map.of("document",Map.of("$resource",produced.reference(),"filename","invoice.pdf","contentType","application/pdf"));
  }
  @SkillMethod(namespace="storage", description="Upload report")
  public String upload(SkillResource document, SkillResources resources) throws IOException {
   assertThatThrownBy(produced::reference).isInstanceOf(IllegalStateException.class);
   assertThat(document.getFilename()).isEqualTo("invoice.pdf"); assertThat(document.contentType()).isEqualTo("application/pdf");
   receiver=resources; consumed=document; reader=document.getInputStream(); durable=reader.readAllBytes();
   return "provider:report-123";
  }
 }
 @Test void immediateAndDeferredCrossNamespaceGenerationForwardingAndUpload() throws Exception {
  String root="""
   name: root
   description: Generate and persist report
   model: local
   planning_mode: true
   max_steps: 3
   allowed_skills:
     - name: generation:generate
       required: true
       max_tasks: 1
     - name: storage:upload
       required: true
       max_tasks: 1
       input_bindings:
         /document: {from: child_result, skill: generation:generate, path: /document}
   output_from: {skill: storage:upload}
   """;
  for(boolean analysis:List.of(false,true)) for(boolean deferred:List.of(false,true)) try(var server=new MockWebServer()) {
   var app=new Application();
   server.setDispatcher(new okhttp3.mockwebserver.Dispatcher() {
    int calls; boolean analyzed;
    public okhttp3.mockwebserver.MockResponse dispatch(okhttp3.mockwebserver.RecordedRequest request) {
     String body=request.getBody().readUtf8();
     if(body.contains("ANALYZE_GENERATED_MEDIA")) { analyzed=true; assertThat(body).contains("application/pdf"); return ExplicitJavaFailureHandlingIntegrationTest.text("analyzed"); }
     var mapper=new tools.jackson.databind.ObjectMapper();
     if(calls++==0) {
      var generate=new LinkedHashMap<>(ExplicitJavaFailureHandlingIntegrationTest.task("generation:generate")); generate.put("taskId","generate");
      var upload=new LinkedHashMap<>(ExplicitJavaFailureHandlingIntegrationTest.task("storage:upload")); upload.put("taskId","upload"); upload.put("dependsOn",analysis?List.of("generate","analyze"):List.of("generate"));
      var tasks=new ArrayList<Map<String,Object>>(); tasks.add(generate);
      if(analysis) { var analyze=new LinkedHashMap<>(ExplicitJavaFailureHandlingIntegrationTest.task("inspection:analyze")); analyze.put("taskId","analyze"); analyze.put("dependsOn",List.of("generate")); tasks.add(analyze); }
      tasks.add(upload);
      return ExplicitJavaFailureHandlingIntegrationTest.text(mapper.writeValueAsString(Map.of("capabilityName","default:root","createdAt","2026-12-19T00:00:00Z","status","VALID","tasks",tasks)));
     }
     String skill=app.produced==null?"generation:generate":"storage:upload", task=app.produced==null?"generate":"upload";
     if(app.produced!=null && analysis && !analyzed) { skill="inspection:analyze"; task="analyze"; }
     assertThat(body).doesNotContain("data:application/pdf");
     return ExplicitJavaFailureHandlingIntegrationTest.text(mapper.writeValueAsString(Map.of("stepAction","CALL_TOOL","taskId",task,"toolName",skill,"toolArguments",Map.of())));
    }
   }); server.start();
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(Application.class,()->app).withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+server.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
    .run(context->{
     assertThat(context).hasNotFailed();
     var reload=context.getBean(SkillReloader.class);
     for(String namespace:List.of("generation","storage")) reload.publish(reload.prepare(namespace,List.of(),new ExecutionConfiguration("loomspan: {}"),NamespaceVisibility.PUBLIC,Map.of()));
     var configuration=new ExecutionConfiguration("loomspan:\n  connections:\n    local:\n      driver: openai\n      base-url: "+server.url("/v1")+"\n      api-key: fixture\n  models:\n    local:\n      connection: local\n      provider-model: fixture\n");
     if(analysis) reload.publish(reload.prepare("inspection",List.of(new SkillDocument("analyze","name: analyze\ndescription: Inspect report\nmodel: local\nprompt: ANALYZE_GENERATED_MEDIA\ninput_schema:\n  type: object\n  properties:\n    file: {type: string, x-loomspan-attachment: true}\n  required: [file]\n")),configuration,NamespaceVisibility.PUBLIC,Map.of()));
     String definition=analysis?root.replace("  - name: storage:upload", "  - name: inspection:analyze\n    required: true\n    max_tasks: 1\n    input_bindings:\n      /file: {from: child_result, skill: generation:generate, path: /document}\n  - name: storage:upload"):root;
     reload.publish(reload.prepare("default",List.of(new SkillDocument("root",definition)),configuration,Map.of()));
     String result=deferred?context.getBean(SkillInvocationHandoff.class).handoff("default","root",Map.of()).invoke().text():context.getBean(SkillTemplate.class).invoke("default","root",Map.of()).text();
     assertThat(result).isEqualTo("provider:report-123"); assertThat(new String(app.durable)).isEqualTo("report bytes");
     assertThatThrownBy(app.consumed::getInputStream).isInstanceOf(IOException.class);
     assertThatThrownBy(app.reader::read).isInstanceOf(IOException.class);
     assertThatThrownBy(()->app.receiver.resolve("ref://reports/April%20Invoice.pdf")).isInstanceOf(RuntimeException.class);
    });
   var initial=server.takeRequest(2,TimeUnit.SECONDS); var continuation=server.takeRequest(2,TimeUnit.SECONDS);
   assertThat(initial).isNotNull(); assertThat(continuation).isNotNull();
   assertThat(continuation.getBody().readUtf8()).doesNotContain("data:application/pdf");
  }
 }
}
