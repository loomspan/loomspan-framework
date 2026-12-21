package ai.loomspan.internal.core;

import ai.loomspan.api.*;
import ai.loomspan.internal.vfs.*;
import ai.loomspan.internal.serialization.LoomspanJacksonCodecs;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.*;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class JavaResourceBindingTest {
 @TempDir Path root;
 record Upload(UUID key, SkillResource document) {}
 record Item(Map<String, SkillResource> documents) {}
 static class Request { public List<Item> items; public SkillResource[] copies; }
 static class Application {
  Upload upload; Request request; InputStream reader; SkillResources service; int calls;
  @SkillMethod(description="resource fixture") String receive(SkillResources resources, Upload upload, Request request) throws IOException {
   calls++; this.service=resources; this.upload=upload; this.request=request;
   assertThat(upload.document().getContentAsByteArray()).containsExactly(1,2);
   return "ok";
  }
  @SkillMethod(description="Send invoice using local email double") String email(SkillResource attachment) throws IOException { assertThat(attachment.getFilename()).isEqualTo("invoice.pdf"); assertThat(attachment.contentType()).isEqualTo("application/pdf"); assertThat(attachment.getContentAsByteArray()).containsExactly(1,2); calls++; return "sent"; }
  @SkillMethod(description="resource fixture") String stream(InputStream input, Integer number) {calls++;reader=input;return "ok";}
  @SkillMethod(description="resource fixture") String twostreams(InputStream input, SkillResource later) {calls++;reader=input;return "ok";}
 }
 StaticListableBeanFactory beans;
 CapabilityMetadata capability(Object bean, String method, ObjectMapper mapper) {
  beans=new StaticListableBeanFactory();beans.addBean("app",bean);
  var vfs=new SessionLocalVirtualFileSystem(root);beans.addBean("vfs",vfs);beans.addBean("resolver",new DefaultRefResolver(vfs));
  var processor=SkillMethodBeanPostProcessor.create(mapper,LoomspanJacksonCodecs.defaults().schemaTree());
  processor.setBeanFactory(beans);processor.postProcessAfterInitialization(bean,"app");
  return processor.capabilities().stream().filter(c->c.identity().localName().equals(method)).findFirst().orElseThrow();
 }
 @Test void descriptorsBindAllBinaryTargetsAndPreserveTransformJson() throws Exception {
  var email=capability(new Application(),"email",LoomspanJacksonCodecs.defaults().applicationConversion());
  var session=TestLoomspanSessions.withId("descriptors","default:receive",2);
  TestExecutionBindings.callWithSession(session,()->{
   var opens=new AtomicInteger();
   var host=new ByteArrayResource(new byte[]{1,2}) {public InputStream getInputStream() throws IOException {opens.incrementAndGet();return super.getInputStream();}};
   var reference=beans.getBean(VirtualFileSystem.class).register(session,host,"file").reference();
   var descriptor=Map.of("$resource",reference,"filename","invoice.pdf","contentType","application/pdf");
   var mapper=LoomspanJacksonCodecs.defaults().applicationConversion(); var streams=new ArrayList<InputStream>();
   var binder=new JavaResourceInputBinder(mapper,beans,streams);
   var managed=(SkillResource)binder.bind(descriptor,mapper.constructType(SkillResource.class),"file");
   assertThat(managed.getFilename()).isEqualTo("invoice.pdf");assertThat(managed.contentType()).isEqualTo("application/pdf");
   var resource=(Resource)binder.bind(descriptor,mapper.constructType(Resource.class),"file");
   assertThat(resource.getFilename()).isEqualTo("invoice.pdf");assertThat(opens).hasValue(0);
   var input=(InputStream)binder.bind(descriptor,mapper.constructType(InputStream.class),"file");assertThat(input.readAllBytes()).containsExactly(1,2);
   assertThat((byte[])binder.bind(descriptor,mapper.constructType(byte[].class),"file")).containsExactly(1,2);
   for(var stream:streams) stream.close();
   assertThat(email.invoker().invoke(Map.of("attachment",descriptor))).isEqualTo("sent");
   var resolver=beans.getBean(RefResolver.class);
   assertThat(resolver.prepareExecutorValue(descriptor,session,"/file",true)).isEqualTo(descriptor);
   assertThat(resolver.prepareExecutorValue(descriptor,session,"/file",false)).isInstanceOf(SkillResource.class);
   assertThatThrownBy(()->resolver.prepareExecutorValue(Map.of("$resource",reference,"filename","../bad"),session,"/dropped",true)).hasMessageContaining("/dropped");
   return null;
  });
 }
 @Test void nestedResourcesRemainLiveWithoutSerialization() {
  var app=new Application();var mapper=JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).build();
  var cap=capability(app,"receive",mapper);var opens=new AtomicInteger();
  Resource source=new ByteArrayResource(new byte[]{1,2}) {public InputStream getInputStream() throws IOException {opens.incrementAndGet();return super.getInputStream();}};
  var session=TestLoomspanSessions.withId("binding","default:receive",2);UUID key=UUID.randomUUID();
  TestExecutionBindings.callWithSession(session,()->{
   var handle=beans.getBean(VirtualFileSystem.class).register(session,source,"source");
   cap.invoker().invoke(Map.of("upload",Map.of("key",key.toString(),"document",handle),"request",Map.of("items",List.of(Map.of("documents",Map.of("a",handle))),"copies",List.of(handle))));
   assertThat(app.upload.key()).isEqualTo(key);assertThat(app.request.items.getFirst().documents().get("a")).isInstanceOf(SkillResource.class);
   assertThat(app.request.copies).hasSize(1);assertThat(opens).hasValue(1);
   return null;
  });
  assertThatThrownBy(app.upload.document()::getInputStream).isInstanceOf(IOException.class);
  assertThatThrownBy(()->app.service.resolve("ref://missing")).isInstanceOf(RuntimeException.class);
  assertThat(cap.inputContract().schema().tree().path("properties").has("resources")).isFalse();
 }
 @Test void wrappingValidationCarriesNestedPathAndDoesNotOpen() {
  var app=new Application();var cap=capability(app,"receive",LoomspanJacksonCodecs.defaults().applicationConversion());
  var source=new InputStreamResource(new ByteArrayInputStream(new byte[]{1}));
  var session=TestLoomspanSessions.withId("one-shot","default:receive",2);
  TestExecutionBindings.callWithSession(session,()->{
   assertThatThrownBy(()->cap.invoker().invoke(Map.of("upload",Map.of("key",UUID.randomUUID().toString(),"document",source))))
    .hasMessageContaining("upload.document").hasMessageContaining("FileSystemResource");return null;
  });assertThat(app.calls).isZero();
 }
 @Test void readersCloseOnLaterBindingFailureAndNormalReturn() {
  var app=new Application();var cap=capability(app,"stream",LoomspanJacksonCodecs.defaults().applicationConversion());
  var closes=new AtomicInteger();Resource source=new ByteArrayResource(new byte[]{1}) {
   public InputStream getInputStream(){return new ByteArrayInputStream(new byte[]{1}) {public void close(){closes.incrementAndGet();}};}
  };
  var session=TestLoomspanSessions.withId("streams","default:stream",2);
  TestExecutionBindings.callWithSession(session,()->{
   assertThatThrownBy(()->cap.invoker().invoke(Map.of("input",source,"number","bad"))).isInstanceOf(RuntimeException.class);
   cap.invoker().invoke(Map.of("input",source,"number",1));
   assertThatThrownBy(app.reader::read).isInstanceOf(IOException.class);return null;
  });assertThat(closes).hasValue(2);assertThat(app.calls).isEqualTo(1);
 }
 @Test void laterUnavailableReferenceClosesEarlierStreamAndSkipsMethod() {
  var app=new Application();var cap=capability(app,"twostreams",LoomspanJacksonCodecs.defaults().applicationConversion());
  var opens=new AtomicInteger();var closes=new AtomicInteger();
  Resource source=new ByteArrayResource(new byte[]{1}) {
   public InputStream getInputStream(){opens.incrementAndGet();return new ByteArrayInputStream(new byte[]{1}){public void close(){closes.incrementAndGet();}};}
  };
  var session=TestLoomspanSessions.withId("later-reference","default:twostreams",2);
  TestExecutionBindings.callWithSession(session,()->{
   assertThatThrownBy(()->cap.invoker().invoke(Map.of("input",source,"later","ref://unavailable")))
    .hasMessageContaining("later").hasMessageContaining("ref://unavailable");
   assertThat(opens).hasValue(1);assertThat(closes).hasValue(1);assertThat(app.calls).isZero();return null;
  });
 }
 @Test void foreignExpiredAndCounterfeitHandlesRejectAtEveryDepth() {
  var app=new Application();capability(app,"receive",LoomspanJacksonCodecs.defaults().applicationConversion());
  var mapper=LoomspanJacksonCodecs.defaults().applicationConversion();
  var owner=TestLoomspanSessions.withId("owner","default:receive",2);
  var other=TestLoomspanSessions.withId("other","default:receive",2);
  var vfs=beans.getBean(VirtualFileSystem.class);
  SkillResource expired=TestExecutionBindings.callWithSession(owner,()->vfs.register(owner,new ByteArrayResource(new byte[]{1}),"source"));
  try {
   SkillResource live=((SessionLocalVirtualFileSystem)vfs).resources(owner,ai.loomspan.internal.vfs.TestResourceOwners.owner(owner)).create("live",null,out->out.write(1));
   var streams=new ArrayList<InputStream>();var binder=new JavaResourceInputBinder(mapper,beans,streams);
   TestExecutionBindings.callWithSession(other,()->{
    for(Object bad:List.of(live,expired,org.mockito.Mockito.mock(SkillResource.class))) {
     assertThatThrownBy(()->binder.bind(bad,mapper.constructType(SkillResource.class),"input")).isInstanceOf(RuntimeException.class);
     assertThatThrownBy(()->binder.bind(Map.of("key",UUID.randomUUID().toString(),"document",bad),mapper.constructType(Upload.class),"upload")).isInstanceOf(RuntimeException.class);
    }return null;
   });
  } catch (IOException ex) { throw new UncheckedIOException(ex); }
 }
 @Test void cancellationFencesFrameworkReaderWhileUserScopeRemainsActive() throws Exception {
  var app=new Application();capability(app,"stream",LoomspanJacksonCodecs.defaults().applicationConversion());
  var session=TestLoomspanSessions.withId("cancel","default:stream",2);
  TestExecutionBindings.callWithSession(session,()->{
   var binder=new JavaResourceInputBinder(LoomspanJacksonCodecs.defaults().applicationConversion(),beans,new ArrayList<>());
   InputStream reader=(InputStream)binder.bind(new ByteArrayResource(new byte[]{1,2}),LoomspanJacksonCodecs.defaults().applicationConversion().constructType(InputStream.class),"input");
   assertThat(reader.read()).isEqualTo(1);
   ExecutionBindingScope.requireCurrent().requireMission().lifecycle().owningReturned();
   assertThatThrownBy(reader::read).isInstanceOf(IOException.class);
   return null;
  });
 }
 record NamedUpload(UUID uploadKey, @com.fasterxml.jackson.annotation.JsonProperty("payload") SkillResource document, String label) {}
 @Test void applicationNamingAndOrdinaryDeserializerRemainEffectiveWithoutHandleSerialization() {
  var module=new tools.jackson.databind.module.SimpleModule();
  module.addSerializer(SkillResource.class,new ValueSerializer<SkillResource>() {
   @Override public void serialize(SkillResource value,tools.jackson.core.JsonGenerator generator,SerializationContext context) {throw new AssertionError("handle serialized");}
  });
  module.addDeserializer(String.class,new ValueDeserializer<String>() {
   @Override public String deserialize(tools.jackson.core.JsonParser parser,DeserializationContext context) {return "custom:"+parser.getString();}
  });
  var mapper=JsonMapper.builder().propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE).addModule(module).build();
  capability(new Application(),"receive",mapper);var opens=new AtomicInteger();
  var session=TestLoomspanSessions.withId("naming","default:receive",2);
  TestExecutionBindings.callWithSession(session,()->{
   var host=new ByteArrayResource(new byte[]{1}) {public InputStream getInputStream() throws IOException {opens.incrementAndGet();return super.getInputStream();}};
   var handle=beans.getBean(VirtualFileSystem.class).register(session,host,"host");
   var binder=new JavaResourceInputBinder(mapper,beans,new ArrayList<>());UUID key=UUID.randomUUID();
   var result=(NamedUpload)binder.bind(Map.of("upload_key",key.toString(),"payload",handle,"label","ok"),mapper.constructType(NamedUpload.class),"upload");
   assertThat(result.uploadKey()).isEqualTo(key);assertThat(result.label()).isEqualTo("custom:ok");
   assertThat(result.document()).isInstanceOf(SkillResource.class);assertThat(opens).hasValue(0);
   assertThatThrownBy(()->mapper.writeValueAsString(handle)).isInstanceOf(AssertionError.class).hasMessage("handle serialized");
   return null;
  });
 }
}
