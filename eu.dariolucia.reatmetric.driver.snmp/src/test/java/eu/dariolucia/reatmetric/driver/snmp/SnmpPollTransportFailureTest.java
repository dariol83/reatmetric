package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.driver.snmp.configuration.*;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/** Poll transport loss closes the session and exposes ERROR for automatic reconnect. */
class SnmpPollTransportFailureTest {
    @Test void timeoutClosesSessionWithError() throws Exception { verify(true); }
    @Test void ioFailureClosesSessionWithError() throws Exception { verify(false); }

    private void verify(boolean timeout) throws Exception {
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "Value", OidEntryType.INTEGER)));
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(group));
        SnmpDevice device = new SnmpDevice();
        device.setName("test"); device.setPath("TEST"); device.setConnectionString("udp:127.0.0.1/161");
        Field deviceConfig = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        deviceConfig.setAccessible(true); deviceConfig.set(device, configuration);
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getExternalIdOf")) return 1;
                    if (method.getName().equals("getDescriptorOf")) return TestParameterDescriptors.forPath((SystemEntityPath) args[0]);
                    return null;
                });
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void open() { updateConnectionStatus(TransportConnectionStatus.OPEN); }
        }
        Connector connector = new Connector();
        connector.prepare();
        connector.setReconnect(true);
        AtomicBoolean closed = new AtomicBoolean();
        AtomicBoolean reconnectableError = new AtomicBoolean();
        connector.register(status -> {
            if (status.getStatus() == TransportConnectionStatus.ERROR && status.isAutoReconnect()) reconnectableError.set(true);
        });
        try {
            Snmp session = new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    if (timeout) return null;
                    throw new IOException("transport closed");
                }
                @Override public void close() { closed.set(true); }
            };
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true); connection.set(connector, session);
            connector.open();
            var build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            ((TimerTask) build.invoke(connector, group)).run();
            assertTrue(closed.get());
            assertNull(connection.get(connector));
            assertEquals(TransportConnectionStatus.ERROR, connector.getConnectionStatus());
            assertTrue(reconnectableError.get());
        } finally {
            connector.dispose();
        }
    }
}
