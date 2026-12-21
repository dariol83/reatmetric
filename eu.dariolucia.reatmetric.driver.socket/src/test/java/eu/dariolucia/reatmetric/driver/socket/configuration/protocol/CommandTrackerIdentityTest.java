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
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that independent commands retain their own verification lifecycle. */
class CommandTrackerIdentityTest {

    @Test
    void internalCommandsCanCompleteInReverseOrder() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class},
                    (proxy, method, args) -> method.getName().equals("getTimerService") ? timer : null);
            RouteConfiguration route = new RouteConfiguration();
            route.setName("identity");
            route.setCommandLock(false);
            route.initialise(new TcpClientConnectionConfiguration());
            field("dataProcessor").set(route, processor);

            AsciiMessageDefinition acknowledgement = new AsciiMessageDefinition();
            acknowledgement.setId("ACK");
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(acknowledgement);
            stage.setMessageFieldIdName("id");
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setFieldIdName("id");
            verification.setTimeout(60);
            verification.setAcceptance(List.of(stage));
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setVerification(verification);

            Method acquire = method("acquireConnectionUsage", CommandTracker.class);
            Method register = method("registerToVerifier", Instant.class, IActivityHandler.ActivityInvocation.class,
                    OutboundMessageMapping.class, Pair.class);
            Method acknowledge = method("internalVerifyAcknowledgement", Instant.class, String.class, String.class,
                    Map.class, byte[].class, String.class);
            CommandTracker first = (CommandTracker) register.invoke(route, Instant.now(), null, mapping,
                    Pair.of(new byte[0], Map.of("id", 1)));
            CommandTracker second = (CommandTracker) register.invoke(route, Instant.now(), null, mapping,
                    Pair.of(new byte[0], Map.of("id", 2)));
            acquire.invoke(route, first);
            acquire.invoke(route, second);
            method("startTimeoutTimer", CommandTracker.class).invoke(route, first);
            method("startTimeoutTimer", CommandTracker.class).invoke(route, second);
            first.announceVerificationStages(processor);
            second.announceVerificationStages(processor);

            acknowledge.invoke(route, Instant.now(), "ACK", null, Map.of("id", 2), new byte[0], "identity");
            List<?> active = (List<?>) field("activeCommandTrackers").get(route);
            assertEquals(1, active.size());
            assertSame(first, active.get(0));
            assertTrue(first.isAlive());
            assertFalse(second.isAlive());

            acknowledge.invoke(route, Instant.now(), "ACK", null, Map.of("id", 1), new byte[0], "identity");
            assertTrue(active.isEmpty());
            assertEquals(0, ((AtomicInteger) field("connectionUsage").get(route)).get());
            assertFalse(first.isAlive());
            assertTrue(((Map<?, ?>) field("progressMessageId2commandTracker").get(route)).values().stream()
                    .allMatch(value -> ((List<?>) value).isEmpty()));
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    void occurrenceIdsWithEqualLowBitsRemainDistinct() {
        Instant now = Instant.now();
        IActivityHandler.ActivityInvocation firstInvocation = invocation(1, now);
        IActivityHandler.ActivityInvocation secondInvocation = invocation(0x1_0000_0001L, now);
        CommandTracker first = new CommandTracker(now, firstInvocation, null, null, "route");
        CommandTracker second = new CommandTracker(now, secondInvocation, null, null, "route");
        assertNotEquals(first, second);
        assertNotEquals(first.getId(), second.getId());
        assertEquals(0x1_0000_0001L, second.getActivityInvocation().getActivityOccurrenceId().asLong());
    }

    private static IActivityHandler.ActivityInvocation invocation(long occurrence, Instant time) {
        return new IActivityHandler.ActivityInvocation(new LongUniqueId(occurrence), 42, time,
                null, "type", Map.of(), Map.of(), "route", "source");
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
