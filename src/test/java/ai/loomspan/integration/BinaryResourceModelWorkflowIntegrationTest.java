package ai.loomspan.integration;

import ai.loomspan.api.*;
import ai.loomspan.autoconfigure.*;
import okhttp3.mockwebserver.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class BinaryResourceModelWorkflowIntegrationTest {
 @TempDir Path directory;
 @Test void hostReferenceSurvivesPlanningAndActualChildMediaSelection() throws Exception {
  Path file=directory.resolve("host.png"); Files.write(file,new byte[]{1,2,3});
  for(boolean planning:List.of(false,true)) {
   var opens=new AtomicInteger();
   var host=new FileSystemResource(file) { @Override public InputStream getInputStream() throws IOException { opens.incrementAndGet(); return super.getInputStream(); } };
   Files.writeString(directory.resolve("analysis.yaml"),"""
    name: analysis
    description: Analyze media
    model: local
    prompt: CHILD_ANALYSIS
    input_schema:
      type: object
      properties:
        file: {type: string, x-loomspan-attachment: true}
      required: [file]
    """);
   Files.writeString(directory.resolve("root.yaml"),"""
    name: root
    description: Forward reference
    model: local
    prompt: PARENT_REFERENCE_ONLY
    input_schema:
      type: object
      properties:
        file: {type: string, x-loomspan-resource: true}
      required: [file]
    allowed_skills:
      - name: default:analysis
    """+(planning?"    required: true\n    max_tasks: 1\n    input_bindings:\n      /file: {from: input, path: /file}\nplanning_mode: true\nmax_steps: 1\noutput_from: {skill: default:analysis}\n":""));
   var bodies=new ArrayList<String>();
   try(var server=new MockWebServer()) {
    server.setDispatcher(new Dispatcher() {
     @Override public MockResponse dispatch(RecordedRequest request) {
      String body=request.getBody().readUtf8(); bodies.add(body);
      int index=bodies.size();
      if(index==1) assertThat(opens).hasValue(0);
      if(planning && index==1) return ExplicitJavaFailureHandlingIntegrationTest.text(new tools.jackson.databind.ObjectMapper().writeValueAsString(Map.of("capabilityName","default:root","createdAt","2026-12-19T00:00:00Z","status","VALID","tasks",List.of(ExplicitJavaFailureHandlingIntegrationTest.task("default:analysis")))));
      if(body.contains("CHILD_ANALYSIS")) return ExplicitJavaFailureHandlingIntegrationTest.text("analyzed");
      if(!planning && index==1) {
       var reference=java.util.regex.Pattern.compile("ref://[0-9a-f-]{36}").matcher(body); assertThat(reference.find()).isTrue();
       return ExplicitJavaFailureHandlingIntegrationTest.tool("default:analysis","a","{\"file\":\""+reference.group()+"\"}","");
      }
      if(planning) return ExplicitJavaFailureHandlingIntegrationTest.text("{\"stepAction\":\"CALL_TOOL\",\"taskId\":\"child\",\"toolName\":\"default:analysis\",\"toolArguments\":{}}");
      return ExplicitJavaFailureHandlingIntegrationTest.text("analyzed");
     }
    }); server.start();
    new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
     .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+server.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
     .run(context->{
      assertThat(context).hasNotFailed(); var input=Map.<String,Object>of("file",host);
      var template=context.getBean(SkillTemplate.class); template.validate("default","root",input);
      var admitted=context.getBean(SkillInvocationHandoff.class).handoff("default","root",input);
      assertThat(opens).hasValue(0); assertThat(admitted.invoke().text()).isEqualTo("analyzed");
      assertThat(input).containsEntry("file",host);
      int before=bodies.size();
      assertThatThrownBy(()->template.invoke("default","root",Map.of("file","ref://unknown"))).isInstanceOf(SkillException.class);
      assertThat(bodies).hasSize(before);
     });
   }
   var matcher=java.util.regex.Pattern.compile("ref://[0-9a-f-]{36}").matcher(bodies.getFirst()); assertThat(matcher.find()).isTrue(); String reference=matcher.group();
   assertThat(bodies).allSatisfy(body->assertThat(body).contains(reference));
   assertThat(bodies.stream().filter(body->body.contains("CHILD_ANALYSIS"))).singleElement().satisfies(body->assertThat(body).contains("image/png", "AQID"));
   assertThat(bodies.stream().filter(body->!body.contains("CHILD_ANALYSIS"))).allSatisfy(body->assertThat(body).doesNotContain("data:image/png"));
   assertThat(Files.readAllBytes(file)).containsExactly(1,2,3);
  }
 }
}
