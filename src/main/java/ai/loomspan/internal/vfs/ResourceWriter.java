package ai.loomspan.internal.vfs;

import java.io.IOException;
import java.io.OutputStream;

/** Checked internal streaming producer. */
@FunctionalInterface
public interface ResourceWriter
{
    void write(OutputStream destination) throws IOException;
}
