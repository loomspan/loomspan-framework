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
 @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints={0,1,2})
 void outputTransformPublishesDescriptorsForSelectedConsumption(int mode) throws Exception {
  Files.writeString(directory.resolve("describe.yaml"),"""
    name: describe
    description: Describe bytes
    executor: descriptor-producer
    output_transform:
      language: jslt
      expression: |
        {"document": {"$resource": .reference, "filename": .row.name, "contentType": .row.type},
         "malformed": {"$resource": "ref://unavailable", "unknown": ["ref://also-unavailable"]},
         "bare": .reference}
    """);
  Files.writeString(directory.resolve("select.yaml"),"name: select\ndescription: Select bytes\nexecutor: descriptor-consumer\n");
  Files.writeString(directory.resolve("parent.yaml"),"name: parent\ndescription: Exchange descriptors\nmodel: local\nallowed_skills: [{name: default:describe}, {name: default:select}]\n");
  if(mode>0) Files.writeString(directory.resolve("select.yaml"),"name: select\ndescription: Select bytes\nexecutor: descriptor-consumer\ninput_schema:\n  type: object\n  properties:\n    document: {type: string, x-loomspan-resource: true}\n    malformed: {type: object}\n    bare: {type: string, x-loomspan-resource: true}\n"+(mode==2?"input_transform:\n  language: jslt\n  expression: '{\"renamed\": .document, \"copy\": .document, \"referenceOnly\": .document.\"$resource\", \"malformed\": .malformed, \"bare\": .bare}'\n":""));
  var app=new DescriptorApplication(); app.mode=mode;
  try(var provider=new MockWebServer()) {
   var requestNumber=new java.util.concurrent.atomic.AtomicInteger();
   provider.setDispatcher(new okhttp3.mockwebserver.Dispatcher(){
    public okhttp3.mockwebserver.MockResponse dispatch(okhttp3.mockwebserver.RecordedRequest request) {
     int number=requestNumber.incrementAndGet();
     if(number==1)return ExplicitJavaFailureHandlingIntegrationTest.tool("default:describe","p","{}","");
     if(number==2){
      String body=request.getBody().readUtf8();
      assertThat(body).contains("invoice.pdf").contains("$resource").contains("ref://unavailable");
      var transcript=ai.loomspan.testkit.ResponsesFixtures.transcript(new tools.jackson.databind.ObjectMapper().readTree(body));
      var published=java.util.stream.StreamSupport.stream(transcript.spliterator(),false)
       .filter(item->"tool".equals(item.path("role").asString())).findFirst().orElseThrow().path("content").asString();
      return ExplicitJavaFailureHandlingIntegrationTest.tool("default:select","c",published,"");
     }
     return ExplicitJavaFailureHandlingIntegrationTest.text("DONE");
    }
   });provider.start();
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(DescriptorApplication.class,()->app)
    .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.connections.local.driver=openai","loomspan.connections.local.base-url="+provider.url("/v1"),"loomspan.connections.local.api-key=fixture","loomspan.models.local.connection=local","loomspan.models.local.provider-model=fixture")
    .run(context->{assertThat(context).hasNotFailed();assertThat(context.getBean(SkillTemplate.class).invoke("default","parent",Map.of()).text()).isEqualTo("DONE");assertThat(app.consumed).isTrue();});
  }
 }
 static class DescriptorApplication {
  volatile String reference;boolean consumed;int mode;
  @SkillExecutor(name="descriptor-producer") public Object produce(SkillExecutorInvocation call)throws IOException {
   var resource=call.resources().create(null,null,out->out.write("abc".getBytes()));reference=resource.reference();
   return Map.of("reference",reference,"row",Map.of("name","invoice.pdf","type","application/pdf"));
  }
  @SkillExecutor(name="descriptor-consumer") public Object consume(SkillExecutorInvocation call)throws IOException {
   var descriptor=mode==1 ? Map.of("$resource",reference,"filename","invoice.pdf","contentType","application/pdf") : (Map<?,?>)call.input().get(mode==2?"renamed":"document");
   if(mode==2) { assertThat(call.input().get("copy")).isEqualTo(descriptor); assertThat(call.resources().resolve(call.input().get("referenceOnly")).getFilename()).isNull(); assertThat(call.input()).doesNotContainKey("document"); }
   if(mode==1) assertThat(((SkillResource)call.input().get("document")).getFilename()).isEqualTo("invoice.pdf");
   assertThat(descriptor.get("$resource")).isEqualTo(reference);
   var malformed=(Map<?,?>)call.input().get("malformed");assertThat(malformed.get("unknown")).isEqualTo(List.of("ref://also-unavailable"));
   assertThatThrownBy(()->call.resources().resolve(malformed)).hasMessageContaining("unknown");
   var selected=call.resources().resolve(descriptor);assertThat(selected.getFilename()).isEqualTo("invoice.pdf");assertThat(selected.contentType()).isEqualTo("application/pdf");
   assertThat(selected.getContentAsByteArray()).containsExactly("abc".getBytes());
   assertThat(call.resources().resolve(selected).getFilename()).isEqualTo("invoice.pdf");
   assertThat(call.resources().resolve(descriptor.get("$resource")).getFilename()).isNull();
   if(mode==2) assertThat(call.input().get("bare")).isEqualTo(reference);
   else assertThat(call.input().get("bare")).isInstanceOf(SkillResource.class);
   assertThat(call.resources().resolve(mode==2 ? call.input().get("bare") : (SkillResource)call.input().get("bare")).getFilename()).isNull();consumed=true;
   return descriptor;
  }
 }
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
