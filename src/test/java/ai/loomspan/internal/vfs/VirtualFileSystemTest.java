package ai.loomspan.internal.vfs;
import ai.loomspan.api.ResourceWriter;

import ai.loomspan.internal.core.LoomspanSession;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VirtualFileSystemTest {

    @TempDir
    Path tempDir;

    @Test
    void resolveStringBridgeDelegatesThroughTypedContract() {
        AtomicReference<VfsRef> resolvedRef = new AtomicReference<>();
        VirtualFileSystem vfs = new VirtualFileSystem() {
            @Override public StoredResource register(LoomspanSession session, org.springframework.core.io.Resource source, String fieldPath) { throw new UnsupportedOperationException(); }
            @Override public StoredResource create(LoomspanSession session, String path, String contentType, ResourceWriter writer) {
                throw new UnsupportedOperationException();
            }
            @Override
            public Resource resolve(LoomspanSession session, VfsRef ref) {
                resolvedRef.set(ref);
                return new org.springframework.core.io.ByteArrayResource(ref.raw().getBytes(StandardCharsets.UTF_8));
            }
        };

        Resource resource = vfs.resolve(ai.loomspan.internal.core.TestLoomspanSessions.withId("session-bridge", "default:entry", 2), "ref://artifacts/message.txt");

        assertThat(readUtf8(resource)).isEqualTo("ref://artifacts/message.txt");
        assertThat(resolvedRef.get()).isEqualTo(new VfsRef("ref://artifacts/message.txt", "artifacts/message.txt"));
    }

    @Test
    void isolatesRefsBySessionNamespace() throws Exception {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession first = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-1", "default:entry", 2);
        LoomspanSession second = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-2", "default:entry", 2);

        vfs.create(first, "artifacts/message.txt", null, out -> out.write("hello".getBytes(StandardCharsets.UTF_8)));

        assertThat(vfs.resolve(first, "ref://artifacts/message.txt").getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("hello");
        assertThatThrownBy(() -> vfs.resolve(second, "ref://artifacts/message.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("session-2");
    }

    @Test
    void preservesRawBinaryBytesWithoutTextDecoding() throws Exception {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-binary", "default:entry", 2);

        byte[] expected = new byte[]{0x00, 0x01, (byte) 0xFE, (byte) 0xFF, 0x41};
        vfs.create(session, "artifacts/payload.bin", null, out -> out.write(expected));

        Resource resource = vfs.resolve(session, "ref://artifacts/payload.bin");

        assertThat(StreamUtils.copyToByteArray(resource.getInputStream())).containsExactly(expected);
    }

    @Test
    void rejectsRefsThatEscapeSessionNamespace() {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-escape", "default:entry", 2);

        assertThatThrownBy(() -> vfs.resolve(session, "ref://../other-session/secret.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref");
    }

    @Test
    void rejectsInvalidOrMissingRefSyntax() {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-invalid", "default:entry", 2);

        assertThatThrownBy(() -> vfs.resolve(session, "artifacts/message.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref");
        assertThatThrownBy(() -> vfs.resolve(session, "ref://"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref");
    }

    @Test
    void missingRefsFailWithSessionAwareMessage() {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-missing", "default:entry", 2);

        assertThatThrownBy(() -> vfs.resolve(session, "ref://artifacts/missing.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown ref 'ref://artifacts/missing.txt'")
                .hasMessageContaining("session-missing");
    }

    @Test
    void traversalDefenseRemainsEnforcedByBackend() {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-backend-escape", "default:entry", 2);

        assertThatThrownBy(() -> vfs.resolve(session, VfsRef.parse("ref://../other-session/secret.txt")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref");
    }

    @Test
    void rejectsSessionIdsThatEscapeTheConfiguredVfsRoot() {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("../escaped-session", "default:entry", 2);

        assertThatThrownBy(() -> vfs.resolve(session, "ref://artifacts/secret.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unknown ref");
    }

    @Test
    void resolvesNestedPathsInsideSameSessionNamespace() throws Exception {
        SessionLocalVirtualFileSystem vfs = new ScopedStorageFixture(tempDir);
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.withId("session-nested", "default:entry", 2);

        vfs.create(session, "artifacts/reports/2026/summary.txt", null, out -> out.write("nested hello".getBytes(StandardCharsets.UTF_8)));

        Resource resource = vfs.resolve(session, "ref://artifacts/reports/2026/summary.txt");

        assertThat(readUtf8(resource)).isEqualTo("nested hello");
    }

    private String readUtf8(Resource resource) {
        try {
            return StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
        }
        catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
