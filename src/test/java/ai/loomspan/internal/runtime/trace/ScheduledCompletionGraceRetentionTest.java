package ai.loomspan.internal.runtime.trace;

import ai.loomspan.internal.core.SkillIdentity;
import ai.loomspan.internal.core.TestCapabilityRegistry;
import ai.loomspan.internal.skill.SkillGeneration;
import ai.loomspan.testkit.TestSkillGenerations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import ai.loomspan.internal.core.FinalizedTraceArtifact;
import ai.loomspan.internal.core.TraceOutcome;
import ai.loomspan.internal.core.TracePersistencePolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ScheduledCompletionGraceRetentionTest
{
    @TempDir
    Path tempDir;

    @Test
    void schedulingCannotPublishAfterExpiryClosureOrRejection() throws Exception
    {
        for (String ordering : java.util.List.of("inline-expiry", "deadline", "close", "reject"))
        {
            MutableClock clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
            ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
            ScheduledFuture<?> future = mock(ScheduledFuture.class);
            var holds = new AtomicInteger();
            var retention = new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, executor, ignored -> {
                holds.incrementAndGet();
                return holds::decrementAndGet;
            });
            Path active = Files.writeString(tempDir.resolve(ordering + ".in-progress"), "{}\n");
            Path completed = tempDir.resolve(ordering + ".ndjson");
            when(executor.schedule(any(Runnable.class), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS)))
                    .thenAnswer(call -> {
                        assertThat(completed).doesNotExist();
                        assertThat(holds.get()).isOne();
                        if (ordering.equals("reject")) throw new java.util.concurrent.RejectedExecutionException();
                        if (ordering.equals("close")) retention.close();
                        else {
                            clock.advance(Duration.ofMinutes(1));
                            if (ordering.equals("inline-expiry")) ((Runnable) call.getArgument(0)).run();
                        }
                        return future;
                    });
            assertThat(retention.retainOrDelete(active, completed, clock.instant(), "trace", "session", "generation-test")).isEmpty();
            assertThat(active).doesNotExist();
            assertThat(completed).doesNotExist();
            assertThat(retention.retainedArtifactCount()).isZero();
            if (!ordering.equals("reject")) verify(future).cancel(false);
            retention.close();
            assertThat(holds.get()).isZero();
        }
    }

    @Test
    void duplicatePathKeepsOnlyTheOriginalMutationHold() throws Exception
    {
        var clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
        var executor = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS));
        var holds = new AtomicInteger();
        try (var retention = new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, executor, ignored -> {
            holds.incrementAndGet();
            return holds::decrementAndGet;
        })) {
            Path original = Files.writeString(tempDir.resolve("original.in-progress"), "original\n");
            Path duplicate = Files.writeString(tempDir.resolve("duplicate.in-progress"), "duplicate\n");
            Path completed = tempDir.resolve("completed.ndjson");
            retention.retainOrDelete(original, completed, clock.instant(), "trace", "session", "generation").orElseThrow();
            assertThatThrownBy(() -> retention.retainOrDelete(duplicate, completed, clock.instant(), "trace-2", "session-2", "generation"))
                    .isInstanceOf(IllegalStateException.class);
            assertThat(holds.get()).isOne();
            assertThat(Files.readString(completed)).isEqualTo("original\n");
            assertThat(duplicate).exists();
            retention.close();
            assertThat(holds.get()).isZero();
            assertThat(completed).exists();
        }
    }

    @Test
    void failedPublicationCancelsPendingOwnershipAndKeepsActiveEvidence() throws Exception
    {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).schedule(any(Runnable.class), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS));
        var holds = new AtomicInteger();
        var retention = new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, executor, ignored -> {
            holds.incrementAndGet();
            return holds::decrementAndGet;
        });
        Path active = Files.writeString(tempDir.resolve("failed.in-progress"), "{}\n");
        Path completed = Files.createDirectory(tempDir.resolve("blocked.ndjson"));
        Path marker = Files.writeString(completed.resolve("marker"), "owned");
        assertThatThrownBy(() -> retention.retainOrDelete(active, completed, clock.instant(), "trace", "session", "generation-test"))
                .isInstanceOf(java.io.IOException.class);
        verify(future).cancel(false);
        assertThat(retention.retainedArtifactCount()).isZero();
        assertThat(active).exists();
        assertThat(Files.readString(marker)).isEqualTo("owned");
        var task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(task.capture(), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS));
        task.getValue().run();
        assertThat(holds.get()).isZero();
        assertThat(active).exists();
        retention.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void physicallyPendingUnlinkKeepsSupersededGenerationUndrainedDuringClose(boolean withReader) throws Exception
    {
        var fixture = new TestCapabilityRegistry();
        fixture.register("default:leaf", TestSkillGenerations.leaf());
        var manager = fixture.manager();
        TestSkillGenerations.activate(manager, new SkillGeneration("other", "other-id", Map.of(), Map.of()));
        var retired = new ArrayList<String>();
        manager.onGenerationRetired(retired::add);
        var capture = manager.capture(SkillIdentity.parse("default:leaf"));
        String generation = capture.snapshot().entryGeneration().id();
        var clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
        var executor = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).schedule(any(Runnable.class), anyLong(), eq(TimeUnit.NANOSECONDS));
        var capturedTask = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        Path active = Files.writeString(tempDir.resolve("active.ndjson"), "{}\n");
        Path completed = tempDir.resolve("completed.ndjson");
        var started = new CountDownLatch(1);
        var allow = new CountDownLatch(1);

        try (var retention = new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, executor,
                manager::retainDeferredTraceMutation); var workers = Executors.newSingleThreadExecutor()) {
            var retained = retention.retainOrDelete(active, completed, clock.instant(), "trace", "session", generation).orElseThrow();
            var artifact = new FinalizedTraceArtifact("trace", "session", "default:leaf", generation,
                    "default", Map.of("default", generation), TraceOutcome.SUCCEEDED, clock.instant(), completed,
                    retained.sizeBytes(), TracePersistencePolicy.NEVER, retained.expiresAt());
            verify(executor).schedule(capturedTask.capture(), anyLong(), eq(TimeUnit.NANOSECONDS));
            assertThat(active).doesNotExist();
            assertThat(completed).exists();
            capture.lease().close();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
            TestSkillGenerations.activate(manager, TestSkillGenerations.empty());
            assertThat(retired).containsExactly(generation);
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
            assertThat(manager.namespaceSnapshots().getLast().priorGenerationsDrained()).isTrue();

            try (var reader = withReader ? retention.acquire(artifact).orElseThrow() : null) {
                clock.advance(Duration.ofMinutes(1));
                if (reader != null) {
                    capturedTask.getValue().run();
                    assertThat(reader.input().read()).isEqualTo('{');
                    assertThat(retention.acquire(artifact)).isEmpty();
                }
                var unlink = workers.submit(() -> {
                    try (var files = mockStatic(Files.class)) {
                        files.when(() -> Files.deleteIfExists(completed)).thenAnswer(call -> {
                            started.countDown();
                            if (!allow.await(5, TimeUnit.SECONDS)) throw new AssertionError("unlink release timed out");
                            return call.callRealMethod();
                        });
                        if (reader == null) capturedTask.getValue().run();
                        else reader.close();
                    }
                    return null;
                });
                try {
                    assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                    retention.close();
                    assertThat(completed).exists();
                    assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isFalse();
                } finally {
                    allow.countDown();
                }
                unlink.get(5, TimeUnit.SECONDS);
            }
            assertThat(completed).doesNotExist();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
            capturedTask.getValue().run();
            assertThat(manager.namespaceSnapshots().getFirst().priorGenerationsDrained()).isTrue();
        } finally {
            capture.lease().close();
            manager.destroy();
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(10)
    void concurrentExpiryOrCloseWhileSchedulingNeverPublishes() throws Exception
    {
        for (boolean close : java.util.List.of(false, true))
        {
            MutableClock clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
            ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
            ScheduledFuture<?> future = mock(ScheduledFuture.class);
            var retention = new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, scheduler, ignored -> () -> {});
            var scheduled = new java.util.concurrent.CountDownLatch(1);
            var release = new java.util.concurrent.CountDownLatch(1);
            var task = new java.util.concurrent.atomic.AtomicReference<Runnable>();
            when(scheduler.schedule(any(Runnable.class), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS)))
                    .thenAnswer(call -> {
                        task.set(call.getArgument(0));
                        scheduled.countDown();
                        if (!release.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new AssertionError("schedule release timed out");
                        return future;
                    });
            Path active = Files.writeString(tempDir.resolve("concurrent-" + close + ".in-progress"), "{}\n");
            Path completed = tempDir.resolve("concurrent-" + close + ".ndjson");
            try (var workers = java.util.concurrent.Executors.newSingleThreadExecutor())
            {
                var result = workers.submit(() -> retention.retainOrDelete(active, completed, clock.instant(), "trace", "session", "generation-test"));
                try {
                    assertThat(scheduled.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
                    if (close) retention.close();
                    else {
                        clock.advance(Duration.ofMinutes(1));
                        task.get().run();
                    }
                    assertThat(active).doesNotExist();
                    assertThat(completed).doesNotExist();
                } finally { release.countDown(); }
                assertThat(result.get(5, java.util.concurrent.TimeUnit.SECONDS)).isEmpty();
                verify(future).cancel(false);
                assertThat(retention.retainedArtifactCount()).isZero();
            } finally { retention.close(); }
        }
    }

    @Test
    void zeroGraceDeletesSynchronouslyAndNonzeroCloseCancelsWithoutDeleting() throws Exception
    {
        Path immediate = Files.writeString(tempDir.resolve("immediate"), "trace");
        try (ScheduledCompletionGraceRetention retention =
                     new ScheduledCompletionGraceRetention(Duration.ZERO, ignored -> () -> {}))
        {
            assertThat(retention.retainOrDelete(
                    immediate, tempDir.resolve("immediate-completed"), Instant.parse("2026-07-24T12:00:00Z"), "trace", "session", "generation-test")).isEmpty();
        }
        assertThat(immediate).doesNotExist();

        Path held = Files.writeString(tempDir.resolve("held"), "trace");
        ScheduledCompletionGraceRetention retention =
                new ScheduledCompletionGraceRetention(Duration.ofHours(1), ignored -> () -> {});
        Instant finalizedAt = Instant.now();
        assertThat(retention.retainOrDelete(
                held, tempDir.resolve("held-completed"), finalizedAt, "trace", "session", "generation-test"))
                .contains(new CompletionGraceRetention.RetainedArtifact(
                        finalizedAt.plus(Duration.ofHours(1)),
                        Files.size(tempDir.resolve("held-completed"))));
        retention.close();
        assertThat(held).doesNotExist();
        assertThat(tempDir.resolve("held-completed")).exists();
    }

    @Test
    void rejectsNegativeGrace()
    {
        assertThatThrownBy(() -> new ScheduledCompletionGraceRetention(Duration.ofSeconds(-1), ignored -> () -> {}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void leaseOpenedBeforeDeadlineDefersDueDeletionUntilClose() throws Exception
    {
        MutableClock clock = new MutableClock(Instant.parse("2026-07-26T12:00:00Z"));
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        @SuppressWarnings("unchecked")
        ScheduledFuture<Object> future = mock(ScheduledFuture.class);
        doReturn(future).when(executor).schedule(
                any(Runnable.class), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS));
        Path file = Files.writeString(tempDir.resolve("leased.ndjson"), "{}\n");
        ScheduledCompletionGraceRetention retention =
                new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), clock, executor, ignored -> () -> {});
        Instant finalizedAt = clock.instant();
        var retained = retention.retainOrDelete(file, tempDir.resolve("completed.ndjson"), finalizedAt, "trace", "session", "generation-test").orElseThrow();
        FinalizedTraceArtifact artifact = new FinalizedTraceArtifact(
                "trace", "session", "default-test_entry", "generation-test", "default", java.util.Map.of("default", "generation-test"), TraceOutcome.SUCCEEDED, finalizedAt, tempDir.resolve("completed.ndjson"),
                retained.sizeBytes(), TracePersistencePolicy.NEVER, retained.expiresAt());
        CompletionGraceRetention.ArtifactLease lease = retention.acquire(artifact).orElseThrow();
        var task = org.mockito.ArgumentCaptor.forClass(Runnable.class);
        verify(executor).schedule(task.capture(), anyLong(), eq(java.util.concurrent.TimeUnit.NANOSECONDS));

        clock.advance(Duration.ofMinutes(1));
        task.getValue().run();

        assertThat(tempDir.resolve("completed.ndjson")).exists();
        assertThat(retention.acquire(artifact)).isEmpty();
        assertThat(lease.input().readAllBytes()).isEqualTo("{}\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        lease.close();
        lease.close();
        assertThat(file).doesNotExist();
        assertThat(tempDir.resolve("completed.ndjson")).doesNotExist();
        assertThat(retention.retainedArtifactCount()).isZero();
        retention.close();
    }

    @Test
    void nonExpiringArtifactLeaseNeverTransfersDeletionOwnership() throws Exception
    {
        Path file = Files.writeString(tempDir.resolve("always.ndjson"), "{}\n");
        try (ScheduledCompletionGraceRetention retention =
                     new ScheduledCompletionGraceRetention(Duration.ofMinutes(1), ignored -> () -> {}))
        {
            FinalizedTraceArtifact artifact = new FinalizedTraceArtifact(
                    "always", "session", "default-test_entry", "generation-test", "default", java.util.Map.of("default", "generation-test"), TraceOutcome.SUCCEEDED, Instant.now(), file,
                    Files.size(file), TracePersistencePolicy.ALWAYS, null);
            try (CompletionGraceRetention.ArtifactLease lease = retention.acquire(artifact).orElseThrow())
            {
                assertThat(lease.sizeBytes()).isEqualTo(Files.size(file));
            }
        }
        assertThat(file).exists();
    }

    private static final class MutableClock extends Clock
    {
        private Instant instant;

        private MutableClock(Instant instant)
        {
            this.instant = instant;
        }

        void advance(Duration duration)
        {
            instant = instant.plus(duration);
        }

        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
