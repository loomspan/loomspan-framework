package ai.loomspan.internal.runtime.trace;

import ai.loomspan.internal.core.FinalizedTraceArtifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;

public enum ImmediateCompletionRetention implements CompletionGraceRetention
{
    INSTANCE;

    @Override
    public Optional<RetainedArtifact> retainOrDelete(
            Path activePath,
            Path completedPath,
            Instant finalizedAt,
            String traceId,
            String sessionId,
            String generationId) throws IOException
    {
        Files.deleteIfExists(activePath);
        return Optional.empty();
    }

    @Override
    public Optional<ArtifactLease> acquire(FinalizedTraceArtifact artifact)
    {
        return Optional.empty();
    }

    @Override
    public void close()
    {
    }
}
