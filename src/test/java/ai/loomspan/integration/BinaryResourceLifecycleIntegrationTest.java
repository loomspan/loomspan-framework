package ai.loomspan.integration;

import ai.loomspan.api.*;
import ai.loomspan.api.extensions.v1.SkillExecutorInvocation;
import ai.loomspan.autoconfigure.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;

class BinaryResourceLifecycleIntegrationTest {
 @TempDir Path directory;
 static class Application {
  final CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1), finished=new CountDownLatch(1);
  volatile SkillResource handle; volatile SkillResources resources; volatile InputStream reader; volatile OutputStream writer;
  String run(SkillResources service) throws IOException {
   resources=service; handle=service.create("ready.txt",null,out->out.write("ready".getBytes()));
   var ready=new CountDownLatch(2); var start=new CountDownLatch(1);
   var first=CompletableFuture.supplyAsync(()->consumeTogether(handle,ready,start));
   var secondReader=CompletableFuture.supplyAsync(()->consumeTogether(handle,ready,start));
   try {
    assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue(); start.countDown();
    assertThat(first.get(5,TimeUnit.SECONDS)).isEqualTo("ready");
    assertThat(secondReader.get(5,TimeUnit.SECONDS)).isEqualTo("ready");
   } catch(InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException(ex); }
   catch(ExecutionException | TimeoutException ex) { throw new IOException(ex); }
   finally { start.countDown(); }
   reader=handle.getInputStream();
   try(var second=handle.getInputStream()) { assertThat(second.readAllBytes()).isEqualTo("ready".getBytes()); }
   assertThat(reader.read()).isEqualTo((int)'r');
   try { service.create("late.txt",null,out->{
    writer=out; entered.countDown();
    boolean done=false;
    while(!done) try { done=release.await(5,TimeUnit.SECONDS); } catch(InterruptedException ignored) { }
    out.write(1);
   }); } finally { finished.countDown(); }
   return "done";
  }
  static String consumeTogether(SkillResource handle,CountDownLatch ready,CountDownLatch start) {
   try(var stream=handle.getInputStream()) {
    ready.countDown(); if(!start.await(5,TimeUnit.SECONDS)) throw new IOException("reader barrier timed out");
    return new String(stream.readAllBytes());
   } catch(IOException ex) { throw new UncheckedIOException(ex); }
   catch(InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
  }
  @SkillMethod(description="Exercise resource lifetime") public String callable(SkillResources resources, org.springframework.core.io.Resource original) throws IOException { assertThat(original).isNotNull(); return run(resources); }
  @SkillExecutor(name="lifecycle") public String executor(SkillExecutorInvocation invocation) throws IOException { return run(invocation.resources()); }
 }
 @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"false,false","false,true","true,false","true,true"})
 void bothRolesFenceLateIoAtShutdown(boolean executor, boolean timeout) throws Exception {
  Files.writeString(directory.resolve("executor.yaml"),"name: executor\ndescription: Resource lifetime\nexecutor: lifecycle\n");
  var app=new Application();
  Path original=directory.resolve("original.txt"); Files.writeString(original,"host original");
  new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(LoomspanJacksonAutoConfiguration.class,LoomspanAutoConfiguration.class,LoomspanAiAutoConfiguration.class))
   .withBean(Application.class,()->app).withPropertyValues("loomspan.skills.locations="+directory.toUri()+"*.yaml","loomspan.shutdown.timeout=50ms","loomspan.session.mission-timeout="+(timeout?"1s":"5s"))
   .run(context->{
    assertThat(context).hasNotFailed();
    var template=context.getBean(SkillTemplate.class);
    var invocation=CompletableFuture.runAsync(()->assertThatThrownBy(()->template.invoke("default",executor?"executor":"callable",Map.of("original",new org.springframework.core.io.FileSystemResource(original)))).isInstanceOf(SkillException.class));
    try {
     assertThat(app.entered.await(5,TimeUnit.SECONDS)).isTrue();
     if(timeout) invocation.get(5,TimeUnit.SECONDS); else context.close();
     assertThatThrownBy(app.reader::read).isInstanceOf(IOException.class);
     assertThatThrownBy(app.handle::getInputStream).isInstanceOf(IOException.class);
     assertThatThrownBy(()->app.writer.write(2)).isInstanceOf(IOException.class);
     assertThatThrownBy(()->app.resources.resolve("ref://ready.txt")).isInstanceOf(RuntimeException.class);
    } finally { app.release.countDown(); }
    assertThat(app.finished.await(5,TimeUnit.SECONDS)).isTrue(); invocation.get(5,TimeUnit.SECONDS);
   });
  assertThat(Files.readString(original)).isEqualTo("host original");
 }
}
