package eu.dariolucia.reatmetric.driver.snmp.configuration;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that configuration loaders leave caller-owned streams open. */
class SnmpConfigurationStreamTest {
    @Test
    void callerRetainsStreamOnSuccessfulAndFailedLoad() throws Exception {
        TrackingStream valid = new TrackingStream("<snmp-configuration xmlns=\"http://dariolucia.eu/reatmetric/driver/snmp\" name=\"test\"/>");
        SnmpConfiguration.load(valid);
        assertFalse(valid.closed);
        TrackingStream invalid = new TrackingStream("<invalid>");
        assertThrows(IOException.class, () -> SnmpConfiguration.load(invalid));
        assertFalse(invalid.closed);
        TrackingStream device = new TrackingStream("<snmp-device xmlns=\"http://dariolucia.eu/reatmetric/driver/snmp/device\"/>");
        SnmpDeviceConfiguration.load(device);
        assertFalse(device.closed);
        TrackingStream invalidDevice = new TrackingStream("<invalid>");
        assertThrows(IOException.class, () -> SnmpDeviceConfiguration.load(invalidDevice));
        assertFalse(invalidDevice.closed);
    }

    private static class TrackingStream extends ByteArrayInputStream {
        private boolean closed;
        TrackingStream(String text) { super(text.getBytes(StandardCharsets.UTF_8)); }
        @Override public void close() throws IOException { closed = true; super.close(); }
    }
}
