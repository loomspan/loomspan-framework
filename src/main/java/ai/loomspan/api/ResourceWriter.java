package ai.loomspan.api;
import java.io.*;
/** Produces content; destination access is limited to this callback.
 * Successful close, verification and final mission authorization are required for publication. */
@FunctionalInterface public interface ResourceWriter { void write(OutputStream output) throws IOException; }
