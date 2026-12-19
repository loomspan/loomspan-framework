package ai.loomspan.internal.runtime.attachment;

import ai.loomspan.autoconfigure.AiDriver;
import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.runtime.input.SkillInputContractResolver;
import ai.loomspan.internal.skill.EffectiveSkillExecutionConfiguration;
import ai.loomspan.internal.skill.YamlSkillDefinition;
import ai.loomspan.internal.skill.YamlSkillManifest;
import ai.loomspan.internal.vfs.DefaultRefResolver;
import ai.loomspan.internal.vfs.SessionLocalVirtualFileSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.util.unit.DataSize;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DefaultMissionInputMaterializerTest
{
 @Test void storedContentCanExceedAttachmentMaximum() throws Exception {
  var session=ai.loomspan.internal.core.TestLoomspanSessions.create(8,"default:test-entry");
  ai.loomspan.internal.core.TestExecutionBindings.callWithSession(session, () -> {
  var vfs=new SessionLocalVirtualFileSystem(tempDir,0,0,jpegBytes().length,1);
  var stored=vfs.create(session,"image.jpg",null,out -> out.write(jpegBytes()));
  try(var input=stored.getInputStream()) { assertThat(input.readAllBytes()).isEqualTo(jpegBytes()); }
  var materializer=new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs),new SkillInputContractResolver(),DataSize.ofBytes(1));
  assertThatThrownBy(() -> materializer.materialize(session,definition(),"read",Map.of("image",stored.reference())))
   .isInstanceOf(IllegalArgumentException.class);
  try(var input=stored.getInputStream()) { assertThat(input.readAllBytes()).isEqualTo(jpegBytes()); }
  return null;
  });
 }

    @Test void referenceOnlyHostInputUsesOneReferenceForPlanningAndChildBinding() throws Exception {
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry");
        ai.loomspan.internal.core.TestExecutionBindings.callWithSession(session, () -> {
            var opens = new java.util.concurrent.atomic.AtomicInteger();
            var host = new ByteArrayResource(new byte[]{1,2,3}) {
                public String getFilename() { return "large.bin"; }
                public java.io.InputStream getInputStream() throws java.io.IOException { opens.incrementAndGet(); return super.getInputStream(); }
            };
            var vfs = new SessionLocalVirtualFileSystem(tempDir);
            var materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs));
            var def = definition();
            var manifest = new YamlSkillManifest();
            manifest.setName("forwarder"); manifest.setDescription("forwarder"); manifest.setModel("model");
            manifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","properties":{"file":{"type":"string","x-loomspan-resource":true}}}
                """));
            def = new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default", new ByteArrayResource(new byte[0]), manifest,
                new EffectiveSkillExecutionConfiguration("model", "test-connection", AiDriver.OPENAI, "gpt-4.1-mini", null));
            var original = Map.<String,Object>of("file",host);
            var rendered = materializer.materialize(session, def, "route", original);
            String ref = (String) rendered.preparedInput().get("file");
            assertThat(ref).matches("ref://[0-9a-f-]{36}");
            assertThat(rendered.traceSafeInput()).containsEntry("file",ref);
            assertThat(rendered.userText()).contains(ref);
            assertThat(rendered.attachments()).isEmpty();
            assertThat(original).containsEntry("file",host);
            assertThat(opens).hasValue(0);
            var second = materializer.materialize(session,def,"route",rendered.preparedInput());
            assertThat(second.preparedInput()).containsEntry("file",ref);
            assertThat(opens).hasValue(0);
            try (var input = vfs.resolve(session, ref).getInputStream()) { assertThat(input.readAllBytes()).containsExactly(1,2,3); }
            assertThat(opens).hasValue(1);
            return null;
        });
    }

    @Test void managedMimeOverrideWinsIncludingParameters() throws Exception {
        var session = ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry");
        ai.loomspan.internal.core.TestExecutionBindings.callWithSession(session, () -> {
            var vfs = new SessionLocalVirtualFileSystem(tempDir);
            var stored = vfs.create(session,"misleading.jpg","application/pdf; profile=MixedCase", out -> out.write(new byte[0]));
            var rendered = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs)).materialize(session,definition(),"read",Map.of("image",stored.reference()));
            assertThat(rendered.attachments().getFirst().contentType()).isEqualTo(stored.contentType());
            assertThat(rendered.attachments().getFirst().sizeBytes()).isZero();
            return null;
        });
    }

    @Test void directManagedAttachmentsCannotCrossSessions() throws Exception {
        var owner = ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry");
        var receiver = ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry");
        var vfs = new SessionLocalVirtualFileSystem(tempDir);
        ai.loomspan.internal.core.TestExecutionBindings.callWithSession(owner, () -> {
            var stored = vfs.create(owner,"document.pdf",null,out -> out.write(1));
            java.util.concurrent.CompletableFuture.runAsync(() -> ai.loomspan.internal.core.TestExecutionBindings.callWithSession(receiver, () -> {
                assertThatThrownBy(() -> new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs))
                    .materialize(receiver,definition(),"read",Map.of("image",stored))).isInstanceOf(RuntimeException.class);
                return null;
            })).join();
            return null;
        });
    }

    @TempDir
    Path tempDir;

    @Test
    void materializesRefAttachmentToDescriptorAndResource() throws Exception
    {
        LoomspanSession session = ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry");
        ai.loomspan.internal.core.TestExecutionBindings.callWithSession(session, () -> {
        SessionLocalVirtualFileSystem vfs = new SessionLocalVirtualFileSystem(tempDir);
        var stored = vfs.create(session, "forms/ticket %.jpg", null, out -> out.write(jpegBytes()));
        DefaultMissionInputMaterializer materializer = new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs), new SkillInputContractResolver(), DataSize.ofMegabytes(1));

        RenderedMissionInput rendered = materializer.materialize(
                session,
                definition(),
                "Extract ticket",
                Map.of("image", stored.reference()));

        assertThat(rendered.attachments()).hasSize(1);
        assertThat(rendered.attachments().get(0).resource()).isNotSameAs(stored);
        assertThat(rendered.traceSafeInput().get("image")).isInstanceOf(Map.class);
        assertThat(rendered.userText()).contains("\"attachment\" : true", "\"contentType\" : \"image/jpeg\"");
        assertThat(rendered.userText()).doesNotContain("image-bytes");
        return null;
        });
    }

    @Test
    void deliversActualFilenameContentType()
    {
        ByteArrayResource text = new ByteArrayResource("not image".getBytes())
        {
            @Override
            public String getFilename()
            {
                return "not-image.txt";
            }
        };

        assertThat(materializer(DataSize.ofMegabytes(1)).materialize(
                ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry"), definition(), "Extract ticket", Map.of("image", text))
                .attachments().getFirst().contentType()).isEqualTo("text/plain");
    }

    @Test
    void deliversWithoutSignaturePolicy()
    {
        ByteArrayResource textNamedJpeg = new ByteArrayResource("not really a jpeg".getBytes())
        {
            @Override
            public String getFilename()
            {
                return "ticket.jpg";
            }
        };

        assertThat(materializer(DataSize.ofMegabytes(1)).materialize(
                ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry"), definition(), "Extract ticket", Map.of("image", textNamedJpeg))
                .attachments().getFirst().contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void rejectsOpenStreamResourceBeforeProviderCall()
    {
        InputStreamResource streamResource = new InputStreamResource(new ByteArrayInputStream(jpegBytes()))
        {
            @Override
            public String getFilename()
            {
                return "ticket.jpg";
            }
        };

        assertThatThrownBy(() -> materializer(DataSize.ofMegabytes(1)).materialize(
                ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry"),
                definition(),
                "Extract ticket",
                Map.of("image", streamResource)))
                .isInstanceOf(ai.loomspan.api.SkillInputValidationException.class)
                .hasMessageContaining("Single-use");
    }

    @Test
    void rejectsMissingRefWithFieldSpecificMessage()
    {
        assertThatThrownBy(() -> materializer(DataSize.ofMegabytes(1)).materialize(
                ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry"),
                definition(),
                "Extract ticket",
                Map.of("image", "ref://forms/missing.jpg")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Attachment field '/image'")
                .hasMessageContaining("ref://forms/missing.jpg");
    }

    @Test
    void rejectsAttachmentAboveConfiguredSizeLimit()
    {
        ByteArrayResource image = new ByteArrayResource(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5})
        {
            @Override
            public String getFilename()
            {
                return "ticket.jpg";
            }
        };

        assertThatThrownBy(() -> materializer(DataSize.ofBytes(3)).materialize(
                ai.loomspan.internal.core.TestLoomspanSessions.create(8, "default:test-entry"),
                definition(),
                "Extract ticket",
                Map.of("image", image)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("image")
                .hasMessageContaining("exceeding configured limit");
    }

    private DefaultMissionInputMaterializer materializer(DataSize maxSize)
    {
        SessionLocalVirtualFileSystem vfs = new SessionLocalVirtualFileSystem(tempDir);
        return new DefaultMissionInputMaterializer(new DefaultRefResolver(vfs), new SkillInputContractResolver(), maxSize);
    }

    private YamlSkillDefinition definition()
    {
        YamlSkillManifest manifest = new YamlSkillManifest();
        manifest.setName("attachment-skill");
        manifest.setDescription("Attachment skill");
        manifest.setModel("model");

        manifest.setInputSchema(ai.loomspan.internal.serialization.LoomspanJacksonCodecs.defaults().schemaTree().readTree("""
                {"type":"object","required":["image"],"additionalProperties":false,"properties":{
                  "image":{"type":"string","x-loomspan-attachment":true}}}
                """));

        return new YamlSkillDefinition(YamlSkillDefinition.Form.MODEL, "default",
                new ByteArrayResource(new byte[0]),
                manifest,
                new EffectiveSkillExecutionConfiguration("model", "test-connection", AiDriver.OPENAI, "gpt-4.1-mini", null));
    }

    private byte[] jpegBytes()
    {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x45, 0x23, 0x11, (byte) 0xFF, (byte) 0xD9};
    }
}
