package eu.dariolucia.reatmetric.driver.socket;

import eu.dariolucia.reatmetric.api.common.SystemStatus;
import eu.dariolucia.reatmetric.core.api.IServiceCoreContext;
import eu.dariolucia.reatmetric.driver.socket.configuration.SocketConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies disposal reports workers that do not stop instead of returning successfully. */
class DriverDisposalTest {
    @Test
    void disposalBarrierPreventsConnectionReopening() {
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        connection.beginDisposal();
        assertThrows(IllegalStateException.class, connection::openConnection);
        assertFalse(connection.isOpen());
    }

    @Test
    void blockedWorkerMustNotOutliveSuccessfulDispose() throws Exception {
        IServiceCoreContext context = (IServiceCoreContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IServiceCoreContext.class}, (p, m, a) -> null);
        Path config = Path.of(getClass().getClassLoader().getResource("ascii_double/ascii_double_driver.xml").toURI());
        SocketDriver driver = new SocketDriver();
        AtomicReference<SystemStatus> status = new AtomicReference<>();
        driver.initialise("disposal-test", config.toString(), context, null, (name, value) -> status.set(value));
        assertEquals(SystemStatus.NOMINAL, status.get());
        Field f = SocketDriver.class.getDeclaredField("configuration");
        f.setAccessible(true);
        RouteConfiguration route = ((SocketConfiguration) f.get(driver)).getConnections().get(0).getRoute();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        driver.execute(route, () -> {
            started.countDown();
            boolean done = false;
            while(!done) {
                try { release.await(); done = true; }
                catch (InterruptedException ignored) { /* Deliberately model non-cooperative work. */ }
            }
        });
        assertTrue(started.await(1, TimeUnit.SECONDS));
        try {
            assertThrows(IllegalStateException.class, driver::dispose);
        } finally {
            release.countDown();
        }
    }
}
