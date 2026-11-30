package ai.loomspan.internal.runtime.observation.catalog;

import ai.loomspan.internal.security.SkillAccessPolicy;

import java.util.List;

/** Immutable invocation metadata from one captured serving generation. */
public record NamespaceInvocationCatalog(String namespace, String generationId, String publicationVersion,
        List<Entry> entries)
{
    public NamespaceInvocationCatalog
    {
        entries = List.copyOf(entries);
    }

    public record Entry(String name, String description, String inputSchema, String outputSchema,
            AccessPolicy accessPolicy) {}

    /** Each clause must pass, with alternative roles within each ROLES clause. */
    public record AccessPolicy(List<Clause> allOf)
    {
        public AccessPolicy
        {
            allOf = List.copyOf(allOf);
            if (allOf.isEmpty()) throw new IllegalArgumentException("allOf must not be empty");
        }
    }

    public record Clause(SkillAccessPolicy.Kind kind, List<String> roles)
    {
        public Clause
        {
            roles = List.copyOf(roles);
        }

        public static Clause from(SkillAccessPolicy policy)
        {
            return new Clause(policy.kind(), policy.roles());
        }
    }
}
