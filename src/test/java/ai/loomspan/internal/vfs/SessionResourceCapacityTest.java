package ai.loomspan.internal.vfs;
import ai.loomspan.internal.core.TestLoomspanSessions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import static org.assertj.core.api.Assertions.*;
class SessionResourceCapacityTest {
 private void complete(ScopedStorageFixture vfs, ai.loomspan.internal.core.LoomspanSession session) throws Exception {
  vfs.awaitCompletion(session);
 }
 @TempDir Path root;
 @Test void caughtCapacityFailureStillPreventsPublication() throws Exception {
  var session=TestLoomspanSessions.withId("capacity","default:entry",2);
  var vfs=new ScopedStorageFixture(root,3,0,0,0);
  assertThatThrownBy(() -> vfs.create(session,"bad",null,out -> {
   out.write(new byte[3]);try {out.write(1);} catch(IOException ignored) {}
  })).isInstanceOf(IOException.class).hasMessageContaining("loomspan.resources.max-resource-size").hasMessageContaining("3");
  assertThatThrownBy(() -> vfs.resolve(session,"ref://bad")).isInstanceOf(IllegalArgumentException.class);
  assertThat(Files.exists(root.resolve(session.entryNamespace()).resolve("capacity/bad"))).isFalse();
  assertThat(vfs.create(session,"good",null,out -> out.write(new byte[3])).contentLength()).isEqualTo(3);
 }

