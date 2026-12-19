package ai.loomspan.integration;
import ai.loomspan.api.*;
import ai.loomspan.autoconfigure.*;
import org.springframework.core.io.Resource;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class CallableResourceIntegrationTest {
 @TempDir Path directory;
 @Test void publicCallableProducerConsumerComposition() throws Exception {
  Files.writeString(directory.resolve("parent.yaml"),"name: parent\ndescription: Exchange content\nmodel: local\nallowed_skills: [{name: default:producer}, {name: default:consumer}]\n");
  try(var provider=new MockWebServer()) {
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:producer","p","{}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:consumer","c","{\"handle\":\"ref://first\",\"resource\":\"ref://first\",\"stream\":\"ref://first\",\"bytes\":\"ref://first\",\"upload\":{\"key\":\"second\",\"document\":\"ref://second\"}}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.text("DONE"));provider.start();
   var app=new Application();
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(Application.class,()->app)
    .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+provider.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.connections.local.provider-retry.enabled=false","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
    .run(context->{
     assertThat(context).hasNotFailed();
     assertThat(context.getBean(SkillTemplate.class).invoke("default","parent",Map.of()).text()).isEqualTo("DONE");
     assertThat(app.saved).containsExactly("abc","abc","abc","abc","def");
     assertThatThrownBy(app.retained::getInputStream).isInstanceOf(IOException.class);
     assertThatThrownBy(()->app.consumerService.resolve("ref://first")).isInstanceOf(RuntimeException.class);
     assertThatThrownBy(app.reader::read).isInstanceOf(IOException.class);
    });
  }
 }
 record Upload(String key, SkillResource document) {}
 static class Application {
  SkillResources producerService, consumerService;SkillResource retained;InputStream reader;List<String> saved=new ArrayList<>();
  @SkillMethod(description="resource fixture") public Object producer(SkillResources resources) throws IOException {
   producerService=resources;
   var first=resources.create("first",null,new ByteArrayInputStream("abc".getBytes()));
   var second=resources.create("second",null,out->out.write("def".getBytes()));
   retained=first;return Map.of("first",first,"second",second);
  }
  @SkillMethod(description="resource fixture") public String consumer(SkillResource handle, Resource resource, InputStream stream, byte[] bytes, Upload upload, SkillResources resources) throws IOException {
   assertThatThrownBy(retained::reference).isInstanceOf(IllegalStateException.class);
   assertThatThrownBy(()->producerService.resolve("ref://first")).isInstanceOf(RuntimeException.class);
   consumerService=resources;retained=handle;reader=handle.getInputStream();
   saved.add(new String(reader.readAllBytes()));saved.add(new String(resource.getContentAsByteArray()));
   saved.add(new String(stream.readAllBytes()));saved.add(new String(bytes));saved.add(new String(upload.document().getContentAsByteArray()));
   return "saved";
  }
 }
}