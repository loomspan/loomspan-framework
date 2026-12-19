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
        return (Map<String, Object>) InputReferenceTraversal.prepare(arguments == null ? Map.of() : arguments,
                contract.schema().tree(), contract.isGeneric(), (value, path) -> {
                    try { return resolveArgument(value, session); }
                    catch (RuntimeException ex) {
                        throw new IllegalArgumentException("Resource input at " + path + ": " + ex.getMessage(), ex);
                    }
                }, "");
    }
    @SuppressWarnings("unchecked")
    default Map<String, Object> prepareExecutorInput(Map<String, Object> arguments, LoomspanSession session,
            SkillInputContract contract, boolean transformed) {
        if (contract.isGeneric() && !transformed) return resolveArguments(arguments, session, contract);
        return (Map<String, Object>) InputReferenceTraversal.prepare(arguments == null ? Map.of() : arguments,
                contract.schema().tree(), !transformed && contract.isGeneric(),
                (value, path) -> prepareExecutorValue(value, session, path, transformed), "");
    }

    default Object prepareExecutorValue(Object value, LoomspanSession session, String path, boolean transformed) {
        return transformed ? value : resolveArgument(value, session);
    }
}
