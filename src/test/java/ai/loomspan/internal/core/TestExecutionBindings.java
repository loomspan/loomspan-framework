package ai.loomspan.internal.core;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import ai.loomspan.internal.skill.SkillGeneration;

/** Test-only construction of a complete mission binding. */
public final class TestExecutionBindings
{
    private TestExecutionBindings() {}

    public static ExecutionBinding missionBinding(LoomspanSession session)
    {
        return missionBinding(session, ai.loomspan.testkit.TestSkillGenerations.empty());
    }

    public static ExecutionBinding missionBinding(LoomspanSession session, SkillGeneration generation)
    {
        Objects.requireNonNull(session, "session must not be null");
        String missionFrameId = "mission-frame-" + UUID.randomUUID();
        MissionContext mission = new MissionContext(session, session.entrySkill(), missionFrameId, null);
        PhysicalBranchContext branch = new PhysicalBranchContext(session);
        branch.push(new ExecutionFrame(missionFrameId, null, OperationType.CAPABILITY,
                TraceFrameType.ROOT_MISSION, session.entrySkill(), Map.of(), Instant.now(), null, null));
        return ai.loomspan.testkit.TestSkillGenerations.binding(session, mission, branch, generation);
    }

    public static <T> T callWithSession(LoomspanSession session, Callable<T> action)
    {
        ExecutionBinding binding = missionBinding(session);
        try
        {
            return ExecutionBindingScope.callWith(binding, action);
        }
        catch (RuntimeException | Error ex)
        {
            throw ex;
        }
        catch (Exception ex)
        {
            throw new IllegalStateException(ex);
        }
        finally { binding.requireMission().lifecycle().owningReturned(); }
    }

    public static <T> T callWithGeneration(LoomspanSession session, SkillGeneration generation,
            Callable<T> action)
    {
        try
        {
            return ExecutionBindingScope.callWith(ExecutionBinding.sessionOnly(session, new ai.loomspan.internal.skill.SkillAdmissionSnapshot(SkillIdentity.parse(session.entrySkill()), Map.of(generation.namespace(), generation))), action);
        }
        catch (RuntimeException | Error ex)
        {
            throw ex;
        }
        catch (Exception ex)
        {
            throw new IllegalStateException(ex);
        }
    }

    public static <T> T callWithCurrentSessionMission(Callable<T> action)
    {
        ExecutionBinding outer = ExecutionBindingScope.requireCurrent();
        String missionFrameId = "mission-frame-" + UUID.randomUUID();
        MissionContext mission = new MissionContext(
                outer.session(), outer.session().entrySkill(), missionFrameId, outer.mission());
        ExecutionFrame frame = new ExecutionFrame(missionFrameId,
                outer.branch().leaf().map(ExecutionFrame::frameId).orElse(null), OperationType.CAPABILITY,
                TraceFrameType.ROOT_MISSION, outer.session().entrySkill(), Map.of(), Instant.now(), null, null);
        outer.branch().push(frame);
        try
        {
            return ExecutionBindingScope.callWith(outer.withMission(mission), action);
        }
        catch (RuntimeException | Error ex)
        {
            throw ex;
        }
        catch (Exception ex)
        {
            throw new IllegalStateException(ex);
        }
        finally
        {
            mission.lifecycle().owningReturned();
            outer.branch().close(frame);
        }
    }
}
