package ai.loomspan.api;
import org.springframework.lang.Nullable;
import java.io.*;
/** Mission-owned creation and resolution. The original mission governs helper-thread access.
 * Access ends when owning work returns, on cancellation or at session completion.
 * Creation requires successful close and verification. Final mission eligibility at publication
 * determines whether expiry prevents publication; later expiry cannot undo publication.
 * Published paths and capacity remain owned until session completion, which fences access
 * immediately and requests asynchronous physical reclamation. Failed reclamation retains capacity.
 * Readers follow the operation admission and settlement contract in {@link SkillResource}.
 * Callers own source streams; writer output is usable only during its callback. */
public interface SkillResources {
 SkillResource create(@Nullable String path, @Nullable String contentType, InputStream input) throws IOException;
 SkillResource create(@Nullable String path, @Nullable String contentType, ResourceWriter writer) throws IOException;
 /** Resolves a complete session reference, a live Framework handle, or a closed JSON map
  * with required {@code $resource} reference and optional {@code filename}/{@code contentType}
  * strings (null means unspecified). Descriptor metadata applies only to the returned view;
  * resolving a live handle retains its metadata, while its reference selects original metadata.
  * Resolution preserves content identity and ownership without reading or copying content. */
 SkillResource resolve(Object value);
}
