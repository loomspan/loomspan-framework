package ai.loomspan.integration;
import ai.loomspan.api.*;
import ai.loomspan.autoconfigure.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.nio.file.Path;
import java.io.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class BinaryResourceIsolationIntegrationTest {
 @TempDir Path directory;
 static class Application {
  SkillResource previous;
  @SkillMethod(description="Publish session-local content")
  public String publish(String content, SkillResources resources) throws IOException {
   assertThatThrownBy(()->resources.resolve("ref://same.txt")).isInstanceOf(IllegalArgumentException.class);
   var current=resources.create("same.txt",null,out->out.write(content.getBytes()));
   assertThat(new String(resources.resolve("ref://same.txt").getContentAsByteArray())).isEqualTo(content);
   if(previous!=null) assertThatThrownBy(()->resources.resolve(previous)).isInstanceOf(RuntimeException.class);
   previous=current; return current.reference();
  }
 }
 @Test void sameSpellingNeverTransfersSessionAuthority() {
  var app=new Application();
  new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
   .withBean(Application.class,()->app).withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml").run(context->{
    assertThat(context).hasNotFailed(); var template=context.getBean(SkillTemplate.class);
    assertThat(template.invoke("default","publish",Map.of("content","A")).text()).isEqualTo("ref://same.txt");
    assertThatThrownBy(app.previous::getInputStream).isInstanceOf(IOException.class);
    assertThat(context.getBean(SkillInvocationHandoff.class).handoff("default","publish",Map.of("content","B")).invoke().text()).isEqualTo("ref://same.txt");
    assertThatThrownBy(app.previous::getInputStream).isInstanceOf(IOException.class);
   });
 }
}
