package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.TransportMapping;
import org.snmp4j.transport.DefaultTcpTransportMapping;
import org.snmp4j.transport.DefaultUdpTransportMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** Checks transport selection without opening a socket or contacting an agent. */
class SnmpTransportSelectionTest {
    @Test
    void selectsMappingForConfiguredAddress() throws Exception {
        assertMapping("udp:127.0.0.1/161", DefaultUdpTransportMapping.class);
        assertMapping("tcp:127.0.0.1/161", DefaultTcpTransportMapping.class);
    }

    private void assertMapping(String address, Class<? extends TransportMapping<?>> expected) throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString(address);
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, null);
        connector.prepare();
        try {
            Method create = SnmpTransportConnector.class.getDeclaredMethod("createTransport");
            create.setAccessible(true);
            TransportMapping<?> mapping = (TransportMapping<?>) create.invoke(connector);
            try {
                assertInstanceOf(expected, mapping);
            } finally {
                mapping.close();
            }
        } finally {
            connector.dispose();
        }
    }
}
