package eu.dariolucia.reatmetric.driver.socket;

import eu.dariolucia.reatmetric.api.common.DebugInformation;
import eu.dariolucia.reatmetric.driver.socket.configuration.SocketConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ProtocolType;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Checks operational diagnostics expose route state and transport counters. */
class SocketMetricsTest {
    @Test
    void bitrateUsesSuccessfulTrafficAndCountersAreMonotonic() {
        CountingConnection connection = new CountingConnection();
        connection.setProtocol(ProtocolType.ASCII);
        connection.setRoute(new RouteConfiguration() {
            @Override public void onAsciiMessageReceived(String message, byte[] raw, long generation) { }
        });
        SocketConfiguration configuration = new SocketConfiguration();
        configuration.setName("metrics");
        configuration.setConnections(List.of(connection));
        SocketDriverConnector connector = new SocketDriverConnector(configuration);
        connector.prepare();
        try {
            connector.computeBitrate();
            connection.recordTraffic();
            var rate = connector.computeBitrate();
            assertTrue(rate.getFirst() > 0);
            assertTrue(rate.getSecond() > 0);
            assertEquals(2, connection.getReceivedBytes());
            assertEquals(3, connection.getTransmittedBytes());
            assertEquals(1, connection.getReceivedPdus());
            assertEquals(1, connection.getTransmittedPdus());
        } finally {
            connector.dispose();
        }
    }

    private static class CountingConnection extends TcpClientConnectionConfiguration {
        void recordTraffic() {
            setOpen(true);
            setActive(true);
            forwardToRoute(new byte[] {1, 2}, getSessionGeneration());
            recordTransmittedPdu(3);
        }
    }

    @Test
    void debugInfoIncludesTransportAndQueueMetrics() throws Exception {
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        connection.setName("link");
        RouteConfiguration route = new RouteConfiguration();
        route.setName("route");
        connection.setRoute(route);
        connection.recordDroppedPdu();
        SocketConfiguration configuration = new SocketConfiguration();
        configuration.setConnections(List.of(connection));
        SocketDriver driver = new SocketDriver();
        Field f = SocketDriver.class.getDeclaredField("configuration");
        f.setAccessible(true);
        f.set(driver, configuration);
        List<DebugInformation> info = driver.currentDebugInfo();
        assertTrue(info.stream().anyMatch(d -> d.getName().equals("dropped-pdus") && ((Number) d.getMeasure()).longValue() == 1));
        assertTrue(info.stream().anyMatch(d -> d.getName().equals("rx-bytes")));
        assertTrue(info.stream().anyMatch(d -> d.getName().equals("active-trackers")));
    }
}
