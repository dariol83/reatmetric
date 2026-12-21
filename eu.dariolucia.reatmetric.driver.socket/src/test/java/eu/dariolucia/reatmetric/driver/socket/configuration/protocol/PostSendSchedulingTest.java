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

import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that post-send delays preserve send order without blocking route processing. */
class PostSendSchedulingTest {

    @Test
    void postSendDelayDoesNotBlockOtherRouteWork() throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IDataProcessor.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getTimerService" -> scheduler;
                        case "execute" -> worker.submit((Runnable) args[0]);
                        default -> null;
                    });
            RouteConfiguration route = new RouteConfiguration();
            route.setName("post-delay");
            route.setCommandLock(false);
            TestConnection connection = new TestConnection();
            connection.setRoute(route);
            route.getOutboundMessages().add(mapping("A", 1000));
            route.getOutboundMessages().add(mapping("B", 0));
            route.initialise(connection);
            Field field = RouteConfiguration.class.getDeclaredField("dataProcessor");
            field.setAccessible(true);
            field.set(route, processor);
            connection.startSession();

            route.dispatchOnConnectionCommands();
            assertTrue(connection.firstSent.await(1, TimeUnit.SECONDS));
            CountDownLatch marker = new CountDownLatch(1);
            worker.submit(marker::countDown);
            assertTrue(marker.await(400, TimeUnit.MILLISECONDS), "post-send delay blocked the route worker");
            assertFalse(connection.secondSent.await(250, TimeUnit.MILLISECONDS), "second command was sent too early");
            assertTrue(connection.secondSent.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("A", "B"), connection.sent);
        } finally {
            scheduler.shutdownNow();
            worker.shutdownNow();
            assertTrue(scheduler.awaitTermination(2, TimeUnit.SECONDS));
            assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private static OutboundMessageMapping mapping(String value, int delay) {
        AsciiMessageDefinition definition = new AsciiMessageDefinition() {
            @Override
            public String encode(String secondaryId, Map<String, Object> data) {
                return value;
            }
        };
        definition.setId(value);
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setType(OutboundMessageType.CONNECTION_ACTIVE);
        mapping.setMessageDefinition(definition);
        mapping.setPostSentDelay(delay);
        return mapping;
    }

    private static final class TestConnection extends AbstractConnectionConfiguration {
        private final CountDownLatch firstSent = new CountDownLatch(1);
        private final CountDownLatch secondSent = new CountDownLatch(1);
        private final List<String> sent = new ArrayList<>();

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
            String value = new String(message, java.nio.charset.StandardCharsets.US_ASCII);
            sent.add(value);
            if (value.equals("A")) {
                firstSent.countDown();
            } else {
                secondSent.countDown();
            }
            return true;
        }
    }
}
