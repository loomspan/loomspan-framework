package ai.loomspan.integration;
import ai.loomspan.api.*;
import ai.loomspan.api.extensions.v1.SkillExecutorInvocation;
import ai.loomspan.autoconfigure.*;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class ExecutorResourceIntegrationTest {
 @TempDir Path directory;
 @Test void publicProducersAndConsumerShareSessionButExpireAfterExecution() throws Exception {
  Files.writeString(directory.resolve("producer.yaml"),"name: producer\ndescription: Generate content\nexecutor: producer-impl\n");
  Files.writeString(directory.resolve("consumer.yaml"),"name: consumer\ndescription: Persist content\nexecutor: consumer-impl\n");
  Files.writeString(directory.resolve("parent.yaml"),"name: parent\ndescription: Exchange content\nmodel: local\nallowed_skills: [{name: default:producer}, {name: default:consumer}]\n");
  try(var provider=new MockWebServer()) {
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:producer","p","{}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:consumer","c","{\"nested\":[\"ref://reports/April%20Invoice.pdf\",{\"value\":\"ref://second.txt\"}]}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.text("DONE"));provider.start();
   var application=new Application();
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(Application.class,()->application)
    .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+provider.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.connections.local.provider-retry.enabled=false","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
    .run(context->{
     assertThat(context).hasNotFailed();
     var result=context.getBean(SkillTemplate.class).invoke("default","parent",Map.of());
     assertThat(result.text()).isEqualTo("DONE");assertThat(application.saved).containsExactly("abc","def");
     assertThatThrownBy(application.retained::getInputStream).isInstanceOf(IOException.class);
     assertThatThrownBy(()->application.consumerService.resolve(application.reference)).isInstanceOf(RuntimeException.class);
     assertThatThrownBy(application.reader::read).isInstanceOf(IOException.class);
    });
  }
 }
 static class Application {
  SkillResources producerService,consumerService;SkillResource retained;InputStream reader;String reference;List<String> saved=new ArrayList<>();
  @SkillExecutor(name="producer-impl") public Object producer(SkillExecutorInvocation call) throws IOException {
   producerService=call.resources();
   var first=call.resources().create("reports/April Invoice.pdf","text/plain",new ByteArrayInputStream("abc".getBytes()));
   var second=call.resources().create("second.txt",null,out->out.write("def".getBytes()));
   retained=first;reference=first.reference();return Map.of("first",first,"second",second);
  }
  @SkillExecutor(name="consumer-impl") public String consumer(SkillExecutorInvocation call) throws IOException {
   assertThatThrownBy(retained::reference).isInstanceOf(IllegalStateException.class);
   assertThatThrownBy(()->producerService.resolve(reference)).isInstanceOf(RuntimeException.class);
   consumerService=call.resources();var nested=(List<?>)call.input().get("nested");
   var first=(SkillResource)nested.get(0);var second=(SkillResource)((Map<?,?>)nested.get(1)).get("value");
   for(var resource:List.of(first,second)) saved.add(new String(call.resources().resolve(resource).getContentAsByteArray()));
   reader=first.getInputStream();retained=first;return "saved";
  }
 }
}
