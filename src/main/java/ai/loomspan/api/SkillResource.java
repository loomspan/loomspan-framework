package ai.loomspan.api;
import com.fasterxml.jackson.annotation.JsonValue;
import org.springframework.core.io.Resource;
import java.io.IOException;
/** Read-only resource governed by its original owning mission.
 * Published content belongs to the session until completion; closing readers does not release it. */
public interface SkillResource extends Resource {
 @JsonValue String reference();
 String contentType();
 String sha256() throws IOException;
}
