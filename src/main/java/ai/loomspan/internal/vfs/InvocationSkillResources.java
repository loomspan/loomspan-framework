package ai.loomspan.internal.vfs;
import ai.loomspan.api.*;
import ai.loomspan.internal.core.LoomspanSession;
import java.io.*;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import org.springframework.util.MimeTypeUtils;
/** Captured authority independent of ambient thread binding. */
final class InvocationSkillResources implements SkillResources {
 private final SessionLocalVirtualFileSystem vfs;
 private final LoomspanSession session;
 private final ResourceOwner invocation;
 InvocationSkillResources(SessionLocalVirtualFileSystem vfs, LoomspanSession session, ResourceOwner invocation) {
  this.vfs=Objects.requireNonNull(vfs); this.session=Objects.requireNonNull(session); this.invocation=Objects.requireNonNull(invocation);
 }
 public SkillResource create(String path, String type, InputStream input) throws IOException {
  Objects.requireNonNull(input); return create(path, type, output -> input.transferTo(output));
 }
 public SkillResource create(String path, String type, ResourceWriter writer) throws IOException {
  return vfs.create(session, path, type, writer, invocation);
 }
 public SkillResource resolve(Object value) {
  try { invocation.requireActive(); session.requireResourcesActive(); }
  catch(IOException ex) { throw new UncheckedIOException(ex); }
  if(value instanceof StoredResource handle) return vfs.resolveHandle(session, handle, invocation);
  if(value instanceof String ref) return vfs.resolve(session, VfsRef.parse(ref), invocation);
  if(value instanceof Map<?,?> descriptor) return describe(descriptor);
  throw new IllegalArgumentException("Expected a session reference, resource descriptor or Framework resource");
 }
 static void validateDescriptor(Map<?,?> descriptor) {
  descriptorMetadata(descriptor);
 }
 private record Descriptor(VfsRef ref, String filename, String type) {}
 private static Descriptor descriptorMetadata(Map<?,?> descriptor) {
  for(Object key:descriptor.keySet())
   if(!(key instanceof String) || !Set.of("$resource","filename","contentType").contains(key))
    throw new IllegalArgumentException("Unknown resource descriptor property: "+key);
  if(!(descriptor.get("$resource") instanceof String reference))
   throw new IllegalArgumentException("$resource must be a complete session reference string");
  VfsRef ref;
  try { ref=VfsRef.parse(reference); }
  catch(IllegalArgumentException ex) { throw new IllegalArgumentException("Invalid $resource: "+ex.getMessage(),ex); }
  String filename=optionalString(descriptor,"filename"), type=optionalString(descriptor,"contentType");
  if(filename!=null && (filename.isBlank() || filename.equals(".") || filename.equals("..")
    || filename.indexOf('/')>=0 || filename.indexOf('\\')>=0 || filename.codePoints().anyMatch(Character::isISOControl)))
   throw new IllegalArgumentException("Invalid filename: "+filename);
  if(type!=null) try { type=SessionLocalVirtualFileSystem.mime(type,null); }
  catch(IllegalArgumentException ex) { throw new IllegalArgumentException("Invalid contentType: "+ex.getMessage(),ex); }
  return new Descriptor(ref, filename, type);
 }
 private SkillResource describe(Map<?,?> descriptor) {
  var metadata=descriptorMetadata(descriptor);
  String filename=metadata.filename(), type=metadata.type();
  var original=vfs.resolve(session,metadata.ref(),invocation);
  if(filename==null) filename=original.getFilename();
  if(type==null) {
   String stored=original.contentType();
   var parsed=stored==null ? null : MimeTypeUtils.parseMimeType(stored);
   type=parsed!=null && !(parsed.getType().equalsIgnoreCase("application") && parsed.getSubtype().equalsIgnoreCase("octet-stream"))
     ? stored : SessionLocalVirtualFileSystem.mime(null,filename);
  }
  return original.view(invocation,filename,type);
 }
 private static String optionalString(Map<?,?> descriptor,String property) {
  Object value=descriptor.get(property);
  if(value==null || value instanceof String) return (String)value;
  throw new IllegalArgumentException(property+" must be a string or null");
 }
}
