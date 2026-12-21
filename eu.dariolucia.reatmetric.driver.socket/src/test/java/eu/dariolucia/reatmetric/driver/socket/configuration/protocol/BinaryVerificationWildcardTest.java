package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.BinaryMessageDefinition;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises binary acknowledgement stages with exact and wildcard secondary IDs. */
class BinaryVerificationWildcardTest {
    @Test
    void omittedSecondaryIdMatchesIdentifiedBinaryMessage() throws Exception {
        try (Fixture f = new Fixture()) {
            CommandTracker tracker = f.register(null);
            f.acknowledge("ACTUAL");
            assertFalse(tracker.isAlive());
            assertTrue(f.active().isEmpty());
        }
    }

    @Test
    void exactSecondaryIdDoesNotMatchUnrelatedMessage() throws Exception {
        try (Fixture f = new Fixture()) {
            CommandTracker tracker = f.register("EXPECTED");
            f.acknowledge("OTHER");
            assertTrue(tracker.isAlive());
            f.acknowledge("EXPECTED");
            assertFalse(tracker.isAlive());
        }
    }

    private static class Fixture implements AutoCloseable {
        final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        final RouteConfiguration route = new RouteConfiguration();
        final IDataProcessor processor;
        final BinaryMessageDefinition message = new BinaryMessageDefinition();
        Fixture() throws Exception {
            route.setCommandLock(false);
            route.initialise(new TcpClientConnectionConfiguration());
            processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{IDataProcessor.class}, (p, m, a) -> m.getName().equals("getTimerService") ? timer : null);
            Field field = RouteConfiguration.class.getDeclaredField("dataProcessor");
            field.setAccessible(true);
            field.set(route, processor);
            message.setId("BINARY");
        }
        CommandTracker register(String secondary) throws Exception {
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(message);
            stage.setMessageSecondaryId(secondary);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setAcceptance(List.of(stage));
            verification.setTimeout(60);
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(message);
            mapping.setVerification(verification);
            CommandTracker tracker = (CommandTracker) method("registerToVerifier", Instant.class, IActivityHandler.ActivityInvocation.class,
                    OutboundMessageMapping.class, Pair.class).invoke(route, Instant.now(), null, mapping, Pair.of(new byte[]{1}, Map.of()));
            method("startTimeoutTimer", CommandTracker.class).invoke(route, tracker);
            tracker.announceVerificationStages(processor);
            return tracker;
        }
        void acknowledge(String secondary) throws Exception {
            method("internalVerifyAcknowledgement", Instant.class, String.class, String.class, Map.class, byte[].class, String.class)
                    .invoke(route, Instant.now(), "BINARY", secondary, Map.of(), new byte[]{1}, "route");
        }
        List<?> active() throws Exception {
            Field field = RouteConfiguration.class.getDeclaredField("activeCommandTrackers");
            field.setAccessible(true);
            return (List<?>) field.get(route);
        }
        Method method(String name, Class<?>... types) throws Exception {
            Method method = RouteConfiguration.class.getDeclaredMethod(name, types);
            method.setAccessible(true);
            return method;
        }
        public void close() { timer.shutdownNow(); }
    }
}
