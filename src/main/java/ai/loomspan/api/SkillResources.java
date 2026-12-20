package ai.loomspan.api;
import org.springframework.lang.Nullable;
import java.io.*;
/** Mission-owned creation and resolution. The original mission governs helper-thread access.
 * Access ends when owning work returns, on cancellation or at session completion.
 * Callers own source streams; writer output is usable only during its callback. */
public interface SkillResources {
 SkillResource create(@Nullable String path, @Nullable String contentType, InputStream input) throws IOException;
 SkillResource create(@Nullable String path, @Nullable String contentType, ResourceWriter writer) throws IOException;
 SkillResource resolve(Object value);
}
