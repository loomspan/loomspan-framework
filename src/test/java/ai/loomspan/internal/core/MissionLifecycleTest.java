package ai.loomspan.internal.core;

import ai.loomspan.internal.linter.LinterOutcome;
import ai.loomspan.internal.linter.LinterOutcomeStatus;
import ai.loomspan.internal.outputschema.OutputSchemaOutcome;
import ai.loomspan.internal.outputschema.OutputSchemaOutcomeStatus;
import ai.loomspan.internal.runtime.step.AssignedTaskExecution;
import ai.loomspan.internal.runtime.step.AssignedTaskOutcome;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MissionLifecycleTest
{
    @Test void owningReturnEndsResourceAccessBeforeFrameCleanup() {
        ExecutionBinding binding = binding("owning-return", null);
        var lifecycle = binding.requireMission().lifecycle();
        assertThat(lifecycle.resourcesEligible()).isTrue();
        lifecycle.owningReturned();
        assertThat(lifecycle.resourcesEligible()).isFalse();
        assertThat(lifecycle.isCancelled()).isFalse();
        assertThat(lifecycle.state()).isEqualTo(MissionLifecycle.State.OPEN);
    }

    @Test void taskReturnDoesNotEndParentResourceAccess() {
        ExecutionBinding binding = binding("task-return", null);
        var lifecycle = binding.requireMission().lifecycle();
        var task = lifecycle.admitUnit(binding, List.of(assignment("task", 1)), () -> {}).getFirst();
        lifecycle.taskReturned(task);
        assertThat(lifecycle.resourcesEligible()).isTrue();
    }

    @Test void resourceEligibilityDoesNotWaitForAncestryLocks() throws Exception {
        ExecutionBinding parent = binding("locked-owner", null);
        ExecutionBinding child = binding("locked-child", parent.requireMission());
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        Thread holder = Thread.startVirtualThread(() -> MissionLifecycle.runIfWritable(parent, () -> {
            entered.countDown();
            try { assertThat(release.await(5, TimeUnit.SECONDS)).isTrue(); }
            catch (InterruptedException ex) { throw new AssertionError(ex); }
        }));
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            var result = new FutureTask<>(() -> child.requireMission().lifecycle().resourcesEligible());
            Thread.startVirtualThread(result);
            assertThat(result.get(1, TimeUnit.SECONDS)).isTrue();
        } finally { release.countDown(); }
        holder.join(java.time.Duration.ofSeconds(5));
        assertThat(holder.isAlive()).isFalse();
    }

    @Test void childReturnSparesParentAndSibling() {
        ExecutionBinding parent = binding("owner-parent", null);
        ExecutionBinding child = binding("owner-child", parent.requireMission());
        ExecutionBinding sibling = binding("owner-sibling", parent.requireMission());
        child.requireMission().lifecycle().owningReturned();
        assertThat(child.requireMission().lifecycle().resourcesEligible()).isFalse();
        assertThat(parent.requireMission().lifecycle().resourcesEligible()).isTrue();
        assertThat(sibling.requireMission().lifecycle().resourcesEligible()).isTrue();
        parent.requireMission().lifecycle().owningReturned();
        assertThat(sibling.requireMission().lifecycle().resourcesEligible()).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void ancestorCancellationAndFrameworkCutoffRevokeExistingAndLateResourceScopes(boolean cutoff) throws Exception
    {
        ExecutionBinding parent = binding("resource-parent", null);
        ExecutionBinding child = binding("resource-child", parent.requireMission());
        ExecutionBindingScope.callWith(child, () -> {
            var resources = ai.loomspan.internal.vfs.ResourceOwner.current(child.session());
            resources.requireActive();
            if (cutoff) parent.requireMission().lifecycle().frameworkCutoff(System.nanoTime());
            else parent.requireMission().lifecycle().beginCancellation(parent,
                    new IllegalStateException("cancel"), () -> "resource-cancellation");
            assertThatThrownBy(resources::requireActive).isInstanceOf(java.io.IOException.class);
            return null;
        });
        ExecutionBindingScope.callWith(child, () -> {
            assertThatThrownBy(ai.loomspan.internal.vfs.ResourceOwner.current(child.session())::requireActive)
                    .isInstanceOf(java.io.IOException.class);
            return null;
        });
    }

    @Test
    void physicalCompletionWaitsForEveryStartedParallelTask()
    {
        ExecutionBinding binding = binding("parallel-retirement", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        AtomicInteger completions = new AtomicInteger();
        lifecycle.onPhysicalCompletion(completions::incrementAndGet);
        List<MissionLifecycle.AdmittedTask> tasks = lifecycle.admitUnit(binding,
                List.of(assignment("first", 1), assignment("second", 2)), () -> { });
        assertThat(lifecycle.taskStarted(tasks.get(0), binding)).isTrue();
        assertThat(lifecycle.taskStarted(tasks.get(1), binding)).isTrue();
        lifecycle.closeNow();
        assertThat(completions).hasValue(0);
        lifecycle.taskReturned(tasks.get(0));
        assertThat(completions).hasValue(0);
        lifecycle.taskReturned(tasks.get(1));
        assertThat(completions).hasValue(1);
        lifecycle.closeNow();
        assertThat(completions).hasValue(1);
    }

    @Test
    void startsOpenAndClosesMonotonicallyExactlyOnce()
    {
        ExecutionBinding binding = binding("monotonic", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();

        assertThat(lifecycle.state()).isEqualTo(MissionLifecycle.State.OPEN);
        MissionLifecycle.Cutoff first = lifecycle.closeNow();

        assertThat(lifecycle.state()).isEqualTo(MissionLifecycle.State.CLOSED);
        assertThat(lifecycle.closeNow()).isSameAs(first);
        assertThat(first.claimCleanup()).isTrue();
        assertThat(first.claimCleanup()).isFalse();
    }

    @Test
    void firstCancellationSignalOwnsCauseFailureIdAndDeadline()
    {
        ExecutionBinding binding = binding("primary", null);
        Throwable first = new IllegalStateException("first");
        Throwable second = new IllegalArgumentException("second");
        MissionLifecycle owned = binding.requireMission().lifecycle();
        MissionLifecycle.PrimaryCancellation primary = owned.beginCancellation(
                binding, first, () -> "failure-1");
        MissionLifecycle.PrimaryCancellation later = owned.beginCancellation(
                binding, second, () -> "failure-2");

        assertThat(primary.cause()).isSameAs(first);
        assertThat(later.cause()).isSameAs(first);
        assertThat(later.failureId()).isEqualTo("failure-1");
        assertThat(later.deadlineNanos()).isEqualTo(primary.deadlineNanos());
    }

    @Test
    void frameworkDeadlineClampsExistingLocalCancellation()
    {
        ExecutionBinding binding = binding("framework-clamp", null, () -> 100L);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        lifecycle.markOwningStarted();
        MissionLifecycle.PrimaryCancellation local = lifecycle.beginCancellation(
                binding, new IllegalStateException("local"), () -> "failure", false);

        lifecycle.frameworkDeadline(100L);
        MissionLifecycle.Cutoff cutoff = lifecycle.awaitCutoff();

        assertThat(local.deadlineNanos()).isGreaterThan(100L);
        assertThat(cutoff).isSameAs(lifecycle.cutoff().orElseThrow());
    }

    @Test
    void frameworkAndLocalCancellationPreserveTheFirstInstalledCause()
    {
        ExecutionBinding localFirstBinding = binding("local-first", null, () -> 100L);
        MissionLifecycle localFirst = localFirstBinding.requireMission().lifecycle();
        IllegalStateException localFailure = new IllegalStateException("local");
        localFirst.beginCancellation(localFirstBinding, localFailure, () -> "failure", false);
        localFirst.frameworkCutoff(125L);

        ExecutionBinding frameworkFirstBinding = binding("framework-first", null, () -> 100L);
        MissionLifecycle frameworkFirst = frameworkFirstBinding.requireMission().lifecycle();
        frameworkFirst.frameworkCutoff(125L);
        MissionLifecycle.PrimaryCancellation frameworkPrimary = frameworkFirst.beginCancellation(
                frameworkFirstBinding, new IllegalStateException("late local"), () -> "unused", false);

        assertThat(localFirst.primaryCancellation().orElseThrow().cause()).isSameAs(localFailure);
        assertThat(frameworkPrimary.cause()).isInstanceOf(FrameworkShutdownException.class);
        assertThat(frameworkPrimary.deadlineNanos()).isEqualTo(125L);
    }

    @Test
    void admissionAndCancellationAreAllOrNone()
    {
        ExecutionBinding binding = binding("admission", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        AtomicInteger commits = new AtomicInteger();
        List<AssignedTaskExecution> assignments = List.of(assignment("a", 1), assignment("b", 2));

        List<MissionLifecycle.AdmittedTask> admitted = lifecycle.admitUnit(
                binding, assignments, commits::incrementAndGet);
        lifecycle.beginCancellation(binding, new IllegalStateException("stop"), () -> "failure");

        assertThat(admitted).hasSize(2);
        assertThat(commits).hasValue(1);
        assertThatThrownBy(() -> lifecycle.admitUnit(binding, List.of(assignment("c", 3)), commits::incrementAndGet))
                .isInstanceOf(MissionWriteRevokedException.class);
        assertThat(commits).hasValue(1);
    }

    @Test
    void admittedMutationCompletesBeforeCloseAndSubsequentWritesAreRejected() throws Exception
    {
        ExecutionBinding binding = binding("write-race", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor())
        {
            var writer = executor.submit(() -> binding.runIfWritable(() -> {
                entered.countDown();
                await(release);
                writes.incrementAndGet();
            }));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            var closer = executor.submit(lifecycle::closeNow);
            assertThat(closer.isDone()).isFalse();
            release.countDown();
            assertThat(writer.get(2, TimeUnit.SECONDS)).isTrue();
            closer.get(2, TimeUnit.SECONDS);
        }

        assertThat(binding.runIfWritable(writes::incrementAndGet)).isFalse();
        assertThat(writes).hasValue(1);
    }

    @Test
    void publicationRacingCloseHasOneCutoffClassification()
    {
        ExecutionBinding binding = binding("publication", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask task = lifecycle.admitUnit(
                binding, List.of(assignment("a", 1)), () -> {}).getFirst();
        lifecycle.bindBranch(task, binding.forkBranch());
        lifecycle.beginCancellation(binding, new IllegalStateException("stop"), () -> "failure");
        MissionLifecycle.Cutoff cutoff = lifecycle.closeNow();

        assertThat(lifecycle.publishOutcome(task, binding.forkBranch(),
                new AssignedTaskOutcome.Success("late", null, null))).isFalse();
        assertThat(cutoff.tasks().getFirst().outcome()).isNull();
    }

    @Test
    void cutoffSnapshotsAcceptedBranchDiagnostics()
    {
        ExecutionBinding binding = binding("diagnostic-cutoff", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask task = lifecycle.admitUnit(
                binding, List.of(assignment("a", 1)), () -> {}).getFirst();
        ExecutionBinding worker = binding.forkBranch();
        lifecycle.bindBranch(task, worker);
        LinterOutcome linter = new LinterOutcome(
                "worker", "regex", 1, 0, 1, LinterOutcomeStatus.PASSED, null);
        OutputSchemaOutcome outputSchema = new OutputSchemaOutcome(
                "worker", null, 1, 0, 1, OutputSchemaOutcomeStatus.PASSED, List.of());

        worker.runIfWritable(() -> {
            worker.branch().recordLinterOutcome(linter);
            worker.branch().recordOutputSchemaOutcome(outputSchema);
        });
        MissionLifecycle.CutoffTask cutoffTask = lifecycle.closeNow().tasks().getFirst();

        assertThat(cutoffTask.linterOutcome()).isSameAs(linter);
        assertThat(cutoffTask.outputSchemaOutcome()).isSameAs(outputSchema);
        assertThat(worker.runIfWritable(() -> worker.branch().recordLinterOutcome(
                new LinterOutcome("worker", "regex", 2, 0, 1, LinterOutcomeStatus.PASSED, null))))
                .isFalse();
        assertThat(cutoffTask.linterOutcome()).isSameAs(linter);
    }

    @Test
    void futureRegisteredAfterCancellationIsCancelledImmediately()
    {
        ExecutionBinding binding = binding("late-future", null);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask task = lifecycle.admitUnit(
                binding, List.of(assignment("a", 1)), () -> {}).getFirst();
        lifecycle.beginCancellation(binding, new IllegalStateException("stop"), () -> "failure");
        FutureTask<AssignedTaskOutcome> future = new FutureTask<>(
                () -> new AssignedTaskOutcome.Success("unused", null, null));

        lifecycle.registerFuture(task, future);

        assertThat(future.isCancelled()).isTrue();
    }

    @Test
    void allPhysicallyReturnedWorkClosesWithoutConsultingTheDeadline()
    {
        AtomicInteger clockReads = new AtomicInteger();
        ExecutionBinding binding = binding("returned", null, () -> { clockReads.incrementAndGet(); return 10L; });
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask task = lifecycle.admitUnit(
                binding, List.of(assignment("a", 1)), () -> {}).getFirst();
        FutureTask<AssignedTaskOutcome> future = new FutureTask<>(
                () -> new AssignedTaskOutcome.Success("unused", null, null));
        lifecycle.registerFuture(task, future);
        assertThat(lifecycle.taskStarted(task, binding)).isTrue();
        lifecycle.beginCancellation(binding, new IllegalStateException("stop"), () -> "failure", false);
        lifecycle.taskReturned(task);

        MissionLifecycle.Cutoff cutoff = lifecycle.awaitCutoff();

        assertThat(clockReads).hasValue(1);
        assertThat(cutoff.tasks().getFirst().physicallyReturned()).isTrue();
    }

    @Test
    void cancelledFutureThatNeverStartedClosesWithoutConsultingTheDeadline()
    {
        AtomicInteger clockReads = new AtomicInteger();
        ExecutionBinding binding = binding("physical-return", null, () -> {
            clockReads.incrementAndGet();
            return 100L;
        });
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask task = lifecycle.admitUnit(
                binding, List.of(assignment("a", 1)), () -> {}).getFirst();
        FutureTask<AssignedTaskOutcome> future = new FutureTask<>(
                () -> new AssignedTaskOutcome.Success("unused", null, null));
        future.cancel(true);
        lifecycle.registerFuture(task, future);
        lifecycle.beginCancellation(binding, new IllegalStateException("stop"), () -> "failure", false);

        MissionLifecycle.Cutoff cutoff = lifecycle.awaitCutoff();

        assertThat(future.isDone()).isTrue();
        assertThat(clockReads).hasValue(1);
        assertThat(cutoff.tasks().getFirst().physicallyStarted()).isFalse();
        assertThat(cutoff.tasks().getFirst().physicallyReturned()).isFalse();
    }

    @Test
    void closedAncestorRevokesDescendantWhileClosedChildLeavesParentWritable()
    {
        ExecutionBinding parent = binding("default-parent", null);
        ExecutionBinding child = binding("child", parent.requireMission());

        child.requireMission().lifecycle().closeNow();
        assertThat(parent.runIfWritable(() -> {})).isTrue();
        assertThat(child.runIfWritable(() -> {})).isFalse();

        ExecutionBinding sibling = binding("sibling", parent.requireMission());
        parent.requireMission().lifecycle().closeNow();
        assertThat(sibling.runIfWritable(() -> {})).isFalse();
    }

    @Test
    void cancellingAncestorRejectsDescendantAdmissionAndTaskStartButStillAllowsExistingWrites()
    {
        ExecutionBinding parent = binding("cancelling-parent", null);
        ExecutionBinding child = binding("cancelling-child", parent.requireMission());
        MissionLifecycle childLifecycle = child.requireMission().lifecycle();
        MissionLifecycle.AdmittedTask admitted = childLifecycle.admitUnit(
                child, List.of(assignment("existing", 1)), () -> {}).getFirst();

        parent.requireMission().lifecycle().beginCancellation(
                parent, new IllegalStateException("stop"), () -> "failure", false);

        assertThat(child.runIfWritable(() -> {})).isTrue();
        assertThat(childLifecycle.taskStarted(admitted, child)).isFalse();
        assertThatThrownBy(() -> childLifecycle.requireOpenForNewWork(child))
                .isInstanceOf(MissionWriteRevokedException.class);
        assertThatThrownBy(() -> child.recordPlannerInability(
                new ai.loomspan.api.PlannerInabilityException("blocked"), "{}".getBytes(StandardCharsets.UTF_8), TraceFrameType.MODEL_CALL, java.util.Map.of()))
                .isInstanceOf(MissionWriteRevokedException.class);
        var childFacts = new java.util.ArrayList<TraceRecord>();
        child.session().readTraceRecords(childFacts::add);
        assertThat(childFacts).noneMatch(record -> record.recordType() == TraceRecordType.ERROR_RECORDED);
        assertThatThrownBy(() -> childLifecycle.admitUnit(
                child, List.of(assignment("new", 2)), () -> {}))
                .isInstanceOf(MissionWriteRevokedException.class);
    }

    @Test
    void interruptedModelThreadCannotRecordAnAcceptedDeclaration()
    {
        ExecutionBinding binding = binding("interrupted-declaration", null);
        Thread.currentThread().interrupt();
        try
        {
            assertThatThrownBy(() -> binding.recordPlannerInability(
                    new ai.loomspan.api.PlannerInabilityException("blocked"), "{}".getBytes(StandardCharsets.UTF_8), TraceFrameType.MODEL_CALL, java.util.Map.of()))
                    .isInstanceOf(java.util.concurrent.CancellationException.class);
        }
        finally
        {
            Thread.interrupted();
        }
        var records = new java.util.ArrayList<TraceRecord>();
        binding.session().readTraceRecords(records::add);
        assertThat(records).noneMatch(record -> record.recordType() == TraceRecordType.ERROR_RECORDED);
    }

    @Test
    void closedAncestorSuppressesLaterChildCleanupAuthority()
    {
        ExecutionBinding parent = binding("cleanup-parent", null);
        ExecutionBinding child = binding("cleanup-child", parent.requireMission());
        MissionLifecycle.Cutoff childCutoff = child.requireMission().lifecycle().closeNow();
        AtomicInteger cleanups = new AtomicInteger();

        assertThat(childCutoff.runIfPermitted(child, cleanups::incrementAndGet)).isTrue();
        parent.requireMission().lifecycle().closeNow();

        assertThat(childCutoff.runIfPermitted(child, cleanups::incrementAndGet)).isFalse();
        assertThat(cleanups).hasValue(1);
    }

    @Test
    void ancestorCloseWaitsForCleanupAlreadyAdmittedByChild() throws Exception
    {
        ExecutionBinding parent = binding("cleanup-race-parent", null);
        ExecutionBinding child = binding("cleanup-race-child", parent.requireMission());
        MissionLifecycle.Cutoff childCutoff = child.requireMission().lifecycle().closeNow();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor())
        {
            var cleanup = executor.submit(() -> childCutoff.runIfPermitted(child, () -> {
                entered.countDown();
                await(release);
            }));
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            var parentClose = executor.submit(parent.requireMission().lifecycle()::closeNow);
            assertThat(parentClose.isDone()).isFalse();
            release.countDown();
            assertThat(cleanup.get(2, TimeUnit.SECONDS)).isTrue();
            parentClose.get(2, TimeUnit.SECONDS);
        }
    }

    @Test
    void executionBudgetIsLiveDoesNotRenewAndExcludesCleanupGrace()
    {
        var clock = new java.util.concurrent.atomic.AtomicLong(100);
        ExecutionBinding binding = binding("budget", null, clock::get);
        MissionLifecycle lifecycle = binding.requireMission().lifecycle();
        assertThat(lifecycle.remainingExecutionTime()).isEmpty();
        lifecycle.beginExecution(java.time.Duration.ofSeconds(2));
        clock.addAndGet(java.time.Duration.ofMillis(500).toNanos());
        lifecycle.beginExecution(java.time.Duration.ofSeconds(9));
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ofMillis(1500));
        lifecycle.beginCancellation(binding, new IllegalStateException("cancel"), () -> "failure");
        assertThat(lifecycle.isCancelled()).isTrue();
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ofMillis(1500));
        clock.addAndGet(java.time.Duration.ofSeconds(2).toNanos());
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ZERO);
        lifecycle.closeNow();
        assertThat(lifecycle.isCancelled()).isTrue();
    }

    @Test
    void ancestorAndLiveShutdownConstraintsWinWithoutRenewingChildBudget()
    {
        var clock = new java.util.concurrent.atomic.AtomicLong(0);
        ExecutionBinding parent = binding("budget-parent", null, clock::get);
        parent.requireMission().lifecycle().beginExecution(java.time.Duration.ofSeconds(3));
        clock.set(java.time.Duration.ofSeconds(1).toNanos());
        ExecutionBinding child = binding("budget-child", parent.requireMission(), clock::get);
        MissionLifecycle lifecycle = child.requireMission().lifecycle();
        lifecycle.beginExecution(java.time.Duration.ofSeconds(10));
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ofSeconds(2));
        parent.requireMission().lifecycle().frameworkDeadline(clock.get() + 100);
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ofNanos(100));
        parent.requireMission().lifecycle().frameworkCutoff(clock.get());
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ZERO);
        assertThat(lifecycle.isCancelled()).isTrue();
    }

    @Test
    void normalClosureAndUnrelatedThreadInterruptionAreNotFrameworkCancellation()
    {
        MissionLifecycle lifecycle = binding("normal-close", null).requireMission().lifecycle();
        lifecycle.closeNow();
        Thread.currentThread().interrupt();
        try
        {
            assertThat(lifecycle.isCancelled()).isFalse();
            assertThat(lifecycle.remainingExecutionTime()).isEmpty();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        }
        finally { Thread.interrupted(); }
    }

    @Test
    void executionDurationConversionSaturatesAndMonotonicElapsedHandlesClockWrap()
    {
        var clock = new java.util.concurrent.atomic.AtomicLong(Long.MAX_VALUE - 10);
        MissionLifecycle lifecycle = binding("wrap", null, clock::get).requireMission().lifecycle();
        lifecycle.beginExecution(java.time.Duration.ofNanos(123_456));
        clock.addAndGet(20);
        assertThat(lifecycle.remainingExecutionTime()).contains(java.time.Duration.ofNanos(123_436));
        MissionLifecycle huge = binding("huge", null, clock::get).requireMission().lifecycle();
        huge.beginExecution(java.time.Duration.ofSeconds(Long.MAX_VALUE));
        assertThat(huge.remainingExecutionTime()).contains(java.time.Duration.ofNanos(Long.MAX_VALUE));
    }

    private static ExecutionBinding binding(String id, MissionContext parent)
    {
        return binding(id, parent, System::nanoTime);
    }

    private static ExecutionBinding binding(String id, MissionContext parent, java.util.function.LongSupplier nanoTime)
    {
        LoomspanSession session = parent == null ? ai.loomspan.internal.core.TestLoomspanSessions.create("session-" + id, "default:test-mission", 8) : parent.session();
        MissionContext mission = new MissionContext(session, "default:test-mission", "mission-" + id, parent, nanoTime);
        return ai.loomspan.testkit.TestSkillGenerations.binding(session, mission, new PhysicalBranchContext(session), ai.loomspan.testkit.TestSkillGenerations.empty());
    }

    private static AssignedTaskExecution assignment(String id, int step)
    {
        return new AssignedTaskExecution(new PlanTask(id, id, PlanTaskStatus.PENDING,
                "default:tool", id, List.of(), List.of(), null, null), step, true);
    }

    private static void await(CountDownLatch latch)
    {
        try { latch.await(); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new AssertionError(ex); }
    }

}
