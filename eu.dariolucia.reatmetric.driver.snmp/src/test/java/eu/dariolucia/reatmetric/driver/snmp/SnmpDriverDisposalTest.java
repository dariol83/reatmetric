package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.core.api.exceptions.DriverException;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Verifies that driver shutdown owns all prepared SNMP connectors. */
class SnmpDriverDisposalTest {
    @Test
    @SuppressWarnings("unchecked")
    void retainsFailedConnectorForDisposalRetry() throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        AtomicInteger attempts = new AtomicInteger();
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, null) {
            @Override
            protected void doDispose() {
                if (attempts.getAndIncrement() == 0) throw new IllegalStateException("synthetic failure");
                super.doDispose();
            }
        };
        connector.prepare();
        SnmpDriver driver = new SnmpDriver();
        Field connectors = SnmpDriver.class.getDeclaredField("transportConnectorMap");
        connectors.setAccessible(true);
        ((Map<String, SnmpTransportConnector>) connectors.get(driver)).put("test", connector);
        try {
            assertThrows(DriverException.class, driver::dispose);
            assertEquals(1, driver.getTransportConnectors().size());
            driver.dispose();
            assertEquals(0, driver.getTransportConnectors().size());
            assertEquals(2, attempts.get());
        } finally {
            if (attempts.get() < 2) connector.dispose();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void disposesEveryConnectorOnce() throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        AtomicInteger disposed = new AtomicInteger();
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, null) {
            @Override
            protected synchronized void doDispose() {
                disposed.incrementAndGet();
                super.doDispose();
            }
        };
        connector.prepare();
        SnmpDriver driver = new SnmpDriver();
        Field connectors = SnmpDriver.class.getDeclaredField("transportConnectorMap");
        connectors.setAccessible(true);
        ((Map<String, SnmpTransportConnector>) connectors.get(driver)).put("test", connector);
        try {
            driver.dispose();
            driver.dispose();
            assertEquals(1, disposed.get());
            assertEquals(0, driver.getTransportConnectors().size());
        } finally {
            if (disposed.get() == 0) connector.dispose();
        }
    }
}
