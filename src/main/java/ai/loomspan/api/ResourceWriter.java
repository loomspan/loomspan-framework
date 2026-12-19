package ai.loomspan.api;
import java.io.*;
/** Produces content; destination access is limited to this callback. */
@FunctionalInterface public interface ResourceWriter { void write(OutputStream output) throws IOException; }
