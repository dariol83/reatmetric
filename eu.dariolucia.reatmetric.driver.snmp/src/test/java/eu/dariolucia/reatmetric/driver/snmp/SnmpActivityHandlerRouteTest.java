package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SetCommandConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies command routes reflect SET capability even when both transports are open. */
class SnmpActivityHandlerRouteTest {
    @Test
    void readOnlyDeviceIsNotAnAvailableCommandRoute() throws Exception {
        SnmpDevice readOnly = device("read-only", false);
        SnmpDevice writable = device("writable", true);
        SnmpConfiguration configuration = new SnmpConfiguration();
        configuration.setSnmpDeviceList(List.of(readOnly, writable));
        SnmpTransportConnector readConnector = openConnector(readOnly);
        SnmpTransportConnector writeConnector = openConnector(writable);
        readConnector.prepare();
        writeConnector.prepare();
        try {
            SnmpActivityHandler handler = new SnmpActivityHandler(configuration,
                    Map.of("read-only", readConnector, "writable", writeConnector));
            assertEquals(List.of("writable"), handler.getSupportedRoutes());
            assertFalse(handler.getRouteAvailability("read-only"));
            assertTrue(handler.getRouteAvailability("writable"));
        } finally {
            readConnector.dispose();
            writeConnector.dispose();
        }
    }

    private SnmpDevice device(String name, boolean writable) throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName(name);
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        var field = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        field.setAccessible(true);
        field.set(device, new SnmpDeviceConfiguration());
        if (writable) {
            SetCommandConfiguration setter = new SetCommandConfiguration();
            setter.setPath("TEST.SET");
            device.setSetCommandConfiguration(setter);
        }
        return device;
    }

    private SnmpTransportConnector openConnector(SnmpDevice device) {
        return new SnmpTransportConnector("test", device, null, null) {
            @Override public TransportConnectionStatus getConnectionStatus() { return TransportConnectionStatus.OPEN; }
        };
    }
}
