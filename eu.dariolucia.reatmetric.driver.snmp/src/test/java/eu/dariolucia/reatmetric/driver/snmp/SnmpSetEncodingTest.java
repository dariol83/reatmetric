package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that SET encoding never narrows or invents values. */
class SnmpSetEncodingTest {
    @Test
    void acceptsOnlyExactlyRepresentableInteger32Values() throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, null);
        connector.prepare();
        try {
            Method encode = SnmpTransportConnector.class.getDeclaredMethod("encodeSetRequest", IActivityHandler.ActivityInvocation.class);
            encode.setAccessible(true);
            for (Object value : new Object[]{Integer.MIN_VALUE, Integer.MAX_VALUE, "text"}) {
                assertNotNull(encode.invoke(connector, invocation(Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", value))));
            }
            assertNotNull(encode.invoke(connector, invocation(Map.of("OID", ".1.3.6.1.2.1.1.1.0", "Value", 1))));
            for (Object value : new Object[]{2147483648L, -2147483649L, 4294967297L, 1.75, Double.NaN, Double.POSITIVE_INFINITY}) {
                assertNull(encode.invoke(connector, invocation(Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", value))), value.toString());
            }
            assertNull(encode.invoke(connector, invocation(Map.of("OID", "1.3.6.1.2.1.1.1.0"))));
            assertNull(encode.invoke(connector, invocation(Map.of("OID", "invalid", "Value", 1))));
        } finally {
            connector.dispose();
        }
    }

    private IActivityHandler.ActivityInvocation invocation(Map<String, Object> arguments) {
        return new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                SystemEntityPath.fromString("TEST.SET"), "SET", arguments, Map.of(), "test", "test");
    }
}

