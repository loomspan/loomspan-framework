package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.*;
import ai.loomspan.api.SkillInputValidationException;
import org.springframework.core.io.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class SessionHostResourceTest {
    @TempDir Path root;
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"skip", "available", "reset"})
    void streamOperationFailuresRetainReferenceAndOriginalCause(String operation) throws Exception {
        var session = TestLoomspanSessions.withId("stream-failure", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"));
        IOException original = new IOException("host " + operation);
        Resource source = new AbstractResource() {
            public String getDescription() { return "host"; }
            public InputStream getInputStream() { return new InputStream() {
                public int read() { return -1; }
                public long skip(long count) throws IOException { throw original; }
                public int available() throws IOException { throw original; }
                public void reset() throws IOException { throw original; }
            }; }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = vfs.register(session, source, "/host");
            try (var input = handle.getInputStream()) {
                assertThatThrownBy(() -> {
                    switch (operation) {
                        case "skip" -> input.skip(1);
                        case "available" -> input.available();
                        case "reset" -> input.reset();
                        default -> throw new AssertionError(operation);
                    }
                }).isInstanceOf(IOException.class).hasMessageContaining(handle.reference()).hasRootCause(original);
            }
            return null;
        });
    }
    @Test void registrationIsNonreadingAndSharesLazySuccessfulDigest() throws Exception {
        var session = TestLoomspanSessions.withId("host", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"), 3, 3, 3, 1);
        var opens = new AtomicInteger(); var closes = new AtomicInteger();
        Resource source = new AbstractResource() {
            public String getDescription() { return "host"; }
            public InputStream getInputStream() {
                opens.incrementAndGet();
                return new ByteArrayInputStream("abc".getBytes()) { public void close() { closes.incrementAndGet(); } };
            }
            public long contentLength() { throw new AssertionError("opaque length probe"); }
            public boolean exists() { throw new AssertionError("exists probe"); }
            public boolean isReadable() { throw new AssertionError("readability probe"); }
        };
        String ref = TestExecutionBindings.callWithSession(session, () -> {
            var handle = vfs.register(session, source, "/nested/file");
            assertThat(handle.getFilename()).isNull();
            assertThat(handle.contentType()).isEqualTo("application/octet-stream");
            assertThat(opens).hasValue(0);
            assertThat(Files.exists(root.resolve("storage"))).isFalse();
            assertThat(vfs.register(session, handle, "/reuse").reference()).isEqualTo(handle.reference());
            return handle.reference();
        });
        assertThat(ref).matches("ref://[0-9a-f-]{36}");
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = (StoredResource) vfs.resolve(session, ref);
            assertThat(handle.contentLength()).isEqualTo(3);
            assertThat(handle.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
            assertThat(handle.sha256()).isEqualTo(((StoredResource)vfs.resolve(session, ref)).sha256());
            assertThat(opens).hasValue(2); assertThat(closes).hasValue(2);
            vfs.create(session, "copy", null, handle.getInputStream());
            assertThatThrownBy(() -> vfs.create(session, "full", null, out -> {})).isInstanceOf(IOException.class);
            return null;
        });
    }
    @Test void sameNamesRemainIndependentAndCollisionsIncludeCopiedClaims() throws Exception {
        var session = TestLoomspanSessions.withId("names", "default:entry", 2);
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), third = UUID.randomUUID();
        var ids = new ArrayDeque<>(List.of(first, first, second, second, third));
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage")) { UUID nextIdentity() { return ids.remove(); } };
        Path a = Files.createDirectories(root.resolve("a")).resolve("same.txt"), b = Files.createDirectories(root.resolve("b")).resolve("same.txt");
        Files.writeString(a,"a"); Files.writeString(b,"b");
        TestExecutionBindings.callWithSession(session, () -> {
            vfs.create(session, first.toString(), null, out -> out.write(1));
            var left = vfs.register(session, new FileSystemResource(a), "/a");
            var right = vfs.register(session, new FileSystemResource(b), "/b");
            assertThat(left.reference()).isEqualTo("ref://"+second);
            assertThat(right.reference()).isEqualTo("ref://"+third);
            assertThat(left.getFilename()).isEqualTo("same.txt");
            assertThat(left.contentType()).isEqualTo("text/plain");
            assertThat(left.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("a");
            assertThat(right.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).isEqualTo("b");
            return null;
        });
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void failedDigestClosesAndRetriesWithoutCachingFailure(boolean closeFailure) throws Exception {
        var session = TestLoomspanSessions.withId("retry", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"));
        var opens = new AtomicInteger(); var closes = new AtomicInteger();
        IOException original = new IOException("host read failed");
        Resource source = new AbstractResource() {
            public String getDescription() { return "host"; }
            public InputStream getInputStream() {
                int attempt = opens.incrementAndGet();
                return new InputStream() {
                    public int read() throws IOException { if(attempt == 1 && !closeFailure) throw original; return -1; }
                    public void close() throws IOException { closes.incrementAndGet(); if (attempt == 1 && closeFailure) throw original; }
                };
            }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = vfs.register(session, source, "/file");
            assertThatThrownBy(handle::sha256).isInstanceOf(IOException.class).hasMessageContaining(handle.reference()).hasRootCause(original);
            assertThat(closes).hasValue(1);
            assertThat(handle.sha256()).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
            handle.sha256(); assertThat(opens).hasValue(2); assertThat(closes).hasValue(2);
            return null;
        });
    }
    @Test void wrappingPolicyRejectsSingleUseWithoutProbes() {
        for (Resource resource : List.of(new InputStreamResource(InputStream.nullInputStream()),
                new InputStreamResource(InputStream.nullInputStream()) { public boolean isOpen() { return false; } },
                new ByteArrayResource(new byte[0]) { public boolean isOpen() { return true; } })) {
            assertThatThrownBy(() -> VirtualFileSystem.validateWrapping(resource,"/nested/file"))
                .isInstanceOf(SkillInputValidationException.class).hasMessageContaining("/nested/file")
                .hasMessageContaining("FileSystemResource").hasMessageContaining("ByteArrayResource");
        }
    }
    @Test void staleAndForeignFrameworkHandlesCannotBecomeHostRegistrations() throws Exception {
        var session = TestLoomspanSessions.withId("authority", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"));
        var other = new SessionLocalVirtualFileSystem(root.resolve("other"));
        var retained = new java.util.concurrent.atomic.AtomicReference<StoredResource>();
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = vfs.register(session,new ByteArrayResource(new byte[0]),"/file"); retained.set(handle);
            assertThatThrownBy(() -> other.register(session,handle,"/foreign")).isInstanceOf(IOException.class);
            assertThatThrownBy(handle::getFile).isInstanceOf(IOException.class);
            assertThatThrownBy(handle::getURI).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> handle.createRelative("other")).isInstanceOf(IOException.class);
            return null;
        });
        TestExecutionBindings.callWithSession(session, () -> {
            assertThatThrownBy(() -> vfs.register(session,retained.get(),"/stale")).isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(retained.get()::sha256).isInstanceOf(IOException.class);
            return null;
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void admittedEofCompletesMetadataAfterOwnerExpiry(boolean digest) throws Exception {
        var session = TestLoomspanSessions.withId("blocked", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"));
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var closed = new java.util.concurrent.CountDownLatch(1);
        var binding = TestExecutionBindings.missionBinding(session);
        var outcome = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Resource source = new AbstractResource() {
            public String getDescription() { return "blocked"; }
            public InputStream getInputStream() { return new InputStream() {
                public int read() throws IOException {
                    entered.countDown();
                    try { if(!release.await(5,java.util.concurrent.TimeUnit.SECONDS)) throw new IOException("timeout"); }
                    catch(InterruptedException ex) { throw new IOException(ex); }
                    return -1;
                }
                public void close() { closed.countDown(); }
            }; }
        };
        Thread worker = Thread.startVirtualThread(() -> {
            try { ExecutionBindingScope.callWith(binding, () -> {
                var handle = vfs.register(session,source,"/file");
                if(digest) assertThat(handle.sha256()).isEqualTo("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"); else assertThat(handle.contentLength()).isZero();
                return null;
            }); } catch(Throwable ex) { outcome.set(ex); }
        });
        try {
            assertThat(entered.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            session.completeResources();
        } finally { release.countDown(); }
        worker.join(java.time.Duration.ofSeconds(5));
        assertThat(worker.isAlive()).isFalse(); assertThat(outcome.get()).isNull();
        assertThat(closed.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();

    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void metadataScanRejectsNextReadAfterExpiryAndPermitsRetry(boolean digest) throws Exception {
        var session = TestLoomspanSessions.withId("partial", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root);
        var opens = new AtomicInteger();
        var reads = new AtomicInteger();
        var closes = new AtomicInteger();
        Resource source = new AbstractResource() {
            public String getDescription() { return "partial"; }
            public InputStream getInputStream() {
                boolean first = opens.incrementAndGet() == 1;
                return new ByteArrayInputStream(new byte[]{42}) {
                    public int read(byte[] bytes, int offset, int length) {
                        reads.incrementAndGet();
                        int count = super.read(bytes, offset, length);
                        if (first) binding.requireMission().lifecycle().owningReturned();
                        return count;
                    }
                    public void close() { closes.incrementAndGet(); }
                };
            }
        };
        String ref = ExecutionBindingScope.callWith(binding, () -> {
            var handle = vfs.register(session, source, "/file");
            String reference = handle.reference();
            assertThatThrownBy(() -> { if (digest) handle.sha256(); else handle.contentLength(); }).isInstanceOf(IOException.class);
            return reference;
        });
        assertThat(reads).hasValue(1);
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = (StoredResource)vfs.resolve(session, ref);
            if (digest) assertThat(handle.sha256()).hasSize(64); else assertThat(handle.contentLength()).isEqualTo(1);
            return null;
        });
        assertThat(opens).hasValue(2);
    }

    @Test void completedDigestRemainsReusableByAuthorizedConsumer() throws Exception {
        var session = TestLoomspanSessions.withId("cache-owner", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root);
        var opens = new AtomicInteger();
        var original = new java.util.concurrent.atomic.AtomicReference<StoredResource>();
        var source = new ByteArrayResource(new byte[]{1,2,3}) {
            public InputStream getInputStream() {
                opens.incrementAndGet();
                return new ByteArrayInputStream(new byte[]{1,2,3}) {
                    public int read(byte[] bytes, int offset, int length) {
                        int count = super.read(bytes, offset, length);
                        if (count == -1) binding.requireMission().lifecycle().beginCancellation(binding,
                                new IllegalStateException("cancel at EOF"), () -> "cancelled");
                        return count;
                    }
                };
            }
        };
        String ref = ExecutionBindingScope.callWith(binding, () -> {
            var handle = vfs.register(session, source, "/file"); original.set(handle);
            String reference = handle.reference(); handle.sha256(); return reference;
        });
        assertThatThrownBy(original.get()::sha256).isInstanceOf(IOException.class);
        TestExecutionBindings.callWithSession(session, () -> {
            assertThat(((StoredResource)vfs.resolve(session, ref)).sha256()).hasSize(64); return null;
        });
        assertThat(opens).hasValue(1);
    }

    @Test void terminalCleanupPreservesHostAndRecoversCopiedEngineCapacity() throws Exception {
        var cleaned = new java.util.concurrent.CountDownLatch(1);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"),3,3,3,1) {
            void cleanupCompleted() { cleaned.countDown(); }
        };
        var first = TestLoomspanSessions.withId("first", "default:entry", 2);
        var second = TestLoomspanSessions.withId("second", "default:entry", 2);
        Path original = root.resolve("host.txt"); Files.writeString(original,"abc");
        TestExecutionBindings.callWithSession(first, () -> {
            for(int i=0;i<4;i++) vfs.register(first,new FileSystemResource(original),"/host");
            vfs.create(first,"copy",null,new ByteArrayInputStream("abc".getBytes())); return null;
        });
        first.completeResources();
        assertThat(cleaned.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(Files.readString(original)).isEqualTo("abc");
        TestExecutionBindings.callWithSession(second, () -> {
            assertThat(vfs.create(second,"next",null,new ByteArrayInputStream("abc".getBytes())).contentLength()).isEqualTo(3); return null;
        });
    }

    @Test void hostOnlyTerminalCleanupRevokesReadersWithoutCreatingDirectories() throws Exception {
        var cleaned = new java.util.concurrent.CountDownLatch(1);
        var closed = new java.util.concurrent.CountDownLatch(1);
        var session = TestLoomspanSessions.withId("host-only", "default:entry", 2);
        Path storage = root.resolve("storage"), host = root.resolve("original"); Files.writeString(host,"abc");
        var vfs = new SessionLocalVirtualFileSystem(storage) { void cleanupCompleted() { cleaned.countDown(); } };
        var handle = new java.util.concurrent.atomic.AtomicReference<StoredResource>();
        var stream = new java.util.concurrent.atomic.AtomicReference<InputStream>();
        Resource source = new FileSystemResource(host) {
            public InputStream getInputStream() throws IOException {
                return new FilterInputStream(super.getInputStream()) { public void close() throws IOException { super.close(); closed.countDown(); } };
            }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            handle.set(vfs.register(session,source,"/host")); stream.set(handle.get().getInputStream()); return null;
        });
        assertThat(closed.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        session.completeResources(); assertThat(cleaned.await(5,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        assertThat(storage).doesNotExist(); assertThat(Files.readString(host)).isEqualTo("abc");
        assertThatThrownBy(() -> stream.get().read()).isInstanceOf(IOException.class);
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"open","close"})
    void lazyFailuresRetainReferenceAndOriginalCauseAndPermitRetry(String phase) throws Exception {
        var session = TestLoomspanSessions.withId("io-failure", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root.resolve("storage"));
        IOException original = new IOException("host " + phase);
        var attempts = new AtomicInteger();
        Resource source = new AbstractResource() {
            public String getDescription() { return "host"; }
            public InputStream getInputStream() throws IOException {
                int attempt = attempts.incrementAndGet();
                if(phase.equals("open") && attempt == 1) throw original;
                return new ByteArrayInputStream(new byte[0]) {
                    public void close() throws IOException { if(phase.equals("close") && attempt == 1) throw original; }
                };
            }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            var handle = vfs.register(session,source,"/host");
            assertThatThrownBy(handle::sha256).hasMessageContaining(handle.reference()).hasRootCause(original);
            assertThat(handle.sha256()).hasSize(64); handle.sha256(); assertThat(attempts).hasValue(2);
            return null;
        });
    }
}
