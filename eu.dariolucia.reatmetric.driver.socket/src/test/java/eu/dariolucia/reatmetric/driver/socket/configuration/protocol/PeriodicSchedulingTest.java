/*
 * Copyright (c) 2026 Dario Lucia (https://www.dariolucia.eu)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *           http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that periodic command scheduling cannot block or terminate verification timers. */
class PeriodicSchedulingTest {

    @Test
    void busyPeriodicRouteDoesNotDelayAnotherRoutesTimeout() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            assertTrue(fixture.lock.tryAcquire());
            try {
                fixture.route.startDispatchingOfPeriodicCommands();
                RouteConfiguration other = new RouteConfiguration();
                other.setName("other");
                other.setCommandLock(false);
                other.initialise(new TestConnection());
                field("dataProcessor").set(other, fixture.processor);
                AsciiMessageDefinition ack = definition(false);
                StageConfiguration stage = new StageConfiguration();
                stage.setMessage(ack);
                stage.setResult(ActivityReportState.OK);
                VerificationConfiguration verification = new VerificationConfiguration();
                verification.setTimeout(2);
                verification.setAcceptance(List.of(stage));
                OutboundMessageMapping mapping = new OutboundMessageMapping();
                mapping.setMessageDefinition(ack);
                mapping.setVerification(verification);
                Method register = RouteConfiguration.class.getDeclaredMethod("registerToVerifier", Instant.class,
                        IActivityHandler.ActivityInvocation.class, OutboundMessageMapping.class, Pair.class);
                register.setAccessible(true);
                CommandTracker tracker = (CommandTracker) register.invoke(other, Instant.now(), null, mapping,
                        Pair.of(new byte[] {1}, Map.of()));
                Method startTimer = RouteConfiguration.class.getDeclaredMethod("startTimeoutTimer", CommandTracker.class);
                startTimer.setAccessible(true);
                startTimer.invoke(other, tracker);
                assertTrue(tracker.isAlive());
                assertTimeoutPreemptively(Duration.ofMillis(3200), () -> {
                    while (tracker.isAlive()) {
                        Thread.sleep(10);
                    }
                });
            } finally {
                fixture.lock.release();
            }
        }
    }

    @Test
    void periodicEncodingFailureDoesNotStopSubsequentTimerTasks() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            CountDownLatch laterTask = new CountDownLatch(1);
            fixture.route.startDispatchingOfPeriodicCommands();
            fixture.timer.schedule(new TimerTask() {
                @Override
                public void run() {
                    laterTask.countDown();
                }
            }, 1600, TimeUnit.MILLISECONDS);
            assertTrue(laterTask.await(2500, TimeUnit.MILLISECONDS));
            assertTrue(fixture.connection.sent.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void periodicTicksAreCoalescedWhileTheWorkerIsBusy() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            CountDownLatch started = new CountDownLatch(1);
            CountDownLatch unblock = new CountDownLatch(1);
            fixture.worker.submit(() -> {
                started.countDown();
                try {
                    unblock.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            try {
                assertTrue(started.await(1, TimeUnit.SECONDS));
                fixture.route.startDispatchingOfPeriodicCommands();
                Thread.sleep(2300);
                assertEquals(1, fixture.submissions.get());
            } finally {
                unblock.countDown();
            }
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final RouteConfiguration route = new RouteConfiguration();
        private final TestConnection connection = new TestConnection();
        private final IDataProcessor processor;
        private final Semaphore lock;
        private final AtomicInteger submissions = new AtomicInteger();

        private Fixture(boolean failEncoding) throws Exception {
            processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getTimerService" -> timer;
                        case "execute" -> {
                            submissions.incrementAndGet();
                            yield worker.submit((Runnable) args[0]);
                        }
                        default -> null;
                    });
            connection.setRoute(route);
            route.setName("periodic");
            OutboundMessageMapping periodic = new OutboundMessageMapping();
            periodic.setType(OutboundMessageType.PERIODIC);
            periodic.setMessageDefinition(definition(failEncoding));
            periodic.setPeriod(1);
            periodic.setMaxWaitingTime(3000);
            route.getOutboundMessages().add(periodic);
            route.initialise(connection);
            field("dataProcessor").set(route, processor);
            lock = (Semaphore) field("connectionSequencer").get(route);
            connection.startSession();
        }

        @Override
        public void close() throws Exception {
            route.stopDispatchingOfPeriodicCommands();
            timer.shutdownNow();
            worker.shutdownNow();
            assertTrue(timer.awaitTermination(2, TimeUnit.SECONDS));
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private static AsciiMessageDefinition definition(boolean failEncoding) {
        AtomicBoolean failNext = new AtomicBoolean(failEncoding);
        AsciiMessageDefinition definition = new AsciiMessageDefinition() {
            @Override
            public String encode(String secondaryId, Map<String, Object> data) {
                if (failNext.compareAndSet(true, false)) {
                    throw new IllegalStateException("injected periodic encoding failure");
                }
                return "CMD";
            }
        };
        definition.setId("CMD");
        return definition;
    }

    private static final class TestConnection extends AbstractConnectionConfiguration {
        private final CountDownLatch sent = new CountDownLatch(1);
        private void startSession() {
            setOpen(true);
            setActive(true);
        }

        @Override
        public ConnectionType getType() {
            return ConnectionType.TCP;
        }

        @Override
        protected void connectionLoop() {
            throw new IllegalStateException("Test connection does not start a reader");
        }

        @Override
        public boolean writeMessage(byte[] message) {
            sent.countDown();
            return true;
        }
    }

    private static Field field(String name) throws Exception {
        Field field = RouteConfiguration.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
