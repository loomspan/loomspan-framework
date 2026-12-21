package ai.loomspan.internal.vfs;

import ai.loomspan.internal.schema.StandardSchemaCompiler;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.AbstractResource;
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

/** Real selection traversal; DefaultRefResolver's session/VFS integration is separately retained. */
class InputReferenceTraversalTest {
    @Test void markedDescriptorIsSelectedBeforeItsMapContents() {
        var descriptor=Map.of("$resource","ref://file","filename","invoice.pdf");
        var visits=new ArrayList<Object>();
        var result=(Map<?,?>)resolve(Map.of("file",descriptor),"{\"type\":\"object\",\"properties\":{\"file\":"+MARK+"}}",false,value->{visits.add(value);return "handle";});
        assertThat(result.get("file")).isEqualTo("handle");assertThat(visits).containsExactly(descriptor);
    }
    @Test void genericTraversalKeepsReservedResourceObjectsOpaque() {
        var descriptor=Map.of("$resource","ref://unavailable","nested",List.of("ref://also-unavailable"));
        var visited=new ArrayList<Object>();
        var result=(Map<?,?>)resolve(Map.of("descriptor",descriptor,"sibling","ref://valid"),"{\"type\":\"object\"}",true,value->{visited.add(value);return "resolved:"+value;});
        assertThat(result.get("descriptor")).isEqualTo(descriptor);
        assertThat(result.get("sibling")).isEqualTo("resolved:ref://valid");
        assertThat(visited).containsExactly("ref://valid");
    }
    @Test void reservedKeyPresenceAlonePreservesMalformedObjectsInEveryContainer() {
        for(Object reserved:Arrays.asList(null,7,List.of("ref://missing"),Map.of("inner","ref://missing"))) {
            var opaque=new LinkedHashMap<String,Object>();opaque.put("$resource",reserved);opaque.put("extra","ref://missing");
            var visited=new ArrayList<Object>();
            var result=(Map<?,?>)resolve(Map.of("list",List.of(opaque),"array",new Object[]{opaque},"business",Map.of("reference","ref://valid")),"{\"type\":\"object\"}",true,value->{visited.add(value);return value;});
            assertThat(result.get("list")).isEqualTo(List.of(opaque));assertThat(result.get("array")).isEqualTo(List.of(opaque));
            assertThat(visited).containsExactly("ref://valid");
        }
    }
    static final String MARK="{\"type\":\"string\",\"x-loomspan-resource\":true}";
    static Object resolve(Object value,String schema,boolean generic,java.util.function.UnaryOperator<Object> resolver) {
        return InputReferenceTraversal.resolve(value,new StandardSchemaCompiler().compile(schema,StandardSchemaCompiler.Role.INPUT,StandardSchemaCompiler.Origin.GENERATED).tree(),generic,resolver);
    }
    @Test void explicitUnconstrainedAndOpenRefsStayLiteralWhileEveryMarkedLocationResolves() {
        String schema="{\"type\":\"object\",\"properties\":{\"plain\":{\"type\":\"string\"},\"any\":{},\"described\":{\"description\":\"literal\"},\"marked\":"+MARK+",\"array\":{\"type\":\"array\",\"items\":"+MARK+"},\"map\":{\"type\":\"object\",\"additionalProperties\":"+MARK+"},\"nested\":{\"type\":\"object\",\"properties\":{\"file\":"+MARK+"}}}}";
        var input=new LinkedHashMap<String,Object>();input.put("plain","ref://plain");input.put("any",Map.of("nested",List.of("ref://any")));input.put("described","ref://described");input.put("marked","ref://marked");input.put("array",List.of("ref://item"));input.put("map",Map.of("name","ref://map"));input.put("nested",Map.of("file","ref://nested"));input.put("open",Map.of("deep","ref://open"));
        var count=new AtomicInteger();
        var result=(Map<?,?>)resolve(input,schema,false,value->{count.incrementAndGet();return "resolved:"+value;});
        assertThat(result.get("plain")).isEqualTo("ref://plain");assertThat(result.get("any")).isEqualTo(input.get("any"));assertThat(result.get("described")).isEqualTo("ref://described");assertThat(result.get("open")).isEqualTo(input.get("open"));
        assertThat(result.get("marked")).isEqualTo("resolved:ref://marked");assertThat(result.get("array")).isEqualTo(List.of("resolved:ref://item"));assertThat(result.get("map")).isEqualTo(Map.of("name","resolved:ref://map"));assertThat(result.get("nested")).isEqualTo(Map.of("file","resolved:ref://nested"));assertThat(count).hasValue(4);
        assertThat(input.get("marked")).isEqualTo("ref://marked");
    }
    @Test void genericResolutionRemainsRecursiveThroughMapsListsAndJavaArrays() {
        var values=Map.of("items",List.of("ref://one",Map.of("nested","ref://two")),"array",new Object[]{"ref://three",true});
        var result=(Map<?,?>)resolve(values,"{\"type\":\"object\"}",true,value->value instanceof String text && text.startsWith("ref://") ? "resolved:"+text : value);
        assertThat(result.get("items")).isEqualTo(List.of("resolved:ref://one",Map.of("nested","resolved:ref://two")));assertThat(result.get("array")).isEqualTo(List.of("resolved:ref://three",true));
    }
    @Test void directHandlesStayIdenticalAndResolutionFailuresPropagate() {
        var resource=new AbstractResource(){public String getDescription(){return "unread";}public InputStream getInputStream(){throw new AssertionError("do not open");}};
        var bytes=new byte[]{1};
        var values=Map.of("resource",resource,"bytes",bytes);
        var result=(Map<?,?>)resolve(values,"{\"type\":\"object\",\"additionalProperties\":"+MARK+"}",false,value->value);
        assertThat(result.get("resource")).isSameAs(resource);assertThat(result.get("bytes")).isSameAs(bytes);
        assertThatThrownBy(()->resolve(Map.of("file","ref://denied"),"{\"type\":\"object\",\"properties\":{\"file\":"+MARK+"}}",false,value->{throw new SecurityException("not authorized");})).isInstanceOf(SecurityException.class).hasMessage("not authorized");
    }
    @Test void attachmentMetadataRemainsASeparateReferenceSelection() {
        String schema="{\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\",\"x-loomspan-attachment\":true},\"falseMarker\":{\"type\":\"string\",\"x-loomspan-resource\":false}}}";
        var result=(Map<?,?>)resolve(Map.of("file","ref://file","falseMarker","ref://literal"),schema,false,value->"resolved:"+value);
        assertThat(result.get("file")).isEqualTo("resolved:ref://file");assertThat(result.get("falseMarker")).isEqualTo("ref://literal");
    }
}
