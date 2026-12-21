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
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies disconnect cleanup for internal and activity-driven verification. */
class InternalDisconnectTest {

    @Test
    void disconnectRetiresInternalAndActivityTrackers() throws Exception {
        try (Fixture fixture = new Fixture(false)) {
            fixture.addTracker(true, false, false);
            fixture.addTracker(false, true, false);
            fixture.addTracker(true, true, false);
            fixture.addTracker(true, false, true);
            fixture.reports.clear();
            assertDoesNotThrow(() -> { fixture.route.notifyConnectionDisconnection(); });
            fixture.assertRetired();
            assertEquals(List.of(ActivityReportState.UNKNOWN),
                    fixture.reports.stream().map(ActivityProgress::getStatus).toList());
        }
    }

    @Test
    void reportingFailureDoesNotPreventOtherTrackersFromBeingRetired() throws Exception {
        try (Fixture fixture = new Fixture(true)) {
            fixture.addTracker(true, false, true);
            fixture.addTracker(false, true, false);
            fixture.failReports = true;
            assertDoesNotThrow(() -> { fixture.route.notifyConnectionDisconnection(); });
            fixture.assertRetired();
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final RouteConfiguration route = new RouteConfiguration();
        private final List<CommandTracker> trackers = new ArrayList<>();
        private final List<ActivityProgress> reports = new ArrayList<>();
        private final IDataProcessor processor;
        private final Method register;
        private final Method acquire;
        private final boolean allowReportFailure;
        private boolean failReports;

        private Fixture(boolean allowReportFailure) throws Exception {
            this.allowReportFailure = allowReportFailure;
            processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getTimerService" -> timer;
                        case "execute" -> {
                            ((Runnable) args[0]).run();
                            yield CompletableFuture.completedFuture(null);
                        }
                        case "forwardActivityProgress" -> {
                            if (this.allowReportFailure && failReports) {
                                throw new IllegalStateException("injected reporting failure");
                            }
                            reports.add((ActivityProgress) args[0]);
                            yield null;
                        }
                        default -> null;
                    });
            route.setName("disconnect-test");
            route.setCommandLock(false);
            route.initialise(new TcpClientConnectionConfiguration());
            field("dataProcessor").set(route, processor);
            register = method("registerToVerifier", Instant.class, IActivityHandler.ActivityInvocation.class,
                    OutboundMessageMapping.class, Pair.class);
            acquire = method("acquireConnectionUsage", CommandTracker.class);
        }

        private void addTracker(boolean acceptance, boolean execution, boolean activity) throws Exception {
            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setMessageFieldIdName("id");
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setFieldIdName("id");
            verification.setTimeout(60);
            if (acceptance) {
                verification.setAcceptance(List.of(stage));
            }
            if (execution) {
                verification.setExecution(List.of(stage));
            }
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setVerification(verification);
            Instant now = Instant.now();
            IActivityHandler.ActivityInvocation invocation = activity
                    ? new IActivityHandler.ActivityInvocation(new LongUniqueId(5), 1, now, null,
                    "type", Map.of(), Map.of(), "disconnect-test", "test") : null;
            CommandTracker tracker = (CommandTracker) register.invoke(route, now, invocation, mapping,
                    Pair.of(new byte[] {1}, Map.of("id", trackers.size() + 1)));
            acquire.invoke(route, tracker);
            method("startTimeoutTimer", CommandTracker.class).invoke(route, tracker);
            tracker.announceVerificationStages(processor);
            trackers.add(tracker);
        }

        private void assertRetired() throws Exception {
            assertTrue(((List<?>) field("activeCommandTrackers").get(route)).isEmpty());
            assertEquals(0, ((AtomicInteger) field("connectionUsage").get(route)).get());
            assertTrue(trackers.stream().noneMatch(CommandTracker::isAlive));
            assertTrue(((Map<?, ?>) field("progressMessageId2commandTracker").get(route)).values().stream()
                    .allMatch(value -> ((List<?>) value).isEmpty()));
        }

        @Override
        public void close() {
            timer.shutdownNow();
        }
    }

    private static Field field(String name) throws Exception {
        Field field = RouteConfiguration.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    private static Method method(String name, Class<?>... types) throws Exception {
        Method method = RouteConfiguration.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }
}
