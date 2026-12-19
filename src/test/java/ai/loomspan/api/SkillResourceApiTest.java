package ai.loomspan.api;
import ai.loomspan.api.extensions.v1.SkillExecutorInvocation;
import org.junit.jupiter.api.Test;
import java.io.*;
import static org.assertj.core.api.Assertions.*;
class SkillResourceApiTest {
 @Test void exactSupportedDeclarations() throws Exception {
  assertThat(SkillResources.class.getDeclaredMethods()).hasSize(3);
  for(Class<?> source:java.util.List.of(InputStream.class,ResourceWriter.class)) {
   var method=SkillResources.class.getMethod("create",String.class,String.class,source);
   assertThat(method.getReturnType()).isEqualTo(SkillResource.class);
   assertThat(method.getExceptionTypes()).containsExactly(IOException.class);
   for(int index:new int[]{0,1}) assertThat(method.getParameters()[index].isAnnotationPresent(org.springframework.lang.Nullable.class)).isTrue();
  }
  assertThat(SkillResources.class.getMethod("resolve",Object.class).getReturnType()).isEqualTo(SkillResource.class);
  assertThat(ResourceWriter.class.isAnnotationPresent(FunctionalInterface.class)).isTrue();
  assertThat(ResourceWriter.class.getDeclaredMethods()).hasSize(1);
  assertThat(ResourceWriter.class.getMethod("write",OutputStream.class).getExceptionTypes()).containsExactly(IOException.class);
  assertThat(SkillResource.class.getInterfaces()).containsExactly(org.springframework.core.io.Resource.class);
  assertThat(SkillResource.class.getDeclaredMethods()).hasSize(3);
  assertThat(SkillResource.class.getMethod("reference").isAnnotationPresent(com.fasterxml.jackson.annotation.JsonValue.class)).isTrue();
  assertThat(SkillResource.class.getMethod("sha256").getExceptionTypes()).containsExactly(IOException.class);
  assertThat(SkillExecutorInvocation.class.getMethod("resources").getReturnType()).isEqualTo(SkillResources.class);
 }
}
