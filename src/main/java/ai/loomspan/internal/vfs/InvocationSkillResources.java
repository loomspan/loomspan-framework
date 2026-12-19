package ai.loomspan.internal.vfs;
import ai.loomspan.api.*;
import ai.loomspan.internal.core.LoomspanSession;
import java.io.*;
import java.util.Objects;
/** Captured authority independent of ambient thread binding. */
final class InvocationSkillResources implements SkillResources {
 private final SessionLocalVirtualFileSystem vfs;
 private final LoomspanSession session;
 private final ResourceInvocation invocation;
 InvocationSkillResources(SessionLocalVirtualFileSystem vfs, LoomspanSession session, ResourceInvocation invocation) {
  this.vfs=Objects.requireNonNull(vfs); this.session=Objects.requireNonNull(session); this.invocation=Objects.requireNonNull(invocation);
 }
 public SkillResource create(String path, String type, InputStream input) throws IOException {
  Objects.requireNonNull(input); return create(path, type, output -> input.transferTo(output));
 }
 public SkillResource create(String path, String type, ResourceWriter writer) throws IOException {
  return vfs.create(session, path, type, writer, invocation);
 }
 public SkillResource resolve(Object value) {
  try { invocation.requireActive(); session.resourceLifetime().requireActive(); }
  catch(IOException ex) { throw new UncheckedIOException(ex); }
  if(value instanceof StoredResource handle) return vfs.resolveHandle(session, handle, invocation);
  if(value instanceof String ref) return vfs.resolve(session, VfsRef.parse(ref), invocation);
  throw new IllegalArgumentException("Expected a session reference or Framework resource");
 }
}
