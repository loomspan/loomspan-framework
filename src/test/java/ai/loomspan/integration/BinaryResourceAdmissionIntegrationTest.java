package ai.loomspan.integration;

import ai.loomspan.api.*;
import ai.loomspan.autoconfigure.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class BinaryResourceAdmissionIntegrationTest {
 @TempDir Path directory;
 record Document(Resource file) {}
 record Request(List<Document> documents, Map<String,Resource> files, Resource[] array) {}
 record Naming(String ordinaryName, Resource file) {}
 record Envelope(Naming payload) {}
 record NameToken(String text) {}
 record CustomNaming(NameToken ordinaryName, Resource file) {}
 record CustomEnvelope(CustomNaming payload) {}
 static class Host extends FileSystemResource {
  int opens;
  Host(Path file) { super(file); }
  @Override public InputStream getInputStream() throws IOException { opens++; return super.getInputStream(); }
  public String getSerializationTrap() { throw new AssertionError("Resource serialization during admission"); }
 }
 static class Application {
  Resource expected; int calls;
  @SkillMethod(description="Consume nested host resources")
  public String consume(Request request) throws IOException {
   calls++;
   assertThat(request.documents().getFirst().file()).isSameAs(expected);
   assertThat(request.files().get("source")).isSameAs(expected);
   assertThat(request.array()[0]).isSameAs(expected);
   return new String(expected.getContentAsByteArray());
  }
  @SkillExecutor(name="failure")
  public String failure(ai.loomspan.api.extensions.v1.SkillExecutorInvocation call) { throw new IllegalStateException("application failure"); }
  @SkillMethod(description="Preserve mapper naming") public String naming(Naming payload) {
   assertThat(payload.file()).isSameAs(expected); return payload.ordinaryName();
  }
 }
 @Test void objectAdmissionPreservesNestedHostLeavesWithoutSerialization() throws Exception {
  Path file = directory.resolve("host.txt"); Files.writeString(file,"original");
  Host host = new Host(file); var app = new Application(); app.expected=host;
  var request = new Request(List.of(new Document(host)),Map.of("source",host),new Resource[]{host});
  Object input = Map.of("request",request);
  new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
   .withBean(Application.class,()->app).withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml").run(context->{
    assertThat(context).hasNotFailed();
    var template=context.getBean(SkillTemplate.class); var handoff=context.getBean(SkillInvocationHandoff.class);
    template.validate("default","consume",input);
    var unused=handoff.handoff("default","consume",input); unused.release(); unused.release();
    assertThat(host.opens).isZero(); assertThat(app.calls).isZero();
    assertThat(handoff.handoff("default","consume",input).invoke().text()).isEqualTo("original");
    assertThat(template.invoke("default","consume",Map.of("request",Map.of("documents",List.of(Map.of("file",host)),"files",Map.of("source",host),"array",List.of(host)))).text()).isEqualTo("original");
   });
  assertThat(Files.readString(file)).isEqualTo("original");
 }
 @Test void hostOriginalSurvivesRejectedAdmissionTransformAndApplicationFailure() throws Exception {
  Path file=directory.resolve("host.txt"); Files.writeString(file,"original"); Host host=new Host(file);
  String leaf="name: failure\ndescription: Fail host processing\nexecutor: failure\ninput_schema:\n  type: object\n  properties:\n    document: {type: string, x-loomspan-resource: true}\n  required: [document]\n";
  Files.writeString(directory.resolve("failure.yaml"),leaf);
  Files.writeString(directory.resolve("transform.yaml"),leaf.replace("name: failure","name: transform")+"input_transform:\n  language: jslt\n  expression: 'error(\"transform failure\")'\n");
  new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
   .withBean(Application.class,Application::new).withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml").run(context->{
    assertThat(context).hasNotFailed(); var template=context.getBean(SkillTemplate.class); var handoff=context.getBean(SkillInvocationHandoff.class);
    var input=Map.<String,Object>of("document",host);
    for(String target:List.of("failure","transform")) {
     assertThatThrownBy(()->template.invoke("default",target,input)).isInstanceOf(SkillException.class);
     assertThatThrownBy(()->handoff.handoff("default",target,input).invoke()).isInstanceOf(SkillException.class);
    }
    var oneShot=new org.springframework.core.io.InputStreamResource(new ByteArrayInputStream(new byte[]{1}));
    assertThatThrownBy(()->handoff.handoff("default","failure",Map.of("document",oneShot))).isInstanceOf(SkillInputValidationException.class).hasMessageContaining("document");
    var unused=handoff.handoff("default","failure",input); unused.release();
    assertThat(host.opens).isZero();
   });
  assertThat(Files.readString(file)).isEqualTo("original");
 }
 @Test void objectAdmissionRetainsOrdinaryMapperNamingWithAnnotationsDisabled() throws Exception {
  Path file=directory.resolve("named.txt"); Files.writeString(file,"original"); Host host=new Host(file);
  for(boolean annotations:List.of(false,true)) {
   var module=new tools.jackson.databind.module.SimpleModule();
   module.addSerializer(NameToken.class,new tools.jackson.databind.ValueSerializer<NameToken>() {
    @Override public void serialize(NameToken value,tools.jackson.core.JsonGenerator generator,tools.jackson.databind.SerializationContext context) { generator.writeString(value.text()); }
   });
   var mapper=tools.jackson.databind.json.JsonMapper.builder().propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
    .configure(tools.jackson.databind.MapperFeature.USE_ANNOTATIONS,annotations).addModule(module).build();
   var app=new Application(); app.expected=host;
   new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
    .withBean(tools.jackson.databind.ObjectMapper.class,()->mapper).withBean(Application.class,()->app)
    .withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml").run(context->{
     assertThat(context).hasNotFailed(); Object input=new Envelope(new Naming("ordinary exact",host));
     var template=context.getBean(SkillTemplate.class); template.validate("default","naming",input);
     assertThat(context.getBean(SkillInvocationHandoff.class).handoff("default","naming",input).invoke().text()).isEqualTo("ordinary exact");
     Object customized=new CustomEnvelope(new CustomNaming(new NameToken("custom serializer exact"),host));
     assertThat(template.invoke("default","naming",customized).text()).isEqualTo("custom serializer exact");
     assertThat(host.opens).isZero();
    });
  }
 }
}
