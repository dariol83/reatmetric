package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.InitType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** Checks correlation registration does not start the verification clock before send. */
class VerificationStartTimingTest {
    @Test
    void slowWriteDoesNotConsumeVerificationWindow() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration() {
            @Override public synchronized void openConnection() { }
            @Override public void closeConnection() { }
            @Override public boolean waitForActive(int timeout) { return true; }
            @Override public synchronized boolean isOpen() { return true; }
            @Override public boolean writeMessage(byte[] bytes) {
                entered.countDown();
                try { return release.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
            }
        };
        connection.setInit(InitType.ON_DEMAND);
        RouteConfiguration route = new RouteConfiguration();
        route.initialise(connection);
        IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IDataProcessor.class}, (p, m, a) -> m.getName().equals("getTimerService") ? timer : null);
        Field data = RouteConfiguration.class.getDeclaredField("dataProcessor");
        data.setAccessible(true);
        data.set(route, processor);
        AsciiMessageDefinition ack = new AsciiMessageDefinition();
        ack.setId("ACK");
        StageConfiguration stage = new StageConfiguration();
        stage.setMessage(ack);
        stage.setResult(ActivityReportState.OK);
        VerificationConfiguration verification = new VerificationConfiguration();
        verification.setAcceptance(List.of(stage));
        verification.setTimeout(1);
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setMessageDefinition(ack);
        mapping.setVerification(verification);
        Field lockField = RouteConfiguration.class.getDeclaredField("connectionSequencer");
        lockField.setAccessible(true);
        Semaphore lock = (Semaphore) lockField.get(route);
        assertTrue(lock.tryAcquire());
        Method dispatch = RouteConfiguration.class.getDeclaredMethod("internalDispatch", Instant.class, OutboundMessageMapping.class, Pair.class);
        dispatch.setAccessible(true);
        Thread writer = Thread.ofPlatform().daemon().start(() -> {
            try { dispatch.invoke(route, Instant.now(), mapping, Pair.of(new byte[] {1}, Map.of())); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        });
        try {
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            Thread.sleep(1100);
            Field active = RouteConfiguration.class.getDeclaredField("activeCommandTrackers");
            active.setAccessible(true);
            CommandTracker tracker = (CommandTracker) ((List<?>) active.get(route)).get(0);
            assertFalse(tracker.isAlive());
            release.countDown();
            writer.join(1000);
            assertFalse(writer.isAlive());
            assertTrue(tracker.isAlive());
        } finally {
            release.countDown();
            writer.join(1000);
            timer.shutdownNow();
        }
    }

    @Test
    void trackerIsRegisteredBeforeItsVerificationTimerStarts() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            RouteConfiguration route = new RouteConfiguration();
            route.initialise(new TcpClientConnectionConfiguration());
            IDataProcessor processor = (IDataProcessor) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{IDataProcessor.class}, (p, m, a) -> m.getName().equals("getTimerService") ? timer : null);
            Field data = RouteConfiguration.class.getDeclaredField("dataProcessor");
            data.setAccessible(true);
            data.set(route, processor);
            AsciiMessageDefinition ack = new AsciiMessageDefinition();
            ack.setId("ACK");
            StageConfiguration stage = new StageConfiguration();
            stage.setMessage(ack);
            stage.setResult(ActivityReportState.OK);
            VerificationConfiguration verification = new VerificationConfiguration();
            verification.setAcceptance(List.of(stage));
            verification.setTimeout(1);
            OutboundMessageMapping mapping = new OutboundMessageMapping();
            mapping.setMessageDefinition(ack);
            mapping.setVerification(verification);
            Method register = RouteConfiguration.class.getDeclaredMethod("registerToVerifier", Instant.class,
                    IActivityHandler.ActivityInvocation.class, OutboundMessageMapping.class, Pair.class);
            register.setAccessible(true);
            CommandTracker tracker = (CommandTracker) register.invoke(route, Instant.now(), null, mapping, Pair.of(new byte[]{1}, Map.of()));
            assertFalse(tracker.isAlive());
            Method complete = RouteConfiguration.class.getDeclaredMethod("finaliseVerificationInitialisation", OutboundMessageMapping.class, CommandTracker.class);
            complete.setAccessible(true);
            complete.invoke(route, mapping, tracker);
            assertTrue(tracker.isAlive());
        } finally {
            timer.shutdownNow();
        }
    }
}
