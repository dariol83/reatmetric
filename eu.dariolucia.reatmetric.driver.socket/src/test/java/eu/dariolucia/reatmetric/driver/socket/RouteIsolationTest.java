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

package eu.dariolucia.reatmetric.driver.socket;

import eu.dariolucia.reatmetric.api.common.SystemStatus;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.core.api.IRawDataBroker;
import eu.dariolucia.reatmetric.core.api.IServiceCoreContext;
import eu.dariolucia.reatmetric.driver.socket.configuration.SocketConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.UdpConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.OutboundMessageMapping;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.OutboundMessageType;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.InboundMessageMapping;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.StageConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.VerificationConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.CommandTracker;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Checks cross-route isolation and bounded route work queues. */
class RouteIsolationTest {

    @Test
    void verificationTimeoutIsRetriedWhenRouteQueueIsFull() throws Exception {
        SocketDriver driver = createDriver();
        RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            route.setCommandLock(false);
            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setTimeout(1);
            verification.setAcceptance(List.of(stage));
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setVerification(verification);
            Method register = RouteConfiguration.class.getDeclaredMethod("registerToVerifier", Instant.class,
                    IActivityHandler.ActivityInvocation.class, OutboundMessageMapping.class, Pair.class);
            register.setAccessible(true);
            CommandTracker tracker = (CommandTracker) register.invoke(route, Instant.now(), null, mapping,
                    Pair.of(new byte[] {1}, Map.of()));
            Method startTimer = RouteConfiguration.class.getDeclaredMethod("startTimeoutTimer", CommandTracker.class);
            startTimer.setAccessible(true);
            startTimer.invoke(route, tracker);
            driver.execute(route, () -> awaitRelease(blocked, release));
            assertTrue(blocked.await(1, TimeUnit.SECONDS));
            for(int i = 0; i < route.getQueueCapacity(); ++i) {
                driver.execute(route, blocked::getCount);
            }
            Thread.sleep(1200);
            assertTrue(tracker.isAlive());
            release.countDown();
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                while(tracker.isAlive()) {
                    Thread.sleep(10);
                }
            });
        } finally {
            release.countDown();
            driver.dispose();
        }
    }

    @Test
    void asynchronousWritesRespectPostSendDelayAndOrder() throws Exception {
        SocketDriver driver = createDriver();
        RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
        Field parentField = RouteConfiguration.class.getDeclaredField("parentConnection");
        parentField.setAccessible(true);
        Object previousParent = parentField.get(route);
        CountDownLatch sent = new CountDownLatch(2);
        List<String> messages = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        AtomicLong firstTime = new AtomicLong();
        AtomicLong secondTime = new AtomicLong();
        try {
            AbstractConnectionConfiguration connection = new AbstractConnectionConfiguration() {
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
                    String text = new String(message, java.nio.charset.StandardCharsets.US_ASCII);
                    messages.add(text);
                    if(text.equals("A")) {
                        firstTime.set(System.nanoTime());
                    } else {
                        secondTime.set(System.nanoTime());
                    }
                    sent.countDown();
                    return true;
                }

                private void startSession() {
                    setOpen(true);
                    setActive(true);
                }
            };
            connection.setRoute(route);
            Method start = connection.getClass().getDeclaredMethod("startSession");
            start.setAccessible(true);
            start.invoke(connection);
            parentField.set(route, connection);
            route.setCommandLock(false);
            route.getOutboundMessages().clear();
            for(String value : List.of("A", "B")) {
                AsciiMessageDefinition definition = new AsciiMessageDefinition() {
                    @Override
                    public String encode(String secondaryId, Map<String, Object> data) {
                        return value;
                    }
                };
                definition.setId(value);
                OutboundMessageMapping mapping = new OutboundMessageMapping();
                mapping.setMessageDefinition(definition);
                mapping.setType(OutboundMessageType.CONNECTION_ACTIVE);
                mapping.setPostSentDelay(value.equals("A") ? 200 : 0);
                route.getOutboundMessages().add(mapping);
            }
            route.dispatchOnConnectionCommands();
            assertTrue(sent.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("A", "B"), messages);
            assertTrue(TimeUnit.NANOSECONDS.toMillis(secondTime.get() - firstTime.get()) >= 200);
        } finally {
            parentField.set(route, previousParent);
            driver.dispose();
        }
    }

    @Test
    void acknowledgementReceivedDuringWriteIsVerifiedAfterRelease() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
        Field parentField = RouteConfiguration.class.getDeclaredField("parentConnection");
        parentField.setAccessible(true);
        Object previousParent = parentField.get(route);
        Field activeField = RouteConfiguration.class.getDeclaredField("activeCommandTrackers");
        activeField.setAccessible(true);
        try {
            AbstractConnectionConfiguration connection = new AbstractConnectionConfiguration() {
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
                    awaitRelease(started, release);
                    return true;
                }

                private void startSession() {
                    setOpen(true);
                    setActive(true);
                }
            };
            connection.setRoute(route);
            Method start = connection.getClass().getDeclaredMethod("startSession");
            start.setAccessible(true);
            start.invoke(connection);
            route.setCommandLock(false);
            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            ack.setTemplate("ACK");
            ack.setSymbols(List.of());
            ack.initialise();
            InboundMessageMapping inbound = new InboundMessageMapping();
            inbound.setMessageDefinition(ack);
            route.getInboundMessages().clear();
            route.getInboundMessages().add(inbound);
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setType(OutboundMessageType.CONNECTION_ACTIVE);
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setTimeout(60);
            verification.setAcceptance(List.of(stage));
            mapping.setVerification(verification);
            route.getOutboundMessages().clear();
            route.getOutboundMessages().add(mapping);
            route.initialise(connection);
            route.dispatchOnConnectionCommands();
            assertTrue(started.await(1, TimeUnit.SECONDS));
            route.onAsciiMessageReceived("ACK", new byte[] {'A', 'C', 'K'}, connection.getSessionGeneration());
            driver.execute(route, () -> assertTrue(connection.isActive())).get(1, TimeUnit.SECONDS);
            assertEquals(1, ((List<?>) activeField.get(route)).size());
            release.countDown();
            assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                while (!((List<?>) activeField.get(route)).isEmpty()) {
                    Thread.sleep(10);
                }
            });
        } finally {
            release.countDown();
            parentField.set(route, previousParent);
            driver.dispose();
        }
    }

    @Test
    void stalledWriteDoesNotBlockTheSameRoutesWorker() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch marker = new CountDownLatch(1);
        RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
        Field parentField = RouteConfiguration.class.getDeclaredField("parentConnection");
        parentField.setAccessible(true);
        Object previousParent = parentField.get(route);
        Field activeField = RouteConfiguration.class.getDeclaredField("activeCommandTrackers");
        activeField.setAccessible(true);
        try {
            AbstractConnectionConfiguration connection = new AbstractConnectionConfiguration() {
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
                    awaitRelease(started, release);
                    return true;
                }

                private void startSession() {
                    setOpen(true);
                    setActive(true);
                }
            };
            connection.setRoute(route);
            Method start = connection.getClass().getDeclaredMethod("startSession");
            start.setAccessible(true);
            start.invoke(connection);
            parentField.set(route, connection);
            route.setCommandLock(false);
            AsciiMessageDefinition command = new AsciiMessageDefinition() {
                @Override
                public String encode(String secondaryId, Map<String, Object> data) {
                    return "CMD";
                }
            };
            command.setId("CMD");
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(command);
            mapping.setType(OutboundMessageType.CONNECTION_ACTIVE);
            route.getOutboundMessages().clear();
            route.getOutboundMessages().add(mapping);
            route.dispatchOnConnectionCommands();
            assertTrue(started.await(1, TimeUnit.SECONDS));
            driver.execute(route, marker::countDown);
            assertTrue(marker.await(1, TimeUnit.SECONDS), "route processing blocked behind socket write");
        } finally {
            release.countDown();
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                    while (!((List<?>) activeField.get(route)).isEmpty()) {
                        Thread.sleep(10);
                    }
                });
            } finally {
                parentField.set(route, previousParent);
                driver.dispose();
            }
        }
    }

    @Test
    void stalledRouteDoesNotBlockAnotherRoute() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch other = new CountDownLatch(1);
        try {
            SocketConfiguration configuration = configuration(driver);
            RouteConfiguration first = configuration.getConnections().get(0).getRoute();
            RouteConfiguration second = configuration.getConnections().get(1).getRoute();
            driver.execute(first, () -> awaitRelease(blocked, release));
            assertTrue(blocked.await(1, TimeUnit.SECONDS));
            driver.execute(second, other::countDown);
            assertTrue(other.await(1, TimeUnit.SECONDS), "second route was blocked by the first");
        } finally {
            release.countDown();
            driver.dispose();
        }
    }

    @Test
    void routeQueueRejectsWorkBeyondItsCapacity() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger completed = new AtomicInteger();
        try {
            RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
            driver.execute(route, () -> awaitRelease(blocked, release));
            assertTrue(blocked.await(1, TimeUnit.SECONDS));
            for (int i = 0; i < route.getQueueCapacity(); ++i) {
                driver.execute(route, completed::incrementAndGet);
            }
            assertThrows(RejectedExecutionException.class, () -> driver.execute(route, completed::incrementAndGet));
        } finally {
            release.countDown();
            driver.dispose();
        }
    }

    @Test
    void tcpInboundWaitsForQueueCapacity() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch attempting = new CountDownLatch(1);
        CountDownLatch submitted = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        Thread reader = null;
        try {
            RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
            driver.execute(route, () -> awaitRelease(blocked, release));
            assertTrue(blocked.await(1, TimeUnit.SECONDS));
            for (int i = 0; i < route.getQueueCapacity(); ++i) {
                driver.execute(route, delivered::getCount);
            }
            reader = Thread.ofPlatform().daemon().start(() -> {
                attempting.countDown();
                driver.executeInbound(route, delivered::countDown, true);
                submitted.countDown();
            });
            assertTrue(attempting.await(1, TimeUnit.SECONDS));
            assertFalse(submitted.await(150, TimeUnit.MILLISECONDS));
            release.countDown();
            assertTrue(submitted.await(2, TimeUnit.SECONDS));
            assertTrue(delivered.await(2, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            if (reader != null) {
                reader.join(2000);
            }
            driver.dispose();
        }
    }

    @Test
    void udpInboundIsDroppedAndCountedWhenQueueIsFull() throws Exception {
        SocketDriver driver = createDriver();
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Field parentField = RouteConfiguration.class.getDeclaredField("parentConnection");
        parentField.setAccessible(true);
        RouteConfiguration route = configuration(driver).getConnections().get(0).getRoute();
        Object previousParent = parentField.get(route);
        try {
            driver.execute(route, () -> awaitRelease(blocked, release));
            assertTrue(blocked.await(1, TimeUnit.SECONDS));
            for (int i = 0; i < route.getQueueCapacity(); ++i) {
                driver.execute(route, blocked::getCount);
            }
            UdpConnectionConfiguration udp = new UdpConnectionConfiguration();
            udp.setRoute(route);
            parentField.set(route, udp);
            route.onBinaryMessageReceived(new byte[] {1}, 0);
            assertEquals(1, udp.getDroppedPduCount());
        } finally {
            parentField.set(route, previousParent);
            release.countDown();
            driver.dispose();
        }
    }

    private static SocketDriver createDriver() throws Exception {
        IRawDataBroker broker = (IRawDataBroker) Proxy.newProxyInstance(RouteIsolationTest.class.getClassLoader(),
                new Class<?>[] {IRawDataBroker.class}, (proxy, method, args) ->
                        method.getName().equals("nextRawDataId") ? new LongUniqueId(1) : null);
        IServiceCoreContext context = (IServiceCoreContext) Proxy.newProxyInstance(RouteIsolationTest.class.getClassLoader(),
                new Class<?>[] {IServiceCoreContext.class}, (proxy, method, args) ->
                        method.getName().equals("getRawDataBroker") ? broker : null);
        AtomicReference<SystemStatus> status = new AtomicReference<>();
        Path configuration = Path.of(RouteIsolationTest.class.getClassLoader()
                .getResource("ascii_double/ascii_double_driver.xml").toURI());
        SocketDriver driver = new SocketDriver();
        driver.initialise("route-isolation", configuration.toString(), context, null,
                (name, value) -> status.set(value));
        assertEquals(SystemStatus.NOMINAL, status.get());
        return driver;
    }

    private static SocketConfiguration configuration(SocketDriver driver) throws Exception {
        Field field = SocketDriver.class.getDeclaredField("configuration");
        field.setAccessible(true);
        return (SocketConfiguration) field.get(driver);
    }

    private static void awaitRelease(CountDownLatch started, CountDownLatch release) {
        started.countDown();
        try {
            release.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
