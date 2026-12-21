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
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.InitType;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.FixedLengthDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises queued acknowledgements and verification across transport sessions. */
class SessionVerificationTest {

    @Test
    void abruptTcpDisconnectFinalizesPendingActivityAsUnknown() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        CountDownLatch unknown = new CountDownLatch(1);
        IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getTimerService" -> timer;
                    case "execute" -> worker.submit((Runnable) args[0]);
                    case "forwardActivityProgress" -> {
                        if (((ActivityProgress) args[0]).getStatus() == ActivityReportState.UNKNOWN) {
                            unknown.countDown();
                        }
                        yield null;
                    }
                    default -> null;
                });
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            RouteConfiguration route = new RouteConfiguration();
            route.setName("peer-loss");
            route.setCommandLock(false);
            TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
            connection.setName("peer-loss");
            connection.setInit(InitType.CONNECTOR);
            connection.setRoute(route);
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(server.getLocalPort());
            connection.setTimeout(500);
            FixedLengthDecoding decoder = new FixedLengthDecoding();
            decoder.setLength(1);
            connection.setDecodingStrategy(decoder);
            route.initialise(connection);
            field("dataProcessor").set(route, processor);

            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setTimeout(60);
            verification.setAcceptance(List.of(stage));
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setVerification(verification);
            Method register = method("registerToVerifier", Instant.class, IActivityHandler.ActivityInvocation.class,
                    OutboundMessageMapping.class, Pair.class);
            Method acquire = method("acquireConnectionUsage", CommandTracker.class);
            connection.openConnection();
            try (Socket peer = server.accept()) {
                assertTrue(connection.waitForActive(1500));
                CommandTracker tracker = register(route, register, acquire, mapping, 1);
                tracker.announceVerificationStages(processor);
                peer.shutdownOutput();
                assertTrue(unknown.await(2, TimeUnit.SECONDS));
                assertTrue(worker.submit(() -> true).get(2, TimeUnit.SECONDS));
                assertFalse(tracker.isAlive());
                assertTrue(((List<?>) field("activeCommandTrackers").get(route)).isEmpty());
                assertEquals(0, ((AtomicInteger) field("connectionUsage").get(route)).get());
            } finally {
                connection.closeConnection();
            }
        } finally {
            timer.shutdownNow();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void queuedInternalCommandDoesNotCrossSessionBoundary() throws Exception {
        Queue<Runnable> tasks = new ArrayDeque<>();
        IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> {
                    if (method.getName().equals("execute")) {
                        tasks.add((Runnable) args[0]);
                        return CompletableFuture.completedFuture(null);
                    }
                    return null;
                });
        RouteConfiguration route = new RouteConfiguration();
        route.setName("session-test");
        route.setCommandLock(false);
        TestConnection connection = new TestConnection();
        connection.setRoute(route);
        AsciiMessageDefinition command = new AsciiMessageDefinition();
        command.setId("CMD");
        command.setTemplate("CMD");
        command.setSymbols(List.of());
        command.initialise();
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setMessageDefinition(command);
        mapping.setType(OutboundMessageType.CONNECTION_ACTIVE);
        route.getOutboundMessages().add(mapping);
        route.initialise(connection);
        field("dataProcessor").set(route, processor);

        connection.startSession();
        route.dispatchOnConnectionCommands();
        assertEquals(1, tasks.size());
        connection.loseSession();
        connection.startSession();
        while (!tasks.isEmpty()) {
            tasks.remove().run();
        }
        assertEquals(0, connection.writes.get(), "old-session command was sent in the new session");
    }

    @Test
    void staleAcknowledgementCannotCompleteANewSessionsCommand() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        Queue<Runnable> tasks = new ArrayDeque<>();
        List<ActivityProgress> reports = new ArrayList<>();
        try {
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getTimerService" -> timer;
                        case "getNextRawDataId" -> new LongUniqueId(10);
                        case "execute" -> {
                            tasks.add((Runnable) args[0]);
                            yield CompletableFuture.completedFuture(null);
                        }
                        case "forwardActivityProgress" -> {
                            reports.add((ActivityProgress) args[0]);
                            yield null;
                        }
                        default -> null;
                    });
            RouteConfiguration route = new RouteConfiguration();
            route.setName("session-test");
            route.setCommandLock(false);
            TestConnection connection = new TestConnection();
            connection.setRoute(route);
            connection.setSource("test");
            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            ack.setTemplate("ACK");
            ack.setSymbols(List.of());
            ack.initialise();
            InboundMessageMapping inbound = new InboundMessageMapping();
            inbound.setMessageDefinition(ack);
            route.getInboundMessages().add(inbound);
            route.initialise(connection);
            field("dataProcessor").set(route, processor);

            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setTimeout(60);
            verification.setAcceptance(List.of(stage));
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setVerification(verification);
            Method register = method("registerToVerifier", Instant.class, IActivityHandler.ActivityInvocation.class,
                    OutboundMessageMapping.class, Pair.class);
            Method acquire = method("acquireConnectionUsage", CommandTracker.class);

            connection.startSession();
            CommandTracker old = register(route, register, acquire, mapping, 1);
            old.announceVerificationStages(processor);
            @SuppressWarnings("unchecked")
            Map<OutboundMessageMapping, CommandTracker> lastCommands =
                    (Map<OutboundMessageMapping, CommandTracker>) field("outboundMessage2lastCommand").get(route);
            OutboundMessageMapping oldMapping = new OutboundMessageMapping();
            lastCommands.put(oldMapping, old);
            field("lastDispatchedCommand").set(route, old);
            reports.clear();
            route.onAsciiMessageReceived("ACK", new byte[] {'A', 'C', 'K'});
            Method timeout = method("timeout", CommandTracker.class);
            tasks.add(() -> {
                try {
                    timeout.invoke(route, old);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
            connection.loseSession();
            connection.startSession();
            CommandTracker current = register(route, register, acquire, mapping, 2);
            current.announceVerificationStages(processor);
            lastCommands.put(mapping, current);
            field("lastDispatchedCommand").set(route, current);
            reports.clear();

            while (!tasks.isEmpty()) {
                tasks.remove().run();
            }
            List<?> active = (List<?>) field("activeCommandTrackers").get(route);
            assertEquals(1, active.size());
            assertSame(current, active.get(0));
            assertTrue(current.isAlive());
            assertFalse(old.isAlive());
            assertEquals(1, ((AtomicInteger) field("connectionUsage").get(route)).get());
            assertEquals(List.of(ActivityReportState.UNKNOWN), reports.stream().map(ActivityProgress::getStatus).toList());
            assertEquals(1, reports.get(0).getOccurrenceId().asLong());
            assertFalse(lastCommands.containsKey(oldMapping));
            assertSame(current, lastCommands.get(mapping));
            assertSame(current, field("lastDispatchedCommand").get(route));
        } finally {
            timer.shutdownNow();
        }
    }

    private static CommandTracker register(RouteConfiguration route, Method register, Method acquire,
                                           OutboundMessageMapping mapping, long occurrence) throws Exception {
        Instant now = Instant.now();
        IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(
                new LongUniqueId(occurrence), 42, now, null, "type", Map.of(), Map.of(), "session-test", "test");
        CommandTracker tracker = (CommandTracker) register.invoke(route, now, invocation, mapping,
                Pair.of(new byte[] {1}, Map.of()));
        acquire.invoke(route, tracker);
        method("startTimeoutTimer", CommandTracker.class).invoke(route, tracker);
        return tracker;
    }

    private static final class TestConnection extends AbstractConnectionConfiguration {
        private final AtomicInteger writes = new AtomicInteger();
        private void startSession() {
            setOpen(true);
            setActive(true);
        }

        private void loseSession() {
            setActive(false);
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
            writes.incrementAndGet();
            return true;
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
