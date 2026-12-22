package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.common.DebugInformation;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.TransportMapping;
import org.snmp4j.TransportStateReference;
import org.snmp4j.smi.UdpAddress;
import org.snmp4j.transport.AbstractTransportMapping;
import org.snmp4j.transport.TransportAuditEvent;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies accounting of SNMP message bytes at the transport audit boundary. */
class SnmpTransportMetricsTest {
    @Test
    void countsAuditedSendAndReceiveMessages() throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        TestTransport transport = new TestTransport();
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, null) {
            @Override TransportMapping<?> createTransport() { return transport; }
        };
        connector.prepare();
        try {
            connector.connect();
            assertTrue(transport.emit(TransportAuditEvent.TransportOperation.SEND, 40));
            assertTrue(transport.emit(TransportAuditEvent.TransportOperation.RECEIVE, 60));
            assertTrue(transport.emit(TransportAuditEvent.TransportOperation.SEND, 40));
            assertEquals(80L, metric(connector, "SNMP message bytes sent"));
            assertEquals(60L, metric(connector, "SNMP message bytes received"));
            var rate = connector.computeBitrate();
            assertTrue(rate.getFirst() > 0);
            assertTrue(rate.getSecond() > 0);
            var idle = connector.computeBitrate();
            assertEquals(0L, idle.getFirst());
            assertEquals(0L, idle.getSecond());
        } finally {
            connector.dispose();
        }
    }

    private Object metric(SnmpTransportConnector connector, String name) {
        return connector.commandDebugInfo().stream().filter(i -> i.getName().equals(name))
                .map(DebugInformation::getMeasure).findFirst().orElseThrow();
    }

    private static class TestTransport extends AbstractTransportMapping<UdpAddress> {
        @Override public Class<? extends org.snmp4j.smi.Address> getSupportedAddressClass() { return UdpAddress.class; }
        @Override public UdpAddress getListenAddress() { return new UdpAddress("127.0.0.1/0"); }
        @Override public void sendMessage(UdpAddress address, byte[] message, TransportStateReference state, long timeout, int retries) { throw new UnsupportedOperationException(); }
        @Override public void listen() { setListening(true); }
        @Override public void close() { setListening(false); }
        private boolean listening;
        private void setListening(boolean value) { listening = value; }
        @Override public boolean isListening() { return listening; }
        boolean emit(TransportAuditEvent.TransportOperation op, int size) {
            return fireTransportAuditEvent(new TransportAuditEvent(this, op, null, null, new byte[size]));
        }
    }
}
