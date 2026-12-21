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
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.InitType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that every on-demand command releases its command lock exactly once. */
class CommandLockLifecycleTest {

    @Test
    void commandWithoutVerificationReleasesExactlyOnePermit() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.dispatch(false, true);
            fixture.assertIdle();
        }
    }

    @Test
    void acknowledgedCommandReleasesExactlyOnePermit() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.dispatch(true, true);
            assertFalse(fixture.semaphore.tryAcquire());
            fixture.acknowledge();
            fixture.assertIdle();
            assertTrue(fixture.semaphore.tryAcquire());
            assertFalse(fixture.semaphore.tryAcquire());
            fixture.semaphore.release();
        }
    }

    @Test
    void timedOutCommandReleasesExactlyOnePermit() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.dispatch(true, true);
            CommandTracker tracker = (CommandTracker) fixture.active().get(0);
            fixture.timeout.invoke(fixture.route, tracker);
            fixture.assertIdle();
        }
    }

    @Test
    void failedWriteReleasesExactlyOnePermit() throws Exception {
        try (Fixture fixture = new Fixture()) {
            fixture.dispatch(true, false);
            fixture.assertIdle();
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        private final RouteConfiguration route = new RouteConfiguration();
        private final TestConnection connection = new TestConnection();
        private final Semaphore semaphore;
        private final Method dispatch;
        private final Method acknowledge;
        private final Method timeout;
        private final AsciiMessageDefinition message = new AsciiMessageDefinition();

        private Fixture() throws Exception {
            route.setName("lock-test");
            connection.setInit(InitType.ON_DEMAND);
            connection.setRoute(route);
            route.initialise(connection);
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class},
                    (proxy, method, args) -> method.getName().equals("getTimerService") ? timer : null);
            field("dataProcessor").set(route, processor);
            semaphore = (Semaphore) field("connectionSequencer").get(route);
            dispatch = method("internalDispatch", Instant.class, OutboundMessageMapping.class, Pair.class);
            acknowledge = method("internalVerifyAcknowledgement", Instant.class, String.class, String.class,
                    Map.class, byte[].class, String.class);
            timeout = method("timeout", CommandTracker.class);
            message.setId("ACK");
        }

        private void dispatch(boolean verified, boolean succeeds) throws Exception {
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(message);
            if (verified) {
                StageConfiguration stage = new StageConfiguration();
                stage.setMessage(message);
                stage.setResult(ActivityReportState.OK);
                VerificationConfiguration verification = new VerificationConfiguration();
                verification.setTimeout(60);
                verification.setAcceptance(List.of(stage));
                mapping.setVerification(verification);
            }
            connection.succeeds = succeeds;
            assertTrue(semaphore.tryAcquire());
            dispatch.invoke(route, Instant.now(), mapping, Pair.of(new byte[] {1}, Map.of()));
        }

        private void acknowledge() throws Exception {
            acknowledge.invoke(route, Instant.now(), "ACK", null, Map.of(), new byte[0], "lock-test");
        }

        private List<?> active() throws Exception {
            return (List<?>) field("activeCommandTrackers").get(route);
        }

        private void assertIdle() throws Exception {
            assertEquals(1, semaphore.availablePermits());
            assertEquals(0, ((AtomicInteger) field("connectionUsage").get(route)).get());
            assertTrue(active().isEmpty());
        }

        @Override
        public void close() {
            timer.shutdownNow();
        }
    }

    private static final class TestConnection extends AbstractConnectionConfiguration {
        private boolean open;
        private boolean succeeds;

        @Override
        public ConnectionType getType() {
            return ConnectionType.TCP;
        }

        @Override
        public synchronized void openConnection() {
            open = true;
        }

        @Override
        public void closeConnection() {
            open = false;
            getRoute().notifyConnectionDisconnection();
        }

        @Override
        public synchronized boolean isOpen() {
            return open;
        }

        @Override
        public boolean waitForActive(int timeout) {
            return open;
        }

        @Override
        protected void connectionLoop() {
            throw new IllegalStateException("Test connection does not start a reader");
        }

        @Override
        public boolean writeMessage(byte[] message) {
            return succeeds;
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
