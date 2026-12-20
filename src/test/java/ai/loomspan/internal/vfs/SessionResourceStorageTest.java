package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.TestLoomspanSessions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Assumptions;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;

class SessionResourceStorageTest
{
    @TempDir Path root;
    private final ai.loomspan.internal.core.LoomspanSession session = TestLoomspanSessions.withId("owned-session", "default:entry", 2);
    private Path directory() { return root.resolve(session.entryNamespace()).resolve(session.getSessionId()); }

    @Test void encodingAndMetadataAndCallerOwnership() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        AtomicBoolean closed = new AtomicBoolean();
        var source = new ByteArrayInputStream("abc".getBytes()) { @Override public void close() { closed.set(true); } };
        var resource = vfs.create(session, "résumé/April %.pdf", "text/plain;charset=UTF-8", source);
        assertThat(closed).isFalse();
        assertThat(resource.reference()).isEqualTo("ref://r%C3%A9sum%C3%A9/April%20%25.pdf");
        assertThat(resource.getFilename()).isEqualTo("April %.pdf");
        assertThat(resource.contentLength()).isEqualTo(3);
        assertThat(resource.sha256()).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(resource.contentType()).isEqualTo("text/plain;charset=UTF-8");
        try (var first = resource.getInputStream(); var second = resource.getInputStream())
        { assertThat(first.read()).isEqualTo('a'); assertThat(first.read()).isEqualTo('b'); assertThat(second.read()).isEqualTo('a'); }
        assertThatThrownBy(resource::getFile).isInstanceOf(IOException.class);
        assertThatThrownBy(resource::getURL).isInstanceOf(IOException.class);
        assertThatThrownBy(resource::getURI).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> resource.createRelative("other")).isInstanceOf(IOException.class);
        assertThat(resource).isNotInstanceOf(org.springframework.core.io.WritableResource.class);
        assertThat(vfs.resolve(session, resource.reference())).isNotSameAs(resource);
    }

    @Test void unnamedAndMimeValidation() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        assertThatThrownBy(() -> vfs.create(session, "same.pdf", "text/*", out -> {})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vfs.create(session, "same.pdf", "garbage", out -> {})).isInstanceOf(IllegalArgumentException.class);
        assertThat(vfs.create(session, "same.pdf", null, out -> {}).contentType()).isEqualTo("application/pdf");
        var first = vfs.create(session, null, null, out -> {});
        var second = vfs.create(session, null, null, out -> {});
        assertThat(first.reference()).isNotEqualTo(second.reference());
        assertThat(first.getFilename()).isNull();
        assertThat(first.contentLength()).isZero();
        assertThat(first.contentType()).isEqualTo("application/octet-stream");
    }

    @Test void onlyPublishedRegistryEntriesResolveAndForeignDirectoryIsNotAdopted() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        vfs.create(session, "published", null, out -> out.write(1));
        Files.writeString(directory().resolve("unregistered"), "secret");
        assertThatThrownBy(() -> vfs.resolve(session, "ref://unregistered")).isInstanceOf(IllegalArgumentException.class);
        var foreign = new ScopedStorageFixture(root);
        assertThatThrownBy(() -> foreign.create(TestLoomspanSessions.withId(session.getSessionId(), "default:entry", 2), "foreign", null, out -> {})).isInstanceOf(FileAlreadyExistsException.class);
        assertThat(Files.readString(directory().resolve("unregistered"))).isEqualTo("secret");
    }

    @Test void concurrentClaimAndPendingLookup() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor())
        {
            var winner = executor.submit(() -> vfs.create(session, "same", null, out -> {
                entered.countDown();
                try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Timed out"); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException(ex); }
                out.write(42);
            }));
            try
            {
                assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> vfs.resolve(session, "ref://same")).isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> vfs.create(session, "same", null, out -> {})).isInstanceOf(IOException.class).hasMessageContaining("same");
            }
            finally { release.countDown(); }
            assertThat(winner.get(10, TimeUnit.SECONDS).getContentAsByteArray()).containsExactly((byte)42);
            assertThatThrownBy(() -> vfs.create(session, "same", null, out -> {})).isInstanceOf(IOException.class);
        }
    }

    @Test void callbackAndSourceFailureCleanUpForRetry() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        IOException cause = new IOException("source failed");
        assertThatThrownBy(() -> vfs.create(session, "failed", null, out -> { out.write(1); throw cause; })).isSameAs(cause);
        assertThatThrownBy(() -> vfs.resolve(session, "ref://failed")).isInstanceOf(IllegalArgumentException.class);
        assertThat(vfs.create(session, "failed", null, out -> out.write(2)).getContentAsByteArray()).containsExactly((byte)2);
        assertThatThrownBy(() -> vfs.create(session, "source", null, new InputStream() { public int read() throws IOException { throw cause; } })).isSameAs(cause);
        vfs.create(session, "source", null, out -> {});
    }

    @Test void swallowedWriteAndCloseFailuresNeverPublish() throws Exception
    {
        for (boolean closeFailure : new boolean[]{false, true})
        {
            var session = TestLoomspanSessions.withId("owned-session", "default:entry", 2);
            var vfs = new ScopedStorageFixture(root.resolve(Boolean.toString(closeFailure)))
            {
                @Override OutputStream openDestination(Path path) throws IOException
                {
                    var real = super.openDestination(path);
                    return new FilterOutputStream(real)
                    {
                        @Override public void write(byte[] bytes, int offset, int length) throws IOException
                        { if (!closeFailure) throw new IOException("write failed"); out.write(bytes, offset, length); }
                        @Override public void close() throws IOException { super.close(); if (closeFailure) throw new IOException("close failed"); }
                    };
                }
            };
            assertThatThrownBy(() -> vfs.create(session, "failed", null, out -> { try { out.write(new byte[]{1}); } catch (IOException ignored) {} }))
                    .isInstanceOf(IOException.class).hasMessageContaining(closeFailure ? "close failed" : "write failed");
            assertThatThrownBy(() -> vfs.resolve(session, "ref://failed")).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void failedDiscardRetainsClaimAndOriginalCause() throws Exception
    {
        var vfs = new ScopedStorageFixture(root) { @Override void deleteDestination(Path path) throws IOException { throw new IOException("delete failed"); } };
        IOException failure = new IOException("producer failed");
        assertThatThrownBy(() -> vfs.create(session, "retained", null, out -> { throw failure; })).isSameAs(failure);
        assertThat(failure.getSuppressed()).hasSize(1);
        assertThat(Files.exists(directory().resolve("retained"))).isTrue();
        assertThatThrownBy(() -> vfs.create(session, "retained", null, out -> {})).isInstanceOf(IOException.class).hasMessageContaining("claimed");
    }

    @Test void swallowedWriteFailureRemainsPrimaryWhenCloseAlsoFails() throws Exception
    {
        IOException writeFailure = new IOException("write failed");
        var vfs = new ScopedStorageFixture(root)
        {
            @Override OutputStream openDestination(Path path) throws IOException
            {
                var real = super.openDestination(path);
                return new FilterOutputStream(real)
                {
                    @Override public void write(byte[] bytes, int offset, int length) throws IOException { throw writeFailure; }
                    @Override public void close() throws IOException { out.close(); throw new IOException("close failed"); }
                };
            }
        };
        assertThatThrownBy(() -> vfs.create(session, "failed", null, out -> { try { out.write(new byte[]{1}); } catch (IOException ignored) {} }))
                .isSameAs(writeFailure);
        assertThat(writeFailure.getSuppressed()).singleElement().satisfies(ex -> assertThat(ex).hasMessage("close failed"));
    }

    @Test void replacedPublishedFileCannotOpen() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        var published = vfs.create(session, "file", null, out -> out.write(1));
        Files.move(directory().resolve("file"), directory().resolve("old"));
        Files.writeString(directory().resolve("file"), "foreign");
        assertThatThrownBy(published::getInputStream).isInstanceOf(IOException.class);
    }

    @Test void emptyForeignDirectoryAndConcurrentInitialization() throws Exception
    {
        Files.createDirectories(directory());
        var foreign = new ScopedStorageFixture(root);
        assertThatThrownBy(() -> foreign.create(session, "file", null, out -> {})).isInstanceOf(FileAlreadyExistsException.class);
        try (var children = Files.list(directory())) { assertThat(children.findAny()).isEmpty(); }
        var vfs = new ScopedStorageFixture(root.resolve("fresh"));
        var freshSession = TestLoomspanSessions.withId("fresh-session", "default:entry", 2);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor())
        {
            var start = new CountDownLatch(1);
            var first = executor.submit(() -> { start.await(); return vfs.create(freshSession, "first", null, out -> out.write(1)); });
            var second = executor.submit(() -> { start.await(); return vfs.create(freshSession, "second", null, out -> out.write(2)); });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS).getContentAsByteArray()).containsExactly((byte)1);
            assertThat(second.get(10, TimeUnit.SECONDS).getContentAsByteArray()).containsExactly((byte)2);
        }
    }

    @Test void replacedParentDirectoryCannotGrantAccess() throws Exception
    {
        var vfs = new ScopedStorageFixture(root);
        var published = vfs.create(session, "nested/file", null, out -> out.write(1));
        Files.move(directory().resolve("nested"), directory().resolve("old"));
        Files.createDirectory(directory().resolve("nested"));
        Path foreign = Files.writeString(directory().resolve("nested/file"), "foreign");
        assertThatThrownBy(published::getInputStream).isInstanceOf(IOException.class);
        assertThat(Files.readString(foreign)).isEqualTo("foreign");
    }

    @Test void namespaceSessionAndFinalLinksCannotGrantAccess() throws Exception
    {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Files.writeString(outside.resolve("secret"), "outside");
        for (boolean namespace : new boolean[]{true, false})
        {
            Path configured = Files.createDirectory(root.resolve(namespace ? "namespace" : "session"));
            Path link = configured.resolve(session.entryNamespace());
            if (!namespace) { Files.createDirectory(link); link = link.resolve(session.getSessionId()); }
            try { Files.createSymbolicLink(link, outside); }
            catch (IOException | UnsupportedOperationException | SecurityException ex) { Assumptions.abort("Platform cannot create links: " + ex); }
            var vfs = new ScopedStorageFixture(configured);
            var linkSession = TestLoomspanSessions.withId(session.getSessionId(), "default:entry", 2);
            assertThatThrownBy(() -> vfs.create(linkSession, "secret", null, out -> out.write(9))).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> vfs.resolve(linkSession, "ref://secret")).isInstanceOf(IllegalArgumentException.class);
        }
        var vfs = new ScopedStorageFixture(root.resolve("final"));
        var published = vfs.create(session, "secret", null, out -> out.write(1));
        Path file = root.resolve("final").resolve(session.entryNamespace()).resolve(session.getSessionId()).resolve("secret");
        Files.delete(file); Files.createSymbolicLink(file, outside.resolve("secret"));
        assertThatThrownBy(() -> vfs.resolve(session, published.reference())).isInstanceOf(UncheckedIOException.class);
        assertThatThrownBy(published::getInputStream).isInstanceOf(IOException.class);
        assertThat(Files.readString(outside.resolve("secret"))).isEqualTo("outside");
    }

    @Test void filesystemLinksAreRejectedAtCreationAndRead() throws Exception
    {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path probe = root.resolve("probe-link");
        try { Files.createSymbolicLink(probe, outside); }
        catch (IOException | UnsupportedOperationException | SecurityException ex) { Assumptions.abort("Platform cannot create links: " + ex); }
        Files.delete(probe);
        var vfs = new ScopedStorageFixture(root.resolve("store"));
        var resource = vfs.create(session, "nested/file", null, out -> out.write(1));
        Path owned = root.resolve("store").resolve(session.entryNamespace()).resolve(session.getSessionId());
        Files.move(owned.resolve("nested"), owned.resolve("old"));
        Files.writeString(outside.resolve("file"), "outside");
        Files.createSymbolicLink(owned.resolve("nested"), outside);
        assertThatThrownBy(resource::getInputStream).isInstanceOf(IOException.class);
        assertThatThrownBy(() -> vfs.create(session, "nested/new", null, out -> out.write(9))).isInstanceOf(IOException.class);
        assertThat(Files.exists(outside.resolve("new"))).isFalse();
        assertThat(Files.readString(outside.resolve("file"))).isEqualTo("outside");
    }
}
