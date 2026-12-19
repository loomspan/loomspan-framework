package ai.loomspan.internal.vfs;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VfsRefTest {

    @Test void strictEncodingAndSingleDecoding() {
        String[][] cases = {{"April Invoice.pdf", "April%20Invoice.pdf"},
                {"April%20Invoice.pdf", "April%2520Invoice.pdf"}, {"a+b.pdf", "a%2Bb.pdf"},
                {"résumé.pdf", "r%C3%A9sum%C3%A9.pdf"}, {"nested/-._~AZ09", "nested/-._~AZ09"}};
        for (String[] value : cases) {
            assertThat(VfsRef.named(value[0]).raw()).isEqualTo("ref://" + value[1]);
            assertThat(VfsRef.parse("ref://" + value[1]).relativePath()).isEqualTo(value[0]);
        }
        assertThat(VfsRef.parse("ref://a+b.pdf").relativePath()).isEqualTo("a+b.pdf");
        assertThat(VfsRef.parse("ref://%61.pdf").relativePath()).isEqualTo("a.pdf");
    }

    @Test void invalidNaturalPathsAndReferences() {
        assertThatThrownBy(() -> VfsRef.parse("ref://%４１")).isInstanceOf(IllegalArgumentException.class);
        for (String path : new String[]{"", "/a", "a/", "a//b", "a\\b", ".", "..", "a/../b", "C:/a", "a\u0000b", "\uD800"})
            assertThatThrownBy(() -> VfsRef.named(path)).as(path).isInstanceOf(IllegalArgumentException.class);
        for (String text : new String[]{"ref://a b", "ref://a%", "ref://a%2", "ref://a%GG", "ref://%C0%AF", "ref://%FF", "ref://a%2Fb", "ref://a%5Cb", "ref://%2E", "ref://%2e%2E", "ref://a//b"})
            assertThatThrownBy(() -> VfsRef.parse(text)).as(text).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parseRejectsMissingSchemeOrEmptyPayload() {
        assertThatThrownBy(() -> VfsRef.parse("artifacts/file.txt"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref")
                .hasMessageContaining("ref://");

        assertThatThrownBy(() -> VfsRef.parse("ref://"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref")
                .hasMessageContaining("must not be empty");
    }

    @Test
    void parsePreservesCanonicalLogicalPathForValidRefs() {
        VfsRef ref = VfsRef.parse("ref://artifacts/reports/2026/summary.txt");

        assertThat(ref.raw()).isEqualTo("ref://artifacts/reports/2026/summary.txt");
        assertThat(ref.relativePath()).isEqualTo("artifacts/reports/2026/summary.txt");
    }

    @Test
    void rejectsDotAndBackslashComponentsRatherThanRepairingThem() {
        assertThatThrownBy(() -> VfsRef.parse("ref://reports/./invoice.pdf"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VfsRef.parse("ref://reports\\invoice.pdf"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parseRejectsRefsThatCollapseToEmptyLogicalPaths() {
        assertThatThrownBy(() -> VfsRef.parse("ref://./"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref")
                .hasMessageContaining("Malformed ref");

        assertThatThrownBy(() -> VfsRef.parse("ref://artifacts/.."))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Malformed ref")
                .hasMessageContaining("Malformed ref");
    }
}
