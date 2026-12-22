package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SetCommandConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Ensures commands admitted on an old session cannot run on its replacement. */
class SnmpSessionCommandTest {
    /** A session invalidated immediately before dispatch produces an UNKNOWN execution report. */
    @Test
    void invalidatedSessionAtDispatchReportsUnknown() throws Exception {
        List<ActivityProgress> reports = new CopyOnWriteArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("reportActivityProgress")) reports.add((ActivityProgress) args[0]);
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test"); device.setPath("TEST"); device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true); configuration.set(device, new SnmpDeviceConfiguration());
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, model);
        connector.prepare();
        try (Snmp oldSession = new Snmp()) {
            var dispatch = SnmpTransportConnector.class.getDeclaredMethod("dispatchActivity", IActivityHandler.ActivityInvocation.class, Snmp.class);
            dispatch.setAccessible(true);
            var invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET", Map.of(), Map.of(), "test", "test");
            dispatch.invoke(connector, invocation, oldSession);
            assertEquals(1, reports.size());
            assertEquals(ActivityReportState.UNKNOWN, reports.getFirst().getStatus());
            assertEquals(eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState.EXECUTION, reports.getFirst().getState());
        } finally {
            connector.dispose();
        }
    }

    @Test
    void queuedCommandDoesNotUseReplacementSession() throws Exception {
        List<ActivityProgress> reports = new CopyOnWriteArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("reportActivityProgress")) reports.add((ActivityProgress) a[0]);
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        SetCommandConfiguration command = new SetCommandConfiguration();
        command.setPath("TEST.SET");
        device.setSetCommandConfiguration(command);
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void open() { updateConnectionStatus(TransportConnectionStatus.OPEN); }
            void stop() { doDisconnect(); }
        }
        Connector connector = new Connector();
        connector.prepare();
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1), drained = new CountDownLatch(1);
        AtomicInteger sends = new AtomicInteger();
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp());
            connector.open();
            Field workerField = SnmpTransportConnector.class.getDeclaredField("commandWorker");
            workerField.setAccessible(true);
            ThreadPoolExecutor worker = (ThreadPoolExecutor) workerField.get(connector);
            worker.execute(() -> {
                blocked.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET", Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test"));
            connector.stop();
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) {
                    sends.incrementAndGet();
                    return null;
                }
            });
            connector.open();
            worker.execute(drained::countDown);
            release.countDown();
            assertTrue(drained.await(5, TimeUnit.SECONDS));
            assertEquals(0, sends.get());
            assertEquals(ActivityReportState.UNKNOWN, reports.getLast().getStatus());
        } finally {
            release.countDown();
            connector.dispose();
        }
    }
}
