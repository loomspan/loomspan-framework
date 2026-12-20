package ai.loomspan.internal.vfs;

import ai.loomspan.internal.core.*;
import java.util.IdentityHashMap;
import java.util.Map;

/** Real owning missions for direct storage fixtures. */
public final class TestResourceOwners {
    private static final Map<ResourceOwner, MissionContext> missions = new IdentityHashMap<>();
    public static synchronized ResourceOwner owner(LoomspanSession session) {
        var mission = TestExecutionBindings.missionBinding(session).requireMission();
        var owner = new ResourceOwner(mission);
        missions.put(owner, mission);
        return owner;
    }
    public static synchronized void expire(ResourceOwner owner) {
        missions.get(owner).lifecycle().owningReturned();
    }
}
