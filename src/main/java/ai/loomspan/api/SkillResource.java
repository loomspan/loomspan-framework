package ai.loomspan.api;
import com.fasterxml.jackson.annotation.JsonValue;
import org.springframework.core.io.Resource;
import java.io.IOException;
/** Read-only resource governed by its original owning mission.
 * Each stream operation authorizes entry. Admitted I/O may complete after expiry, including an entire document.
 * New operations fail after expiry; close remains available. Metadata authorizes entry, and an admitted EOF
 * may complete a scan. Only complete successful digests are cached for authorized consumers. Hosts own content stability.
 * Expiry requests best-effort close after active operations settle; stuck I/O or close may retain resources indefinitely.
 * Published content belongs to the session until completion; closing readers does not release it. */
public interface SkillResource extends Resource {
 @JsonValue String reference();
 String contentType();
 String sha256() throws IOException;
}
