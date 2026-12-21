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
 @Test void descriptorResolvesUnnamedBytesWithConsumerMetadata() throws Exception {
  var session=TestLoomspanSessions.withId("descriptor", "default:entry",2);
  var service=new SessionLocalVirtualFileSystem(root).resources(session,owner(session));
  var original=service.create(null,null,out->out.write("abc".getBytes()));
  var selected=service.resolve(Map.of("$resource",original.reference(),"filename","invoice.pdf","contentType","application/pdf"));
  assertThat(selected.getFilename()).isEqualTo("invoice.pdf");
  assertThat(selected.contentType()).isEqualTo("application/pdf");
  assertThat(selected.reference()).isEqualTo(original.reference());
  assertThat(selected.getContentAsByteArray()).containsExactly("abc".getBytes());
  session.completeResources();
 }
 @Test void descriptorShapeAndMetadataPrecedence() throws Exception {
  var session=TestLoomspanSessions.withId("matrix", "default:entry",2);
  var service=new SessionLocalVirtualFileSystem(root).resources(session,owner(session));
  var unnamed=service.create(null,null,out->{});
  String ref=unnamed.reference();
  assertThat(service.resolve(Map.of("$resource",ref)).contentLength()).isZero();
  var nulls=new LinkedHashMap<String,Object>();nulls.put("$resource",ref);nulls.put("filename",null);nulls.put("contentType",null);
  assertThat(service.resolve(nulls).getFilename()).isNull();
  var named=service.create("original.pdf",null,out->{});
  nulls.put("$resource",named.reference());
  assertThat(service.resolve(nulls).getFilename()).isEqualTo("original.pdf");
  assertThat(service.resolve(nulls).contentType()).isEqualTo("application/pdf");
  for(Object bad:List.of(Map.of(),Map.of("$resource",7),Map.of("$resource",List.of(ref)),Map.of("$resource",Map.of("$resource",ref)),Collections.singletonMap("$resource",null)))
   assertThatThrownBy(()->service.resolve(bad)).hasMessageContaining("$resource");
  for(String bad:List.of("bad","ref://","prefix "+ref,"ref://a%2fb","ref://%ff","ref://a/../b"))
   assertThatThrownBy(()->service.resolve(Map.of("$resource",bad))).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("$resource");
  assertThatThrownBy(()->service.resolve(Map.of("$resource",ref,"extra",true))).hasMessageContaining("extra");
  assertThatThrownBy(()->service.resolve(Map.of("$resource",ref,7,true))).hasMessageContaining("7");
  for(String property:List.of("filename","contentType"))
   assertThatThrownBy(()->service.resolve(Map.of("$resource",ref,property,7))).hasMessageContaining(property);
  for(String name:List.of(""," ",".","..","a/b","a\\b","a\u0000b","a\nb","a\u007fb","a\u0085b"))
   assertThatThrownBy(()->service.resolve(Map.of("$resource",ref,"filename",name))).hasMessageContaining("filename");
  for(String name:List.of("résumé.pdf","a%b+名.pdf"," invoice.pdf "))
   assertThat(service.resolve(Map.of("$resource",ref,"filename",name)).getFilename()).isEqualTo(name);
  for(String type:List.of("","bad","*/*","application/*","application/*+json","text/plain; charset=\""))
   assertThatThrownBy(()->service.resolve(Map.of("$resource",ref,"contentType",type))).hasMessageContaining("contentType");
  assertThat(service.resolve(Map.of("$resource",ref,"contentType","Text/Plain; charset=UTF-8")).contentType()).isEqualTo("text/plain;charset=UTF-8");
  for(String stored:List.of("inferred","application/octet-stream","application/octet-stream; version=1","application/pdf")) {
   var original=service.create(null,stored.equals("inferred")?null:stored,out->{});
   assertThat(service.resolve(Map.of("$resource",original.reference(),"filename","invoice.pdf")).contentType()).isEqualTo("application/pdf");
   assertThat(service.resolve(Map.of("$resource",original.reference(),"filename","invoice.txt")).contentType()).isEqualTo(stored.equals("application/pdf")?"application/pdf":"text/plain");
   assertThat(service.resolve(Map.of("$resource",original.reference(),"filename","invoice.pdf","contentType","application/octet-stream")).contentType()).isEqualTo("application/octet-stream");
  }
  assertThat(service.resolve(Map.of("$resource",ref,"filename","unknown.zzz")).contentType()).isEqualTo("application/octet-stream");
  assertThatThrownBy(()->service.resolve(Map.of("$resource","ref://missing"))).isInstanceOf(IllegalArgumentException.class);
  var other=TestLoomspanSessions.withId("foreign", "default:entry",2);
  assertThatThrownBy(()->new SessionLocalVirtualFileSystem(root).resources(other,owner(other)).resolve(Map.of("$resource",ref))).isInstanceOf(IllegalArgumentException.class);
  session.completeResources();
  assertThatThrownBy(()->service.resolve(Map.of("$resource",ref))).isInstanceOf(UncheckedIOException.class);
 }
 @Test void metadataViewsShareContentWithoutReadingOrChargingStorage() throws Exception {
  var session=TestLoomspanSessions.withId("views", "default:entry",2);
  var vfs=new SessionLocalVirtualFileSystem(root,3,3,3,1);
  var authority=owner(session);var service=vfs.resources(session,authority);
  var original=service.create(null,null,out->out.write("abc".getBytes()));String ref=original.reference();
  var first=service.resolve(Map.of("$resource",ref,"filename","same.pdf"));
  var second=service.resolve(Map.of("$resource",ref,"filename","same.pdf","contentType","text/plain"));
  assertThat(first.contentType()).isEqualTo("application/pdf");assertThat(second.contentType()).isEqualTo("text/plain");
  assertThat(original.getFilename()).isNull();assertThat(service.resolve(ref).getFilename()).isNull();
  assertThat(service.resolve(first).contentType()).isEqualTo("application/pdf");
  assertThat(first.sha256()).isEqualTo(original.sha256());assertThat(first.contentLength()).isEqualTo(3);
  try(var a=first.getInputStream();var b=second.getInputStream()){assertThat(a.read()).isEqualTo('a');assertThat(a.read()).isEqualTo('b');assertThat(b.read()).isEqualTo('a');}
  assertThatThrownBy(()->service.create(null,null,out->out.write(1))).isInstanceOf(IOException.class);
  var opens=new java.util.concurrent.atomic.AtomicInteger();
  ai.loomspan.internal.core.TestExecutionBindings.callWithSession(session,()->{
   var host=vfs.register(session,new org.springframework.core.io.ByteArrayResource("host".getBytes()) {
    public InputStream getInputStream(){opens.incrementAndGet();return new ByteArrayInputStream("host".getBytes());}
   },"host");
   var described=service.resolve(Map.of("$resource",host.reference(),"filename","host.pdf"));
   service.resolve(described);assertThat(opens).hasValue(0);
   assertThat(described.sha256()).isEqualTo(host.sha256());assertThat(opens).hasValue(1);
   return null;
  });
  expire(authority);
  assertThatThrownBy(first::getFilename).isInstanceOf(IllegalStateException.class);
  var next=vfs.resources(session,owner(session));
  assertThatThrownBy(()->next.resolve(first)).isInstanceOf(IllegalStateException.class);
  assertThat(next.resolve(Map.of("$resource",ref,"filename","next.pdf")).getContentAsByteArray()).containsExactly("abc".getBytes());
  session.completeResources();
 }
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