 private ai.loomspan.internal.core.LoomspanSession session(String id) {
  return TestLoomspanSessions.withId(id,"default:entry",2);
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(ints={0,1,2})
 void limitsAreInclusiveAndIndependent(int dimension) throws Exception {
  long[] limits={0,0,0};limits[dimension]=3;
  var vfs=new ScopedStorageFixture(root,limits[0],limits[1],limits[2],0);
  var session=session("inclusive");
  var stored=vfs.create(session,"exact",null,new ByteArrayInputStream(new byte[3]));
  assertThat(stored.contentLength()).isEqualTo(3);
  String setting=new String[]{"max-resource-size","max-session-size","max-engine-size"}[dimension];
  assertThatThrownBy(() -> vfs.create(session,"extra",null,out -> out.write(new byte[4],0,4)))
   .isInstanceOf(IOException.class).hasMessageContaining(setting);
  try(var input=stored.getInputStream()) { assertThat(input.readAllBytes()).hasSize(3); }
  complete(vfs, session);
  assertThat(vfs.create(session("inclusive-next"),"again",null,out -> out.write(new byte[3])).contentLength()).isEqualTo(3);
 }
 @Test void emptyFilesConsumeSlotsAndCopiesConsumeBytes() throws Exception {
  var vfs=new ScopedStorageFixture(root,0,3,0,3);var session=session("slots");
  var stored=vfs.create(session,"first",null,out -> out.write(new byte[3]));
  vfs.create(session,"empty",null,out -> {});
  vfs.create(session,"extra",null,out -> {});
  assertThatThrownBy(() -> vfs.create(session,"excess",null,out -> {})).hasMessageContaining("max-resources-per-session");

  var byteLimited=new ScopedStorageFixture(root,0,3,0,0); var copySession=session("copies");
  var original=byteLimited.create(copySession,"original",null,out -> out.write(new byte[3]));
  try(var input=original.getInputStream()) {
   assertThatThrownBy(() -> byteLimited.create(copySession,"copy",null,input)).hasMessageContaining("max-session-size");
  }
  assertThat(stored.contentLength()).isEqualTo(3);
 }
 @Test void activeWritersShareSessionAndEngineCapacity() throws Exception {
  var vfs=new ScopedStorageFixture(root,0,3,4,2);var session=session("active");
  var ready=new java.util.concurrent.CountDownLatch(1);var finish=new java.util.concurrent.CountDownLatch(1);
  try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()) {
   var first=executor.submit(() -> vfs.create(session,"first",null,out -> {
    out.write(new byte[3]);ready.countDown();
    try {if(!finish.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("timeout");}
    catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException(ex);}
   }));
   try {
    assertThat(ready.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    assertThatThrownBy(() -> vfs.create(session,"same",null,out -> out.write(1))).hasMessageContaining("max-session-size");
    var other=session("other");
    assertThatThrownBy(() -> vfs.create(other,"engine",null,out -> out.write(new byte[2]))).hasMessageContaining("max-engine-size");
    vfs.create(other,"allowed",null,out -> out.write(1));
   } finally {finish.countDown();}
   var stored=first.get(10,java.util.concurrent.TimeUnit.SECONDS);
   try(var input=stored.getInputStream()){assertThat(input.readAllBytes()).hasSize(3);}
   complete(vfs, session);
   assertThat(vfs.create(session("third"),"reclaimed",null,out -> out.write(new byte[3])).contentLength()).isEqualTo(3);
  }
 }
 @Test void partialWriteAndFailedDeleteRetainMeasuredCapacity() throws Exception {
  var fail=new java.util.concurrent.atomic.AtomicBoolean(true);
  var badDeletes=new java.util.concurrent.atomic.AtomicInteger();
  var terminal=new java.util.concurrent.CountDownLatch(1);
  var vfs=new ScopedStorageFixture(root,0,0,3,0) {
   @Override void cleanupCompleted() {terminal.countDown();}
   @Override OutputStream openDestination(Path path) throws IOException {
    var delegate=super.openDestination(path);
    if(!path.getFileName().toString().equals("bad")) return delegate;
    return new FilterOutputStream(delegate) {
     @Override public void write(byte[] bytes,int off,int len) throws IOException {out.write(bytes,off,1);throw new IOException("partial");}
    };
   }
   @Override void deleteDestination(Path path) throws IOException {
    if(path.getFileName().toString().equals("bad"))badDeletes.incrementAndGet();
    if(fail.get())throw new IOException("delete");super.deleteDestination(path);
   }
  };
  var first=session("partial");
  assertThatThrownBy(() -> vfs.create(first,"bad",null,out -> out.write(new byte[3])))
   .hasMessage("partial").satisfies(ex -> assertThat(ex.getSuppressed()).hasSize(1));
  var second=session("second");
  vfs.create(second,"ok",null,out -> out.write(new byte[2]));
  assertThatThrownBy(() -> vfs.create(second,"full",null,out -> out.write(1))).hasMessageContaining("max-engine-size");
  fail.set(false);
  assertThatThrownBy(() -> vfs.create(second,"reclaimed",null,out -> out.write(1))).hasMessageContaining("max-engine-size");
  assertThatThrownBy(() -> vfs.create(second,"still-full",null,out -> out.write(1))).hasMessageContaining("max-engine-size");
  first.completeResources();
  assertThat(terminal.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
  assertThat(badDeletes).hasValue(1);
 }
 @Test void verifiedAbsenceReleasesCapacityAfterDeleteReportsFailure() throws Exception {
  var vfs=new ScopedStorageFixture(root,0,0,3,0) {
   @Override void deleteDestination(Path path) throws IOException {super.deleteDestination(path);throw new IOException("late delete failure");}
  };
  var first=session("absence");
  vfs.create(first,"file",null,out -> out.write(new byte[3]));
  complete(vfs,first);
  assertThat(vfs.create(session("absence-next"),"file",null,out -> out.write(new byte[3])).contentLength()).isEqualTo(3);
 }
 @Test void failedTerminalDeleteRetainsOnlyMeasuredBytes() throws Exception {
  var deletes=new java.util.concurrent.atomic.AtomicInteger();
  var vfs=new ScopedStorageFixture(root,0,0,3,0) {
   @Override void deleteDestination(Path path) throws IOException {
    if(path.getFileName().toString().equals("retained")) {
     deletes.incrementAndGet();
     try(var channel=java.nio.channels.FileChannel.open(path,StandardOpenOption.WRITE)) {channel.truncate(1);}
     throw new IOException("retained partial file");
    }
    super.deleteDestination(path);
   }
  };
  var first=session("terminal-partial");
  vfs.create(first,"retained",null,out -> out.write(new byte[3]));
  complete(vfs,first); first.completeResources();
  var other=session("terminal-other");
  vfs.create(other,"allowed",null,out -> out.write(new byte[2]));
  assertThatThrownBy(() -> vfs.create(other,"full",null,out -> out.write(1))).hasMessageContaining("max-engine-size");
  assertThat(deletes).hasValue(1);
 }
 @Test void overflowCannotBypassLimits() throws Exception {
  var ledger=new CapacityLedger(0,0,0,0);var balance=new CapacityLedger.Balance();var receipt=ledger.claim(balance);
  ledger.reserve(receipt,Long.MAX_VALUE);ledger.reserve(receipt,0);
  assertThatThrownBy(() -> ledger.reserve(receipt,1)).isInstanceOf(IOException.class);
  ledger.release(receipt);ledger.release(receipt);
  var second=ledger.claim(balance);ledger.reserve(second,Long.MAX_VALUE);
  assertThat(balance.bytes).isEqualTo(Long.MAX_VALUE);assertThat(balance.slots).isEqualTo(1);
 }
 @Test void independentEnginesDoNotAdoptOrChargeExistingStorage() throws Exception {
  var first=new ScopedStorageFixture(root,0,0,2,0);var second=new ScopedStorageFixture(root,0,0,2,0);
  first.create(session("one"),"file",null,out -> out.write(new byte[2]));
  second.create(session("two"),"file",null,out -> out.write(new byte[2]));
 }

 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"callback","source","flush","close"})
 void cleanupRestoresFailedWriteReservations(String mode) throws Exception {
  var vfs=new ScopedStorageFixture(root,0,3,3,1) {
   @Override OutputStream openDestination(Path path) throws IOException {
    var raw=super.openDestination(path);
    if(!path.getFileName().toString().equals("bad"))return raw;
    return new FilterOutputStream(raw) {
     @Override public void flush() throws IOException {if(mode.equals("flush"))throw new IOException("flush");super.flush();}
     @Override public void close() throws IOException {super.close();if(mode.equals("close"))throw new IOException("close");}
    };
   }
  };
  var current=session("failure");
  if(mode.equals("source")) {
   var closed=new java.util.concurrent.atomic.AtomicBoolean();
   var source=new InputStream() {
    int count;
    @Override public int read() throws IOException {if(count++<3)return 1;throw new IOException("source");}
    @Override public void close(){closed.set(true);}
   };
   assertThatThrownBy(() -> vfs.create(current,"bad",null,source)).hasMessageContaining("source");
   assertThat(closed).isFalse();
  } else assertThatThrownBy(() -> vfs.create(current,"bad",null,out -> {
   out.write(new byte[3]);if(mode.equals("callback"))throw new IOException("callback");
   if(mode.equals("flush"))try {out.flush();}catch(IOException ignored){}
  })).isInstanceOf(IOException.class);
  assertThatThrownBy(() -> vfs.create(current,"empty",null,out -> {throw new IOException("empty callback");}))
   .hasMessage("empty callback");
  assertThat(vfs.create(current,"good",null,out -> out.write(new byte[3])).contentLength()).isEqualTo(3);
 }
 @Test void pendingDeleteStaysChargedWithoutHoldingAccountingLock() throws Exception {
  var deleting=new java.util.concurrent.CountDownLatch(1);var finish=new java.util.concurrent.CountDownLatch(1);
  var vfs=new ScopedStorageFixture(root,0,0,3,0) {
   @Override void deleteDestination(Path path) throws IOException {
    if(path.getFileName().toString().equals("first")) {
     deleting.countDown();try {if(!finish.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("timeout");}
     catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException(ex);}
    }
    super.deleteDestination(path);
   }
  };
  var first=session("delete");var other=session("other");
  vfs.create(first,"first",null,out -> out.write(new byte[2]));
  try(var executor=java.util.concurrent.Executors.newSingleThreadExecutor()) {
   var task=executor.submit(() -> {complete(vfs, first);return null;});
   try {
    assertThat(deleting.await(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
    vfs.create(other,"one",null,out -> out.write(1));
    assertThatThrownBy(() -> vfs.create(other,"full",null,out -> out.write(1))).hasMessageContaining("max-engine-size");
   } finally {finish.countDown();}
   task.get(10,java.util.concurrent.TimeUnit.SECONDS);
  }
  vfs.create(other,"two",null,out -> out.write(new byte[2]));
 }

 @Test void activeEmptyWriterReservesItsSlot() throws Exception {
  var vfs=new ScopedStorageFixture(root,0,0,0,1);var current=session("slot-active");
  vfs.create(current,"first",null,out -> {
   assertThatThrownBy(() -> vfs.create(current,"second",null,other -> {})).hasMessageContaining("max-resources-per-session");
   out.write(new byte[0]);
  });
  assertThatThrownBy(() -> vfs.create(current,"second",null,out -> {})).hasMessageContaining("max-resources-per-session");
  complete(vfs,current); vfs.create(session("slot-next"),"second",null,out -> {});
 }
}
