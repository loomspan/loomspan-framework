package ai.loomspan.internal.vfs;
import static ai.loomspan.internal.vfs.TestResourceOwners.*;

import ai.loomspan.internal.core.TestLoomspanSessions;
import ai.loomspan.internal.core.TestExecutionBindings;
import ai.loomspan.internal.core.ExecutionBindingScope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FilterOutputStream;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

class SessionResourceLifecycleTest
{
    @TempDir Path root;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void finalAuthorizationDeterminesPublicationWinner(boolean authorized) throws Exception {
        var session = TestLoomspanSessions.withId("authorization-winner", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var producer = new ResourceOwner(new ai.loomspan.internal.core.MissionContext(
                session,"default:entry","child",binding.requireMission()));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        var notification = new AtomicReference<Thread>();
        var notified = new CountDownLatch(1);
        var vfs = new SessionLocalVirtualFileSystem(root) {
            @Override void beforeFinalAuthorization(Path path) throws IOException {
                if (!authorized) { entered.countDown(); awaitRelease(release); }
            }
            @Override void afterFinalAuthorization(Path path) throws IOException {
                if (authorized) { entered.countDown(); awaitRelease(release); }
            }
            @Override void beforeAbandonment() { notification.set(Thread.currentThread()); notified.countDown(); }
            @Override void discardCompleted(Path path) { deleted.countDown(); }
        };
        Thread.startVirtualThread(() -> {
            try { ExecutionBindingScope.callWith(binding, () -> vfs.create(session,"file",null,out -> out.write(42),producer)); }
            catch (Throwable ex) { failure.set(ex); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            // Cancellation completes while publication holds Store; notifications cannot decide eligibility.
            var cancelled = new CountDownLatch(1);
            Thread.startVirtualThread(() -> {
                binding.requireMission().lifecycle().beginCancellation(binding,new IllegalStateException("cancel"),() -> "cancel");
                cancelled.countDown();
            });
            assertThat(cancelled.await(5,TimeUnit.SECONDS)).isTrue();
            assertThat(notified.await(5,TimeUnit.SECONDS)).isTrue();
            long watchdog = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (notification.get().getState() != Thread.State.BLOCKED && System.nanoTime() < watchdog) Thread.yield();
            assertThat(notification.get().getState()).isEqualTo(Thread.State.BLOCKED);
        } finally { release.countDown(); }
        assertThat(finished.await(5,TimeUnit.SECONDS)).isTrue();
        TestExecutionBindings.callWithSession(session, () -> {
            if (authorized) {
                assertThat(failure.get()).isNull();
                try (var input=vfs.resolve(session,"ref://file").getInputStream()) {
                    assertThat(input.readAllBytes()).containsExactly(42);
                }
                assertThat(deleted.getCount()).isEqualTo(1);
            } else {
                assertThat(failure.get()).isInstanceOf(IOException.class);
                assertThat(deleted.await(5,TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> vfs.resolve(session,"ref://file")).isInstanceOf(IllegalArgumentException.class);
            }
            return null;
        });
    }

    @Test void cancellationWhileWaitingForStorePreventsPublication() throws Exception {
        var session=TestLoomspanSessions.withId("waiting-publication","default:entry",2);
        var binding=TestExecutionBindings.missionBinding(session);
        var producer=new ResourceOwner(new ai.loomspan.internal.core.MissionContext(
                session,"default:entry","child",binding.requireMission()));
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var finished=new CountDownLatch(1);
        var deleted=new CountDownLatch(1);
        var failure=new AtomicReference<Throwable>();
        var writer=new AtomicReference<Thread>();
        var vfs=new SessionLocalVirtualFileSystem(root) {
            @Override void beforePublication(Path path) throws IOException {
                writer.set(Thread.currentThread()); entered.countDown(); awaitRelease(release);
            }
            @Override void discardCompleted(Path path) { deleted.countDown(); }
        };
        Thread.startVirtualThread(() -> {
            try { vfs.create(session,"file",null,out -> out.write(42),producer); }
            catch(Throwable ex) { failure.set(ex); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            synchronized(session.resourceStore(vfs,false)) {
                release.countDown();
                long watchdog=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(writer.get().getState()!=Thread.State.BLOCKED && System.nanoTime()<watchdog) Thread.yield();
                assertThat(writer.get().getState()).isEqualTo(Thread.State.BLOCKED);
                binding.requireMission().lifecycle().beginCancellation(binding,new IllegalStateException("cancel"),() -> "cancel");
            }
        } finally { release.countDown(); }
        assertThat(finished.await(5,TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isInstanceOf(IOException.class);
        assertThat(deleted.await(5,TimeUnit.SECONDS)).isTrue();
        TestExecutionBindings.callWithSession(session,() -> {
            assertThatThrownBy(() -> vfs.resolve(session,"ref://file")).isInstanceOf(IllegalArgumentException.class);
            return null;
        });
    }

    @Test void completionBeforeFirstAttachmentLeavesStorageAbsent() throws Exception {
        var session=TestLoomspanSessions.withId("first-admission","default:entry",2);
        var binding=TestExecutionBindings.missionBinding(session);
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var finished=new CountDownLatch(1);
        var failure=new AtomicReference<Throwable>();
        var vfs=new SessionLocalVirtualFileSystem(root) {
            @Override java.util.UUID nextIdentity() {
                entered.countDown();
                try { awaitRelease(release); } catch(IOException ex) { throw new java.io.UncheckedIOException(ex); }
                return super.nextIdentity();
            }
        };
        assertThat(session.resourceStore(vfs,false)).isNull();
        Thread.startVirtualThread(() -> {
            try { ExecutionBindingScope.callWith(binding,() -> vfs.create(session,null,null,out -> out.write(1))); }
            catch(Throwable ex) { failure.set(ex); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            session.completeResources(); session.completeResources();
        } finally { release.countDown(); }
        assertThat(finished.await(5,TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isInstanceOf(IOException.class);
        try(var files=Files.list(root)) { assertThat(files).isEmpty(); }
    }

    @Test void lateHostFilenameCannotRegisterAfterSessionCompletion() throws Exception {
        var session = TestLoomspanSessions.withId("late-filename", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var failure = new AtomicReference<Throwable>();
        var vfs = new SessionLocalVirtualFileSystem(root);
        Thread.startVirtualThread(() -> {
            try { ExecutionBindingScope.callWith(binding, () -> vfs.register(session,
                    new org.springframework.core.io.ByteArrayResource(new byte[]{42}) {
                        @Override public String getFilename() {
                            entered.countDown();
                            try { awaitRelease(release); } catch(IOException ex) { throw new java.io.UncheckedIOException(ex); }
                            return "host";
                        }
                        @Override public InputStream getInputStream() { throw new AssertionError("No content read"); }
                    }, "input")); }
            catch(Throwable ex) { failure.set(ex); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            session.completeResources(); session.completeResources();
        } finally { release.countDown(); }
        assertThat(finished.await(5,TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isInstanceOf(IOException.class);
        try(var files=Files.list(root)) { assertThat(files).isEmpty(); }
    }

    @Test void lateOpenedReaderClosesWithoutUsableAccess() throws Exception {
        var session = TestLoomspanSessions.withId("late-open", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var result = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        var vfs = new SessionLocalVirtualFileSystem(root);
        var resource = ExecutionBindingScope.callWith(binding, () -> vfs.register(session,
                new org.springframework.core.io.AbstractResource() {
                    @Override public String getDescription() { return "controlled source"; }
                    @Override public InputStream getInputStream() throws IOException {
                        entered.countDown(); awaitRelease(release);
                        return new java.io.ByteArrayInputStream(new byte[]{1}) {
                            @Override public void close() { closed.countDown(); }
                        };
                    }
                }, "input"));
        Thread.startVirtualThread(() -> {
            try { resource.getInputStream(); }
            catch (Throwable failure) { result.set(failure); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            binding.requireMission().lifecycle().owningReturned();
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(result.get()).isInstanceOf(IOException.class);
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test void parentCancellationFencesAccessWhileCleanupIsBlocked() throws Exception
    {
        var session = TestLoomspanSessions.withId("authority", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var parent = binding.requireMission();
        var authority = new ResourceOwner(parent);
        var child = new ResourceOwner(new ai.loomspan.internal.core.MissionContext(
                session, "default:entry", "child", parent));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var committed = new AtomicInteger();
        authority.register(() -> {
            entered.countDown();
            try { awaitRelease(release); } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
        });
        Thread closing = Thread.startVirtualThread(() -> parent.lifecycle().beginCancellation(
                binding, new IllegalStateException("cancel"), () -> "cancelled"));
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(child::requireActive).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> child.commit(committed::incrementAndGet)).isInstanceOf(IOException.class);
            assertThat(committed).hasValue(0);
        } finally { release.countDown(); }
        closing.join(java.time.Duration.ofSeconds(5));
        assertThat(closing.isAlive()).isFalse();
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"open,false", "close,false", "publication,false",
            "open,true", "close,true", "publication,true"})
    void cancellationDuringPhysicalPreparationPermanentlyPreventsPublication(String phase, boolean sessionEnd) throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var workerFailure = new AtomicReference<Throwable>();
        var closes = new AtomicInteger();
        var deletes = new AtomicInteger();
        var session = TestLoomspanSessions.withId("physical-preparation", "default:entry", 2);
        var parent = TestExecutionBindings.missionBinding(session);
        var binding = parent.withMission(new ai.loomspan.internal.core.MissionContext(
                session, "default:entry", "physical-child", parent.requireMission()));
        var vfs = new SessionLocalVirtualFileSystem(root) {
            private void pause(String here) throws IOException {
                if (phase.equals(here)) { entered.countDown(); awaitRelease(release); }
            }
            @Override OutputStream openDestination(Path path) throws IOException {
                var raw = super.openDestination(path);
                pause("open");
                return new FilterOutputStream(raw) {
                    @Override public void close() throws IOException {
                        closes.incrementAndGet(); pause("close"); out.close();
                    }
                };
            }
            @Override void beforePublication(Path path) throws IOException { pause("publication"); }
            @Override void deleteDestination(Path path) throws IOException {
                deletes.incrementAndGet(); super.deleteDestination(path); deleted.countDown();
            }
        };
        Thread.startVirtualThread(() -> {
            try {
                ExecutionBindingScope.callWith(binding, () -> {
                    assertThatThrownBy(() -> vfs.create(session, "pending", null, output -> output.write(1)))
                            .isInstanceOf(IOException.class);
                    return null;
                });
            } catch (Throwable failure) { workerFailure.set(failure); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            if (sessionEnd) session.completeResources();
            else parent.requireMission().lifecycle().beginCancellation(parent,
                    new IllegalStateException("cancel"), () -> "physical-cancellation");
            assertThat(deleted.getCount()).isEqualTo(1);
            assertThat(finished.getCount()).isEqualTo(1);
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerFailure.get()).isNull();
        assertThat(deleted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(closes).hasValue(1);
        assertThat(deletes).hasValue(1);
        if (!sessionEnd) TestExecutionBindings.callWithSession(session, () -> {
            assertThatThrownBy(() -> vfs.resolve(session, "ref://pending")).isInstanceOf(IllegalArgumentException.class);
            return null;
        });
    }

    @Test void sameMissionRebindingPreservesResourceView() throws Exception
    {
        var session = TestLoomspanSessions.withId("nested-scopes", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root);
        ExecutionBindingScope.callWith(binding, () -> {
            var parent = vfs.create(session, "shared", null, output -> output.write(1));
            var child = ExecutionBindingScope.callWith(binding, () -> (StoredResource) vfs.resolve(session, "ref://shared"));
            try (var input = child.getInputStream()) { assertThat(input.read()).isEqualTo(1); }
            try (var input = parent.getInputStream()) { assertThat(input.read()).isEqualTo(1); }
            binding.requireMission().lifecycle().owningReturned();
            assertThatThrownBy(child::getInputStream).isInstanceOf(IOException.class);
            return null;
        });
    }

    @Test void verifiedAbsenceReleasesCapacityAtSessionCompletion() throws Exception
    {
        var session = TestLoomspanSessions.withId("absent", "default:entry", 2);
        var cleaned = new CountDownLatch(1);
        var vfs = new SessionLocalVirtualFileSystem(root, 0, 0, 1, 0) {
            @Override void cleanupCompleted() { cleaned.countDown(); }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            vfs.create(session, "file", null, output -> output.write(1)); return null;
        });
        Files.delete(root.resolve(session.entryNamespace()).resolve(session.getSessionId()).resolve("file"));
        session.completeResources();
        assertThat(cleaned.await(5, TimeUnit.SECONDS)).isTrue();
        var next = TestLoomspanSessions.withId("after-absence", "default:entry", 2);
        TestExecutionBindings.callWithSession(next, () -> {
            vfs.create(next, "file", null, output -> output.write(2)); return null;
        });
    }

    @Test void cleanupOfOneBackendPreservesAnotherBackendSharingItsRoot() throws Exception
    {
        var first = TestLoomspanSessions.withId("first-engine", "default:entry", 2);
        var second = TestLoomspanSessions.withId("second-engine", "default:entry", 2);
        var cleaned = new CountDownLatch(1);
        var one = new SessionLocalVirtualFileSystem(root) {
            @Override void cleanupCompleted() { cleaned.countDown(); }
        };
        var two = new SessionLocalVirtualFileSystem(root);
        TestExecutionBindings.callWithSession(first, () -> {
            one.create(first, "nested/file", null, output -> output.write(1)); return null;
        });
        TestExecutionBindings.callWithSession(second, () -> {
            two.create(second, "nested/file", null, output -> output.write(2)); return null;
        });
        first.completeResources();
        assertThat(cleaned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(root.resolve(first.entryNamespace()).resolve(first.getSessionId())).doesNotExist();
        TestExecutionBindings.callWithSession(second, () -> {
            try (var input = two.resolve(second, "ref://nested/file").getInputStream()) {
                assertThat(input.readAllBytes()).containsExactly(2);
            }
            return null;
        });
        assertThat(root.resolve(first.entryNamespace())).isDirectory();
    }

    @Test void blockedCallerSourceDoesNotPreventDestinationReclamation() throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var sourceCloses = new AtomicInteger();
        var workerFailure = new AtomicReference<Throwable>();
        var session = TestLoomspanSessions.withId("source", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root) {
            @Override void deleteDestination(Path path) throws IOException { super.deleteDestination(path); deleted.countDown(); }
        };
        var source = new InputStream() {
            @Override public int read() throws IOException { entered.countDown(); awaitRelease(release); return 1; }
            @Override public void close() { sourceCloses.incrementAndGet(); }
        };
        Thread.startVirtualThread(() -> {
            try {
                ExecutionBindingScope.callWith(binding, () -> {
                    assertThatThrownBy(() -> vfs.create(session, "pending", null, source)).isInstanceOf(IOException.class);
                    return null;
                });
            } catch (Throwable failure) { workerFailure.set(failure); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            binding.requireMission().lifecycle().beginCancellation(binding,
                    new IllegalStateException("cancel"), () -> "cancelled");
            assertThat(deleted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(finished.getCount()).isEqualTo(1);
            assertThat(sourceCloses).hasValue(0);
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(workerFailure.get()).isNull();
        assertThat(sourceCloses).hasValue(0);
    }

    @Test void admittedReadUsesCallerBufferAndCompletesAfterOwnerExpiry() throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var closed = new CountDownLatch(1);
        var session = TestLoomspanSessions.withId("reader", "default:entry", 2);
        var owner = owner(session);
        var delivered = new byte[]{9, 9, 9};
        var failure = new AtomicReference<Throwable>();
        var finished = new CountDownLatch(1);
        InputStream input = owner.track(new InputStream() {
            @Override public int read() { throw new AssertionError("bulk path expected"); }
            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                entered.countDown(); awaitRelease(release); assertThat(bytes).isSameAs(delivered); assertThat(offset).isEqualTo(1); assertThat(length).isEqualTo(1); bytes[offset] = 1; return 1;
            }
            @Override public void close() { closed.countDown(); }
        });
        Thread.startVirtualThread(() -> {
            try { assertThat(input.read(delivered, 1, 1)).isEqualTo(1); } catch (Throwable problem) { failure.set(problem); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            expire(owner);
            assertThatThrownBy(input::read).isInstanceOf(IOException.class);
            assertThatThrownBy(input::available).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> input.skip(1)).isInstanceOf(IOException.class);
            assertThatThrownBy(input::reset).isInstanceOf(IOException.class);
            assertThat(closed.getCount()).isEqualTo(1);
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(failure.get()).isNull();
        assertThat(delivered).containsExactly(9, 1, 9);
        assertThat(closed.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test void independentReadersSettleAfterExpiry() throws Exception
    {
        var session = TestLoomspanSessions.withId("independent", "default:entry", 2);
        var owner = owner(session);
        var sibling = owner(session);
        var entered = new CountDownLatch(2);
        var releases = new CountDownLatch[]{new CountDownLatch(1), new CountDownLatch(1)};
        var closed = new CountDownLatch[]{new CountDownLatch(1), new CountDownLatch(1)};
        var closes = new AtomicInteger[]{new AtomicInteger(), new AtomicInteger()};
        var inputs = new InputStream[2];
        for (int index = 0; index < 2; index++) {
            int reader = index;
            inputs[index] = owner.track(new InputStream() {
                public int read() throws IOException { entered.countDown(); awaitRelease(releases[reader]); return reader + 7; }
                public void close() { closes[reader].incrementAndGet(); closed[reader].countDown(); }
            });
        }
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
             var independent = sibling.track(new java.io.ByteArrayInputStream(new byte[]{42}))) {
            var first = executor.submit((java.util.concurrent.Callable<Integer>)inputs[0]::read);
            var second = executor.submit((java.util.concurrent.Callable<Integer>)inputs[1]::read);
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                expire(owner);
                assertThat(independent.read()).isEqualTo(42);
                releases[0].countDown();
                assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(7);
                assertThat(closed[0].await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(second.isDone()).isFalse();
                assertThat(closes[1]).hasValue(0);
            } finally { releases[0].countDown(); releases[1].countDown(); }
            assertThat(second.get(5, TimeUnit.SECONDS)).isEqualTo(8);
            assertThat(closed[1].await(5, TimeUnit.SECONDS)).isTrue();
            for (int index = 0; index < 2; index++) { inputs[index].close(); assertThat(closes[index]).hasValue(1); }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void bulkTransfersStopAtNextDeniedRead(boolean transfer) throws Exception
    {
        var owner = owner(TestLoomspanSessions.withId("bulk", "default:entry", 2));
        var calls = new AtomicInteger();
        var output = new java.io.ByteArrayOutputStream();
        try (var input = owner.track(new InputStream() {
            public int read() { throw new AssertionError("bulk expected"); }
            public int read(byte[] bytes, int offset, int length) {
                calls.incrementAndGet(); bytes[offset] = 42; expire(owner); return 1;
            }
        })) {
            assertThatThrownBy(() -> { if (transfer) input.transferTo(output); else input.readAllBytes(); })
                    .isInstanceOf(IOException.class);
            assertThat(calls).hasValue(1);
            if (transfer) assertThat(output.toByteArray()).containsExactly(42);
        }
    }

    @Test void blockedCloseDoesNotDelayOtherStreamsOrLogicalRevocation() throws Exception
    {
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        var otherClosed = new CountDownLatch(1);
        var session = TestLoomspanSessions.withId("close", "default:entry", 2);
        var owner = owner(session);
        InputStream blocked = owner.track(new java.io.ByteArrayInputStream(new byte[]{1}) {
            @Override public void close() throws IOException { entered.countDown(); awaitRelease(release); }
        });
        InputStream other = owner.track(new java.io.ByteArrayInputStream(new byte[]{2}) {
            @Override public void close() { otherClosed.countDown(); }
        });
        try {
            expire(owner);
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(otherClosed.await(5, TimeUnit.SECONDS)).isTrue();
            assertThatThrownBy(blocked::read).isInstanceOf(IOException.class);
            assertThatThrownBy(other::read).isInstanceOf(IOException.class);
        } finally { release.countDown(); }
    }

    @Test void publicationBeforeCancellationRemainsReadableByAnotherInvocation() throws Exception
    {
        var session = TestLoomspanSessions.withId("publication-first", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root);
        ExecutionBindingScope.callWith(binding, () -> {
            vfs.create(session, "published", null, output -> output.write(42));
            binding.requireMission().lifecycle().beginCancellation(binding,
                    new IllegalStateException("cancel"), () -> "cancellation");
            return null;
        });
        TestExecutionBindings.callWithSession(session, () -> {
            try (var reader = vfs.resolve(session, "ref://published").getInputStream()) {
                assertThat(reader.readAllBytes()).containsExactly(42);
            }
            return null;
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void runnerCompletionFencesAndRequestsCleanupWithoutWaitingForDelete(boolean fail) throws Exception
    {
        var deleting = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cleaned = new CountDownLatch(1);
        var retained = new AtomicReference<StoredResource>();
        var failure = new IllegalStateException("primary execution failure");
        var vfs = new SessionLocalVirtualFileSystem(root) {
            @Override void deleteDestination(Path path) throws IOException {
                deleting.countDown(); awaitRelease(release); super.deleteDestination(path);
            }
            @Override void cleanupCompleted() { cleaned.countDown(); }
        };
        var runner = new ai.loomspan.internal.core.LoomspanSessionRunner(2,
                ai.loomspan.internal.core.TracePersistencePolicy.NEVER);
        try {
            java.util.concurrent.Callable<String> call = () -> runner.callWithNewSession("default:entry",
                    ai.loomspan.testkit.TestSkillGenerations.snapshot(ai.loomspan.testkit.TestSkillGenerations.empty()),
                    session -> TestExecutionBindings.callWithCurrentSessionMission(() -> {
                        try { retained.set(vfs.create(session, "owned", null, output -> output.write(1))); }
                        catch (IOException problem) { throw new java.io.UncheckedIOException(problem); }
                        if (fail) throw failure;
                        return "result";
                    }));
            if (fail) assertThatThrownBy(call::call).isSameAs(failure);
            else assertThat(call.call()).isEqualTo("result");
            assertThat(deleting.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(cleaned.getCount()).isEqualTo(1);
            assertThatThrownBy(retained.get()::getInputStream).isInstanceOf(IOException.class);
        } finally { release.countDown(); }
        assertThat(cleaned.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test void terminalCleanupReclaimsOwnedFilesAndPreservesUnrelatedContent() throws Exception
    {
        var session = TestLoomspanSessions.withId("cleanup", "default:entry", 2);
        var deleted = new CountDownLatch(1);
        var cleaned = new CountDownLatch(1);
        var vfs = new SessionLocalVirtualFileSystem(root) {
            @Override void cleanupCompleted() { cleaned.countDown(); }
            @Override void deleteDestination(Path path) throws IOException {
                super.deleteDestination(path); deleted.countDown();
            }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            vfs.create(session, "nested/file", null, output -> output.write(1)); return null;
        });
        Path sessionDirectory = root.resolve(session.entryNamespace()).resolve(session.getSessionId());
        Path unrelated = Files.writeString(sessionDirectory.resolve("unrelated"), "keep");
        session.completeResources();
        assertThat(deleted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(cleaned.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(sessionDirectory.resolve("nested/file")).doesNotExist();
        assertThat(unrelated).hasContent("keep");
        assertThat(root).isDirectory();
    }

    @Test void failedTerminalDeletionIsNotRetriedAndOtherEntriesAreReclaimed() throws Exception
    {
        var session = TestLoomspanSessions.withId("failed-cleanup", "default:entry", 2);
        var attempts = new AtomicInteger();
        var completed = new CountDownLatch(1);
        var failedAttempts = new AtomicInteger();
        var vfs = new SessionLocalVirtualFileSystem(root, 0, 0, 2, 0) {
            @Override void cleanupCompleted() { completed.countDown(); }
            @Override void deleteDestination(Path path) throws IOException {
                    attempts.incrementAndGet();
                    if (path.getFileName().toString().equals("fail")) {
                        failedAttempts.incrementAndGet(); throw new IOException("deliberate deletion failure");
                    }
                    super.deleteDestination(path);
            }
        };
        TestExecutionBindings.callWithSession(session, () -> {
            vfs.create(session, "fail", null, output -> output.write(1));
            vfs.create(session, "ok", null, output -> output.write(2)); return null;
        });
        session.completeResources();
        assertThat(completed.await(5, TimeUnit.SECONDS)).isTrue();
        session.completeResources();
        var next = TestLoomspanSessions.withId("next-cleanup", "default:entry", 2);
        TestExecutionBindings.callWithSession(next, () -> {
            vfs.create(next, "fits", null, output -> output.write(3));
            assertThatThrownBy(() -> vfs.create(next, "full", null, output -> output.write(4)))
                    .isInstanceOf(IOException.class); return null;
        });
        assertThat(attempts.get()).isGreaterThanOrEqualTo(2);
        assertThat(failedAttempts).hasValue(1);
        assertThat(root.resolve(session.entryNamespace()).resolve(session.getSessionId()).resolve("fail")).exists();
    }

    @Test void cancellationDiscardsIdleCallbackBeforeItReturns() throws Exception
    {
        verifyCancellationDiscard(false);
    }

    @Test void asynchronousCloseFailureStillDiscardsBeforeCallbackReturns() throws Exception
    {
        verifyCancellationDiscard(false, true);
    }

    @Test void cancellationWaitsForAdmittedWriteBeforeDiscard() throws Exception
    {
        verifyCancellationDiscard(true);
    }

    private void verifyCancellationDiscard(boolean blockWrite) throws Exception
    { verifyCancellationDiscard(blockWrite, false); }

    private void verifyCancellationDiscard(boolean blockWrite, boolean failClose) throws Exception
    {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var deleted = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var deletes = new AtomicInteger();
        var closes = new AtomicInteger();
        var opens = new AtomicInteger();
        var workerFailure = new AtomicReference<Throwable>();
        var session = TestLoomspanSessions.withId("blocked", "default:entry", 2);
        var binding = TestExecutionBindings.missionBinding(session);
        var vfs = new SessionLocalVirtualFileSystem(root, 0, 0, 1, 1) {
            @Override OutputStream openDestination(Path path) throws IOException {
                boolean original = opens.getAndIncrement() == 0;
                return new FilterOutputStream(super.openDestination(path)) {
                    @Override public void write(byte[] bytes, int offset, int length) throws IOException {
                        if (blockWrite) { entered.countDown(); awaitRelease(release); }
                        out.write(bytes, offset, length);
                    }
                    @Override public void close() throws IOException {
                        closes.incrementAndGet(); super.close();
                        if (failClose && original) throw new IOException("deliberate asynchronous close failure");
                    }
                };
            }
            @Override void deleteDestination(Path path) throws IOException {
                deletes.incrementAndGet(); super.deleteDestination(path);
            }
            @Override void discardCompleted(Path path) { deleted.countDown(); }
        };
        var worker = Thread.startVirtualThread(() -> {
            try {
                ExecutionBindingScope.callWith(binding, () -> {
                    assertThatThrownBy(() -> vfs.create(session, "pending", null, output -> {
                        if (!blockWrite) { entered.countDown(); awaitRelease(release); }
                        if (blockWrite) output.write(new byte[]{1});
                        else {
                            // A stale callback may catch every access failure and still return normally.
                            assertThatThrownBy(() -> output.write(new byte[]{1})).isInstanceOf(IOException.class);
                            assertThatThrownBy(output::flush).isInstanceOf(IOException.class);
                            output.close();
                        }
                    })).isInstanceOf(IOException.class);
                    return null;
                });
            } catch (Throwable failure) { workerFailure.set(failure); }
            finally { finished.countDown(); }
        });
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            binding.requireMission().lifecycle().beginCancellation(binding,
                    new IllegalStateException("cancel"), () -> "cancel-failure");
            if (blockWrite) {
                assertThat(deleted.await(100, TimeUnit.MILLISECONDS)).isFalse();
                assertThat(closes).hasValue(0);
            } else {
                assertThat(deleted.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(finished.getCount()).isEqualTo(1);
                TestExecutionBindings.callWithSession(session, () -> {
                    vfs.create(session, "pending", null, output -> output.write(42));
                    return null;
                });
            }
        } finally { release.countDown(); }
        assertThat(finished.await(5, TimeUnit.SECONDS)).isTrue();
        worker.join();
        assertThat(workerFailure.get()).isNull();
        assertThat(deleted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(deletes).hasValue(1);
        assertThat(closes).hasValue(blockWrite ? 1 : 2);
        if (!blockWrite) TestExecutionBindings.callWithSession(session, () -> {
            try (var reader = vfs.resolve(session, "ref://pending").getInputStream()) {
                assertThat(reader.readAllBytes()).containsExactly(42);
            }
            assertThatThrownBy(() -> vfs.create(session, "pending", null, output -> {}))
                    .isInstanceOf(IOException.class).hasMessageContaining("already claimed");
            assertThatThrownBy(() -> vfs.create(session, "other", null, output -> {}))
                    .isInstanceOf(IOException.class).hasMessageContaining("max-resources-per-session");
            return null;
        });
    }

    private static void awaitRelease(CountDownLatch release) throws IOException
    {
        try { if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test release timed out"); }
        catch (InterruptedException failure) { Thread.currentThread().interrupt(); throw new IOException(failure); }
    }

    @Test void cancellationPoisonsCaughtWritesAndPublication() throws Exception
    {
        var session = TestLoomspanSessions.withId("cancelled", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root);
        var binding = TestExecutionBindings.missionBinding(session);
        ExecutionBindingScope.callWith(binding, () -> {
            assertThatThrownBy(() -> vfs.create(session, "late", null, output -> {
                output.write(1);
                binding.requireMission().lifecycle().beginCancellation(binding,
                        new IllegalStateException("cancel"), () -> "cancel-failure");
                assertThatThrownBy(() -> output.write(2)).isInstanceOf(IOException.class);
            })).isInstanceOf(IOException.class);
            return null;
        });
        TestExecutionBindings.callWithSession(session, () -> {
            assertThatThrownBy(() -> vfs.resolve(session, "ref://late"))
                    .isInstanceOf(IllegalArgumentException.class);
            return null;
        });
    }

    @Test void completedSessionCannotCreateFromRetainedBinding() throws Exception
    {
        var session = TestLoomspanSessions.withId("terminal", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root);
        session.completeResources();
        TestExecutionBindings.callWithSession(session, () -> {
            assertThatThrownBy(() -> vfs.create(session, "late", null, output -> output.write(1)))
                    .isInstanceOf(IOException.class);
            return null;
        });
    }

    /** Pre-fix behavioral reproduction using the existing session-only surface. */
    @Test void producerExpiryPreservesConsumerAccess() throws Exception
    {
        var session = TestLoomspanSessions.withId("lifecycle", "default:entry", 2);
        var vfs = new SessionLocalVirtualFileSystem(root);
        InputStream[] retained = new InputStream[1];
        String[] reference = new String[1];
        StoredResource producer = TestExecutionBindings.callWithSession(session, () -> {
            var resource = vfs.create(session, "shared", null, output -> output.write(new byte[]{1, 2, 3}));
            retained[0] = resource.getInputStream();
            reference[0] = resource.reference();
            return resource;
        });
        try (InputStream producerReader = retained[0])
        {
            TestExecutionBindings.callWithSession(session, () -> {
                var consumer = vfs.resolve(session, reference[0]);
                try (InputStream consumerReader = consumer.getInputStream())
                { assertThat(consumerReader.readAllBytes()).containsExactly(1, 2, 3); }
                return null;
            });
            assertThatThrownBy(producerReader::read).isInstanceOf(IOException.class);
            assertThatThrownBy(producer::getInputStream).isInstanceOf(IOException.class);
        }
    }
}
