package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AsciiEncoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.time.Instant;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises cleanup when activity admission and verification registration fail. */
class ActivityAdmissionTest {
    @Test
    void activityAdmissionHonoursMaximumWait() throws Exception {
        RouteConfiguration route = new RouteConfiguration();
        route.setName("admission");
        OutboundMessageMapping mapping = new OutboundMessageMapping() {
            @Override
            public Pair<byte[], Map<String, Object>> encodeCommand(IActivityHandler.ActivityInvocation invocation, AsciiEncoding encoding) {
                return Pair.of(new byte[] {1}, Map.of());
            }
        };
        mapping.setEntity(1);
        mapping.setType(OutboundMessageType.ACTIVITY_DRIVEN);
        mapping.setMaxWaitingTime(50);
        route.setOutboundMessages(List.of(mapping));
        route.initialise(new TcpClientConnectionConfiguration());
        Semaphore lock = (Semaphore) field("connectionSequencer").get(route);
        assertTrue(lock.tryAcquire());
        try {
            Instant now = Instant.now();
            IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(5), 1,
                    now, null, "type", Map.of(), Map.of(), "route", "test");
            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException.class,
                            () -> route.dispatchActivity(invocation)));
            assertEquals(0, lock.availablePermits());
        } finally {
            lock.release();
        }
    }
    @Test
    void failedTimerRegistrationDoesNotRetainTracker() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        timer.shutdownNow();
        RouteConfiguration route = new RouteConfiguration();
        route.setName("admission");
        route.initialise(new TcpClientConnectionConfiguration() {
            @Override public synchronized boolean isOpen() { return true; }
            @Override public boolean writeMessage(byte[] bytes) { return true; }
        });
        IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IDataProcessor.class}, (p, m, a) -> m.getName().equals("getTimerService") ? timer : null);
        field("dataProcessor").set(route, processor);
        AsciiMessageDefinition message = new AsciiMessageDefinition();
        message.setId("ACK");
        StageConfiguration stage = new StageConfiguration();
        stage.setMessage(message);
        stage.setResult(ActivityReportState.OK);
        VerificationConfiguration verification = new VerificationConfiguration();
        verification.setAcceptance(List.of(stage));
        verification.setTimeout(60);
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setMessageDefinition(message);
        mapping.setVerification(verification);
        Semaphore lock = (Semaphore) field("connectionSequencer").get(route);
        assertTrue(lock.tryAcquire());
        Instant now = Instant.now();
        IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(5), 1,
                now, null, "type", Map.of(), Map.of(), "route", "test");
        Method dispatch = RouteConfiguration.class.getDeclaredMethod("internalDispatch", IActivityHandler.ActivityInvocation.class,
                Instant.class, OutboundMessageMapping.class, Pair.class);
        dispatch.setAccessible(true);
        dispatch.invoke(route, invocation, now, mapping, Pair.of(new byte[]{1}, Map.of()));
        assertEquals(1, lock.availablePermits());
        assertTrue(((List<?>) field("activeCommandTrackers").get(route)).isEmpty());
        assertTrue(((Map<?, ?>) field("progressMessageId2commandTracker").get(route)).values().stream().allMatch(v -> ((List<?>) v).isEmpty()));
    }

    @Test
    void failedInitialReportReleasesCommandLock() throws Exception {
        RouteConfiguration route = new RouteConfiguration();
        route.setName("admission");
        route.initialise(new TcpClientConnectionConfiguration());
        IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IDataProcessor.class}, (p, m, a) -> { throw new IllegalStateException("report failure"); });
        field("dataProcessor").set(route, processor);
        Semaphore lock = (Semaphore) field("connectionSequencer").get(route);
        assertTrue(lock.tryAcquire());
        Method dispatch = RouteConfiguration.class.getDeclaredMethod("internalDispatch", IActivityHandler.ActivityInvocation.class,
                Instant.class, OutboundMessageMapping.class, Pair.class);
        dispatch.setAccessible(true);
        Instant now = Instant.now();
        IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(5), 1, now,
                null, "type", Map.of(), Map.of(), "route", "test");
        assertDoesNotThrow(() -> dispatch.invoke(route, invocation, now, new OutboundMessageMapping(), Pair.of(new byte[]{1}, Map.of())));
        assertEquals(1, lock.availablePermits());
    }

    private static Field field(String name) throws Exception {
        Field f = RouteConfiguration.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}

