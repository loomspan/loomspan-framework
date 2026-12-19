package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.LoomspanSession;
import ai.loomspan.internal.runtime.input.SkillInputContract;
import java.util.Map;

public interface RefResolver
{
    default ai.loomspan.api.SkillResources resources(LoomspanSession session) { throw new UnsupportedOperationException("Resolver has no resource service"); }

    Object resolveArgument(Object value, LoomspanSession session);

    @SuppressWarnings("unchecked")
    default Map<String, Object> resolveArguments(Map<String, Object> arguments, LoomspanSession session,
            SkillInputContract contract)
    {
        return (Map<String, Object>) InputReferenceTraversal.resolve(arguments == null ? Map.of() : arguments,
                contract.schema().tree(), contract.isGeneric(), value -> resolveArgument(value, session));
    }
}
