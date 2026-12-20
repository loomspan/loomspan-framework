package ai.loomspan.internal.vfs;
import static ai.loomspan.internal.vfs.TestResourceOwners.*;
import ai.loomspan.api.*;
import ai.loomspan.internal.core.TestLoomspanSessions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.io.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class InvocationSkillResourcesTest {
 @TempDir Path root;
 @Test void unusedServiceDoesNotInitializeResources() throws Exception {
  var session=TestLoomspanSessions.withId("unused", "default:entry", 2);
  var binding=ai.loomspan.internal.core.TestExecutionBindings.missionBinding(session);
  var vfs=new SessionLocalVirtualFileSystem(root);
  ai.loomspan.internal.core.ExecutionBindingScope.callWith(binding, () -> {
   var resolver=new DefaultRefResolver(vfs);
   resolver.resources(session); resolver.resources(session);
   return null;
  });
  var inventory=session.getClass().getDeclaredField("resourceCleanup"); inventory.setAccessible(true);
  assertThat(inventory.get(session)).isNull();
  try (var entries = java.nio.file.Files.list(root)) { assertThat(entries.toList()).isEmpty(); }
  binding.requireMission().lifecycle().owningReturned();
  assertThat(inventory.get(session)).isNull();
 }
 @Test void capturedAuthorityCreationResolutionAndRevocation() throws Exception {
  var session=TestLoomspanSessions.withId("public", "default:entry", 2);
  var vfs=new SessionLocalVirtualFileSystem(root);
  var authority=owner(session);
  var service=vfs.resources(session, authority);
  var closed=new java.util.concurrent.atomic.AtomicBoolean();
  var input=new ByteArrayInputStream("abc".getBytes()) { public void close(){closed.set(true);} };
  SkillResource resource=java.util.concurrent.CompletableFuture.supplyAsync(() -> {
   try { return service.create("reports/April Invoice.pdf", "text/plain", input); }
   catch(IOException ex){throw new UncheckedIOException(ex);}
  }).get();
  assertThat(closed).isFalse();
  assertThat(resource.reference()).isEqualTo("ref://reports/April%20Invoice.pdf");
  assertThat(resource.getFilename()).isEqualTo("April Invoice.pdf");
  assertThat(resource.contentLength()).isEqualTo(3);
  assertThat(resource.sha256()).hasSize(64);
  assertThat(resource.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("abc");
  try(var a=resource.getInputStream();var b=resource.getInputStream()){assertThat(a.read()).isEqualTo('a');assertThat(b.read()).isEqualTo('a');}
  var destination=new OutputStream[1];
  var unnamed=service.create(null,null,out->{destination[0]=out;out.write(7);});
  assertThat(unnamed.getFilename()).isNull();assertThat(unnamed.contentType()).isEqualTo("application/octet-stream");
  assertThatThrownBy(()->destination[0].write(1)).isInstanceOf(IOException.class);
  assertThat(resource.isFile()).isFalse();
  assertThatThrownBy(resource::getFile).isInstanceOf(IOException.class);
  assertThatThrownBy(resource::getFilePath).isInstanceOf(IOException.class);
  assertThatThrownBy(resource::getURI).isInstanceOf(IOException.class);
  assertThatThrownBy(resource::getURL).isInstanceOf(IOException.class);
  assertThatThrownBy(()->resource.createRelative("other")).isInstanceOf(IOException.class);
  assertThat(resource.getDescription()).isEqualTo(resource.reference());
  assertThat(service.resolve(resource).reference()).isEqualTo(resource.reference());
  String ref=resource.reference(); var reader=resource.getInputStream();
  for(Object invalid:List.of(7,new Object(),new org.springframework.core.io.ByteArrayResource(new byte[0]),"bad","ref://missing","prefix "+ref))
   assertThatThrownBy(()->service.resolve(invalid)).isInstanceOf(RuntimeException.class);
  assertThatThrownBy(()->service.resolve(null)).isInstanceOf(IllegalArgumentException.class);
  assertThatThrownBy(()->service.resolve(org.mockito.Mockito.mock(SkillResource.class))).isInstanceOf(IllegalArgumentException.class);
  var other=TestLoomspanSessions.withId("other", "default:entry",2);
  ai.loomspan.internal.core.ExecutionBindingScope.callWith(
      ai.loomspan.internal.core.TestExecutionBindings.missionBinding(other), () -> {
       assertThat(service.resolve(ref).reference()).isEqualTo(ref); return null;
      });
  assertThatThrownBy(()->vfs.resources(other,owner(other)).resolve(resource)).isInstanceOf(IllegalArgumentException.class);
  assertThatThrownBy(()->new SessionLocalVirtualFileSystem(root).resources(session,owner(session)).resolve(resource)).isInstanceOf(IllegalArgumentException.class);
  expire(authority);
  assertThatThrownBy(resource::reference).isInstanceOf(IllegalStateException.class);
  assertThatThrownBy(resource::sha256).isInstanceOf(IOException.class);
  assertThatThrownBy(reader::read).isInstanceOf(IOException.class);
  var next=vfs.resources(session,owner(session));
  assertThatThrownBy(()->next.resolve(resource)).isInstanceOf(IllegalStateException.class);
  assertThat(next.resolve(ref).getContentAsByteArray()).containsExactly("abc".getBytes());
  session.completeResources();
  assertThatThrownBy(()->next.resolve(ref)).isInstanceOf(UncheckedIOException.class);
 }
 @Test void failedWriterDoesNotPublish() throws Exception {
  var session=TestLoomspanSessions.withId("failure", "default:entry",2);
  var service=new SessionLocalVirtualFileSystem(root).resources(session,owner(session));
  assertThatThrownBy(()->service.create("failed",null,out->{throw new IOException("producer");})).isInstanceOf(IOException.class).hasMessage("producer");
  assertThatThrownBy(()->service.resolve("ref://failed")).isInstanceOf(IllegalArgumentException.class);
  session.completeResources();
 }
}
