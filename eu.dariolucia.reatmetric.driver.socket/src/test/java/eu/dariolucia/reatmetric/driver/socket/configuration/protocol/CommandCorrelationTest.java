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
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ScheduledExecutorService;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that acknowledgement correlation is present and unambiguous. */
class CommandCorrelationTest {

    @Test
    void missingNullAndMismatchedIdsDoNotVerify() {
        assertFalse(receives(Map.of(), Map.of()));
        Map<String, Object> nullId = new HashMap<>();
        nullId.put("id", null);
        assertFalse(receives(nullId, nullId));
        assertFalse(receives(Map.of("id", 1), Map.of("id", 2)));
        assertTrue(receives(Map.of("id", 1), Map.of("id", 1)));
    }

    @Test
    void binaryCorrelationIdsCompareByContent() {
        assertTrue(receives(Map.of("id", new byte[] {1, 2}), Map.of("id", new byte[] {1, 2})));
        assertFalse(receives(Map.of("id", new byte[] {1, 2}), Map.of("id", new byte[] {1, 3})));
    }

    @Test
    void duplicateOutstandingIdsAndUncorrelatedCommandsAreRejected() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            RouteConfiguration route = new RouteConfiguration();
            route.setCommandLock(false);
            route.initialise(new TcpClientConnectionConfiguration());
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class},
                    (proxy, method, args) -> method.getName().equals("getTimerService") ? timer : null);
            Field processorField = RouteConfiguration.class.getDeclaredField("dataProcessor");
            processorField.setAccessible(true);
            processorField.set(route, processor);
            Method register = RouteConfiguration.class.getDeclaredMethod("registerToVerifier", Instant.class,
                    IActivityHandler.ActivityInvocation.class, OutboundMessageMapping.class, Pair.class);
            register.setAccessible(true);
            OutboundMessageMapping correlated = mapping(true);
            register.invoke(route, Instant.now(), null, correlated, Pair.of(new byte[0], Map.of("id", new byte[] {7})));
            InvocationTargetException missing = assertThrows(InvocationTargetException.class,
                    () -> register.invoke(route, Instant.now(), null, correlated, Pair.of(new byte[0], Map.of())));
            assertInstanceOf(IOException.class, missing.getCause());
            InvocationTargetException duplicate = assertThrows(InvocationTargetException.class,
                    () -> register.invoke(route, Instant.now(), null, correlated, Pair.of(new byte[0], Map.of("id", new byte[] {7}))));
            assertInstanceOf(IOException.class, duplicate.getCause());

            OutboundMessageMapping uncorrelated = mapping(false);
            InvocationTargetException ambiguous = assertThrows(InvocationTargetException.class,
                    () -> register.invoke(route, Instant.now(), null, uncorrelated, Pair.of(new byte[0], Map.of())));
            assertInstanceOf(IOException.class, ambiguous.getCause());
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    void ambiguousAcknowledgementDoesNotCompleteEitherTracker() throws Exception {
        RouteConfiguration route = new RouteConfiguration();
        route.setName("ambiguous");
        route.setCommandLock(false);
        route.initialise(new TcpClientConnectionConfiguration());
        OutboundMessageMapping mapping = mapping(true);
        CommandTracker first = new CommandTracker(Instant.now(), null, mapping,
                Pair.of(new byte[0], Map.of("id", 7)), "ambiguous");
        CommandTracker second = new CommandTracker(Instant.now(), null, mapping,
                Pair.of(new byte[0], Map.of("id", 7)), "ambiguous");
        for (CommandTracker tracker : List.of(first, second)) {
            tracker.registerTimeoutTask(new FutureTask<>(() -> {
                throw new IllegalStateException("Test timer must not run");
            }));
            tracker.announceVerificationStages(null);
        }
        Field indexField = RouteConfiguration.class.getDeclaredField("progressMessageId2commandTracker");
        indexField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<RouteConfiguration.VerificationKey, List<CommandTracker>> index = (Map<RouteConfiguration.VerificationKey, List<CommandTracker>>) indexField.get(route);
        RouteConfiguration.VerificationKey key = new RouteConfiguration.VerificationKey("ACK", null);
        index.put(key, new ArrayList<>(List.of(first, second)));
        Method acknowledge = RouteConfiguration.class.getDeclaredMethod("internalVerifyAcknowledgement",
                Instant.class, String.class, String.class, Map.class, byte[].class, String.class);
        acknowledge.setAccessible(true);
        acknowledge.invoke(route, Instant.now(), "ACK", null, Map.of("id", 7), new byte[0], "ambiguous");
        assertTrue(first.isAlive());
        assertTrue(second.isAlive());
        assertEquals(2, index.get(key).size());
    }

    private static boolean receives(Map<String, Object> command, Map<String, Object> acknowledgement) {
        CommandTracker tracker = new CommandTracker(Instant.now(), null, mapping(true), Pair.of(new byte[0], command), "route");
        tracker.announceVerificationStages(null);
        return tracker.messageReceived(null, Instant.now(), "ACK", "", acknowledgement, "route");
    }

    private static OutboundMessageMapping mapping(boolean correlated) {
        AsciiMessageDefinition ack = new AsciiMessageDefinition();
        ack.setId("ACK");
        StageConfiguration stage = new StageConfiguration();
        stage.setMessage(ack);
        stage.setResult(ActivityReportState.OK);
        VerificationConfiguration verification = new VerificationConfiguration();
        verification.setTimeout(60);
        if (correlated) {
            stage.setMessageFieldIdName("id");
            verification.setFieldIdName("id");
        }
        verification.setAcceptance(List.of(stage));
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setMessageDefinition(ack);
        mapping.setVerification(verification);
        return mapping;
    }
}
