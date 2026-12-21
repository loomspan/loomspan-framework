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
 @Test void directAndChildJavaCallsResolveEachResourceLeafOnce() throws Exception {
  Files.writeString(directory.resolve("count-root.yaml"),"name: count-root\ndescription: Count binding\nmodel: local\nallowed_skills: [{name: default:producer}, {name: default:counted}]\n");
  var selected=new ArrayList<Object>();
  var preliminary=new ArrayList<Object>();
  var app=new CountedApplication();
  try(var provider=new MockWebServer()) {
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:producer","p","{}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:counted","c","{\"document\":\"ref://first\",\"nested\":{\"documents\":[\"ref://first\"],\"copies\":{\"a\":\"ref://first\"},\"array\":[\"ref://first\"]}}",""));
   provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.text("DONE"));provider.start();
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(Application.class,Application::new).withBean(CountedApplication.class,()->app)
    .withBean("countingResolver",org.springframework.beans.factory.config.BeanPostProcessor.class,()->new org.springframework.beans.factory.config.BeanPostProcessor(){
     public Object postProcessAfterInitialization(Object bean,String name) {
      if(!(bean instanceof ai.loomspan.internal.vfs.RefResolver delegate)) return bean;
      return new ai.loomspan.internal.vfs.RefResolver(){
       public Object resolveArgument(Object value,ai.loomspan.internal.core.LoomspanSession session){preliminary.add(value);return delegate.resolveArgument(value,session);}
       public SkillResources resources(ai.loomspan.internal.core.LoomspanSession session){
        var resources=delegate.resources(session);
        return new SkillResources(){
         public SkillResource create(String path,String type,InputStream input)throws IOException{return resources.create(path,type,input);}
         public SkillResource create(String path,String type,ResourceWriter writer)throws IOException{return resources.create(path,type,writer);}
         public SkillResource resolve(Object value){selected.add(value);return resources.resolve(value);}
        };
       }
      };
     }
    })
    .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+provider.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
    .run(context->{
     assertThat(context).hasNotFailed();var skills=context.getBean(SkillTemplate.class);
     var host=new org.springframework.core.io.ByteArrayResource("abc".getBytes());
     skills.invoke("default","counted",Map.of("document",host,"nested",Map.of("documents",List.of(host),"copies",Map.of("a",host),"array",List.of(host))));
     assertThat(selected).isEmpty();
     assertThat(skills.invoke("default","count-root",Map.of()).text()).isEqualTo("DONE");
     assertThat(preliminary).isEmpty();assertThat(selected).containsExactly("ref://first","ref://first","ref://first","ref://first");
     assertThat(app.calls).isEqualTo(2);
     selected.clear();var opens=new java.util.concurrent.atomic.AtomicInteger();var closes=new java.util.concurrent.atomic.AtomicInteger();
     var source=new org.springframework.core.io.ByteArrayResource(new byte[]{1}) {
      public InputStream getInputStream(){opens.incrementAndGet();return new ByteArrayInputStream(new byte[]{1}){public void close(){closes.incrementAndGet();}};}
     };
     assertThatThrownBy(()->skills.invoke("default","partial",Map.of("stream",source,"later","ref://unavailable")))
      .hasStackTraceContaining("ref://unavailable");
     assertThat(preliminary).isEmpty();assertThat(selected).containsExactly("ref://unavailable");
     assertThat(opens).hasValue(1);assertThat(closes).hasValue(1);assertThat(app.partialCalls).isZero();
    });
  }
 }
 record NestedResources(List<SkillResource> documents,Map<String,SkillResource> copies,SkillResource[] array) {}
 static class CountedApplication {
  int calls,partialCalls;
  @SkillMethod(description="Partial binding") public String partial(InputStream stream,SkillResource later){partialCalls++;return "unexpected";}
  @SkillMethod(description="Count binding") public String counted(SkillResource document,NestedResources nested)throws IOException {
   calls++;for(var item:List.of(document,nested.documents().getFirst(),nested.copies().get("a"),nested.array()[0]))
    assertThat(item.getContentAsByteArray()).containsExactly("abc".getBytes());
   return "read";
  }
 }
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
 @Test void publicRolesExchangeBareAndStructuredResources() throws Exception {
  Files.writeString(directory.resolve("executor-producer.yaml"), "name: executor-producer\ndescription: Create document\nexecutor: matrix-producer\n");
  Files.writeString(directory.resolve("executor-consumer.yaml"), """
    name: executor-consumer
    description: Consume document
    executor: matrix-consumer
    input_schema:
      type: object
      properties:
        document: {type: string, x-loomspan-resource: true}
        caption: {type: string}
      required: [document, caption]
    """);
  for (String producer : List.of("callable-producer", "executor-producer"))
   for (String consumer : List.of("callable-consumer", "executor-consumer"))
    for (boolean structured : List.of(false, true)) {
     Files.writeString(directory.resolve("matrix-root.yaml"), "name: matrix-root\ndescription: Exchange content\nmodel: local\nallowed_skills: [{name: default:" + producer + "}, {name: default:" + consumer + "}]\n");
     try (var provider = new MockWebServer()) {
      provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:" + producer, "p", "{\"structured\":" + structured + "}", ""));
      provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.tool("default:" + consumer, "c", "{\"document\":\"ref://matrix.txt\",\"caption\":\"ref://matrix.txt\"}", ""));
      provider.enqueue(ExplicitJavaFailureHandlingIntegrationTest.text("DONE")); provider.start();
      var app = new MatrixApplication();
      new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class, LoomspanAutoConfiguration.class, LoomspanAiAutoConfiguration.class))
       .withBean(MatrixApplication.class, () -> app)
       .withPropertyValues("loomspan.skills.locations=" + directory.toUri() + "*.yaml", "loomspan.connections.local.driver=openai", "loomspan.connections.local.base-url=" + provider.url("/v1"), "loomspan.connections.local.api-key=fixture", "loomspan.models.local.connection=local", "loomspan.models.local.provider-model=fixture")
       .run(context -> {
        assertThat(context).hasNotFailed();
        assertThat(context.getBean(SkillTemplate.class).invoke("default", "matrix-root", Map.of()).text()).isEqualTo("DONE");
        assertThat(app.read).isEqualTo("matrix");
        assertThatThrownBy(app.consumerHandle::getInputStream).isInstanceOf(IOException.class);
       });
     }
    }
 }
 static class MatrixApplication {
  SkillResource producerHandle, consumerHandle; SkillResources producerService; String read;
  Object create(SkillResources resources, boolean structured) throws IOException {
   producerService = resources;
   var first = resources.create("matrix.txt", null, new ByteArrayInputStream("matrix".getBytes()));
   first = resources.resolve(Map.of("$resource", first.reference(), "filename", "consumer.pdf", "contentType", "application/pdf"));
   assertThat(first.getFilename()).isEqualTo("consumer.pdf");
   var second = resources.create(null, null, out -> out.write("other".getBytes()));
   assertThat(second.reference()).startsWith("ref://"); producerHandle = first;
   return structured ? Map.of("document", first) : first;
  }
  @SkillMethod(name="callable-producer", description="Create document")
  public Object callableProducer(SkillResources resources, boolean structured) throws IOException { return create(resources, structured); }
  @SkillExecutor(name="matrix-producer")
  public Object executorProducer(ai.loomspan.api.extensions.v1.SkillExecutorInvocation call) throws IOException { return create(call.resources(), Boolean.TRUE.equals(call.input().get("structured"))); }
  String consume(SkillResources resources, Object document, String caption) throws IOException {
   assertThat(caption).isEqualTo("ref://matrix.txt");
   assertThatThrownBy(producerHandle::reference).isInstanceOf(IllegalStateException.class);
   assertThatThrownBy(() -> producerService.resolve(caption)).isInstanceOf(RuntimeException.class);
   consumerHandle = resources.resolve(document);
   assertThat(consumerHandle.getFilename()).isEqualTo("matrix.txt");
   assertThat(consumerHandle.contentType()).isEqualTo("text/plain");
   assertThat(resources.resolve(caption).reference()).isEqualTo(consumerHandle.reference());
   read = new String(consumerHandle.getContentAsByteArray()); return "saved";
  }
  @SkillMethod(name="callable-consumer", description="Consume document")
  public String callableConsumer(SkillResources resources, SkillResource document, String caption) throws IOException { return consume(resources, document, caption); }
  @SkillExecutor(name="matrix-consumer")
  public String executorConsumer(ai.loomspan.api.extensions.v1.SkillExecutorInvocation call) throws IOException { return consume(call.resources(), call.input().get("document"), (String) call.input().get("caption")); }
 } record Upload(String key, SkillResource document) {}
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
