package ai.loomspan.api;
import org.springframework.lang.Nullable;
import java.io.*;
/** Invocation-scoped creation and resolution. Callers own source streams. */
public interface SkillResources {
 SkillResource create(@Nullable String path, @Nullable String contentType, InputStream input) throws IOException;
 SkillResource create(@Nullable String path, @Nullable String contentType, ResourceWriter writer) throws IOException;
 SkillResource resolve(Object value);
}
