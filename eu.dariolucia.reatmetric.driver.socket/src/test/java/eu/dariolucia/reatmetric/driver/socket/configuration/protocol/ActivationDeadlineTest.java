package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.lang.reflect.*;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

/** Checks on-demand activation uses the configured deadline and respects cancellation. */
class ActivationDeadlineTest {
    @Test
    void failedActivationStopsDispatchAndUsesConnectionTimeout() throws Exception {
        TestConnection connection = new TestConnection();
        connection.setInit(InitType.ON_DEMAND);
        connection.setTimeout(4200);
        RouteConfiguration route = new RouteConfiguration();
        route.initialise(connection);
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        CommandTracker tracker = new CommandTracker(Instant.now(), null, mapping, Pair.of(new byte[]{1}, Map.of()), "route");
        Method acquire = RouteConfiguration.class.getDeclaredMethod("acquireConnectionUsage", CommandTracker.class);
        acquire.setAccessible(true);
        InvocationTargetException failure = assertThrows(InvocationTargetException.class, () -> acquire.invoke(route, tracker));
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals(4200, connection.waited);
    }

    @Test
    void interruptStopsActivationWaitAndPreservesStatus() throws Exception {
        TestConnection connection = new TestConnection();
        connection.beginWait();
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        Thread thread = Thread.ofPlatform().daemon().start(() -> {
            started.countDown();
            assertFalse(connection.waitForRealActivation());
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        assertTrue(started.await(1, TimeUnit.SECONDS));
        thread.interrupt();
        thread.join(1000);
        assertFalse(thread.isAlive());
        assertTrue(interrupted.get());
    }

    private static class TestConnection extends TcpClientConnectionConfiguration {
        int waited;
        void beginWait() { setOpen(true); }
        boolean waitForRealActivation() { return super.waitForActive(5000); }
        @Override public synchronized void openConnection() { }
        @Override public boolean waitForActive(int timeout) { waited = timeout; return false; }
    }
}
