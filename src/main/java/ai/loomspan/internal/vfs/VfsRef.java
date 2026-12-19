package ai.loomspan.internal.vfs;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

public record VfsRef(String raw, String relativePath)
{
    static VfsRef named(String path)
    {
        validate(path);
        StringBuilder encoded = new StringBuilder("ref://");
        for (byte value : utf8(path))
        {
            int b = value & 255;
            if (b == '/' || b >= 'a' && b <= 'z' || b >= 'A' && b <= 'Z'
                    || b >= '0' && b <= '9' || "-._~".indexOf(b) >= 0) encoded.append((char) b);
            else encoded.append('%').append("0123456789ABCDEF".charAt(b >>> 4)).append("0123456789ABCDEF".charAt(b & 15));
        }
        return new VfsRef(encoded.toString(), path);
    }

    public static VfsRef parse(String raw)
    {
        Objects.requireNonNull(raw, "ref must not be null");
        if (!raw.startsWith("ref://") || raw.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)))
            throw malformed(raw);
        StringBuilder decoded = new StringBuilder();
        for (String component : raw.substring(6).split("/", -1))
        {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int i = 0; i < component.length();)
            {
                if (component.charAt(i) == '%')
                {
                    if (i + 2 >= component.length()) throw malformed(raw);
                    int hi = hex(component.charAt(i + 1)), lo = hex(component.charAt(i + 2));
                    if (hi < 0 || lo < 0) throw malformed(raw);
                    bytes.write(hi * 16 + lo); i += 3;
                }
                else
                {
                    int end = component.indexOf('%', i);
                    if (end < 0) end = component.length();
                    bytes.writeBytes(utf8(component.substring(i, end))); i = end;
                }
            }
            String part;
            try { part = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString(); }
            catch (CharacterCodingException ex) { throw new IllegalArgumentException("Malformed ref '" + raw + "'", ex); }
            if (part.indexOf('/') >= 0 || part.indexOf('\\') >= 0) throw malformed(raw);
            validate(part);
            if (!decoded.isEmpty()) decoded.append('/');
            decoded.append(part);
        }
        validate(decoded.toString());
        return new VfsRef(raw, decoded.toString());
    }

    static void validate(String path)
    {
        if (path == null || path.isEmpty() || path.indexOf('\\') >= 0 || path.indexOf(':') >= 0
                || path.codePoints().anyMatch(c -> c == 0 || Character.isISOControl(c))) throw malformed(path);
        for (String part : path.split("/", -1))
            if (part.isEmpty() || part.equals(".") || part.equals("..")) throw malformed(path);
        utf8(path);
    }

    private static byte[] utf8(String text)
    {
        try
        {
            ByteBuffer result = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(text));
            byte[] bytes = new byte[result.remaining()]; result.get(bytes); return bytes;
        }
        catch (CharacterCodingException ex) { throw new IllegalArgumentException("Invalid Unicode path", ex); }
    }

    private static int hex(char value)
    {
        if (value >= '0' && value <= '9') return value - '0';
        if (value >= 'a' && value <= 'f') return value - 'a' + 10;
        if (value >= 'A' && value <= 'F') return value - 'A' + 10;
        return -1;
    }

    private static IllegalArgumentException malformed(String text)
    { return new IllegalArgumentException("Malformed ref '" + text + "': ref:// path must not be empty or contain invalid components"); }
}
