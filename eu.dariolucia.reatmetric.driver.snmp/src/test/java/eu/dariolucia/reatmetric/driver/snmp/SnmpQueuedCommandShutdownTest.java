package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Tests UNKNOWN execution reporting for unresolved SETs on disconnect and disposal. */
class SnmpQueuedCommandShutdownTest {
    /** A command blocked in release reporting becomes UNKNOWN if its session closes. */
    @Test
    void disconnectDuringReleaseReportsUnknownExecution() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), stopped = new CountDownLatch(1);
        List<ActivityProgress> reports = new CopyOnWriteArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("reportActivityProgress")) {
                        ActivityProgress report = (ActivityProgress) args[0];
                        reports.add(report);
                        if (report.getStatus() == ActivityReportState.PENDING) {
                            entered.countDown();
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                        }
                    }
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test"); device.setPath("TEST"); device.setConnectionString("udp:127.0.0.1/161");
        SetCommandConfiguration command = new SetCommandConfiguration(); command.setPath("TEST.SET");
        device.setSetCommandConfiguration(command);
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true); configuration.set(device, new SnmpDeviceConfiguration());
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void open() { updateConnectionStatus(TransportConnectionStatus.OPEN); }
            void stop() { doDisconnect(); }
        }
        Connector connector = new Connector(); connector.prepare();
        Thread stopper = null;
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            CountDownLatch closed = new CountDownLatch(1);
            connection.set(connector, new Snmp() { @Override public void close() { closed.countDown(); } });
            connector.open();
            connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            stopper = new Thread(() -> { connector.stop(); stopped.countDown(); });
            stopper.start();
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            assertEquals(ActivityReportState.UNKNOWN, reports.getLast().getStatus());
            assertEquals(ActivityOccurrenceState.EXECUTION, reports.getLast().getState());
        } finally {
            release.countDown();
            if (stopper != null) stopper.join(5000);
            connector.dispose();
        }
    }

    @Test
    void disconnectFinalizesQueuedCommands() throws Exception {
        verifyQueuedCommands(false, false);
    }

    @Test
    void disposalFinalizesQueuedCommands() throws Exception {
        verifyQueuedCommands(true, false);
    }

    @Test
    void retriesPendingCancellationAfterReportFailure() throws Exception {
        verifyQueuedCommands(true, true);
    }

    @Test
    void reportsFailureFromInFlightCallbackDuringDisposal() throws Exception {
        CountDownLatch reporting = new CountDownLatch(1), release = new CountDownLatch(1), stopped = new CountDownLatch(1);
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("purgeActivities")) fail("SNMP driver must not purge activities");
                    if (m.getName().equals("reportActivityProgress")) {
                        reporting.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                        throw new IllegalStateException("synthetic progress failure");
                    }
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
        }
        Connector connector = new Connector();
        connector.prepare();
        AtomicReference<Throwable> disposalFailure = new AtomicReference<>();
        Thread stopper = null;
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp());
            connector.open();
            connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test"));
            assertTrue(reporting.await(5, TimeUnit.SECONDS));
            stopper = new Thread(() -> {
                try { connector.dispose(); } catch (RuntimeException e) { disposalFailure.set(e); }
                finally { stopped.countDown(); }
            });
            stopper.start();
            assertFalse(stopped.await(200, TimeUnit.MILLISECONDS));
            release.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalStateException.class, disposalFailure.get());
        } finally {
            release.countDown();
            if (stopper != null) stopper.join(5000);
        }
    }

    private void verifyQueuedCommands(boolean dispose, boolean failFirstUnknown) throws Exception {
        List<ActivityProgress> reports = new CopyOnWriteArrayList<>();
        AtomicBoolean fail = new AtomicBoolean(failFirstUnknown);
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("purgeActivities")) fail("SNMP driver must not purge activities");
                    if (m.getName().equals("reportActivityProgress")) {
                        ActivityProgress report = (ActivityProgress) a[0];
                        if (report.getStatus() == ActivityReportState.UNKNOWN && fail.compareAndSet(true, false)) {
                            throw new IllegalStateException("synthetic report failure");
                        }
                        reports.add(report);
                    }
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
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1), exited = new CountDownLatch(1);
        AtomicInteger sends = new AtomicInteger();
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) {
                    sends.incrementAndGet();
                    return null;
                }
            });
            connector.open();
            Field workerField = SnmpTransportConnector.class.getDeclaredField("commandWorker");
            workerField.setAccessible(true);
            ThreadPoolExecutor worker = (ThreadPoolExecutor) workerField.get(connector);
            worker.execute(() -> {
                blocked.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                finally { exited.countDown(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            for (int id = 1; id <= 3; id++) {
                connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(id), 1, Instant.now(),
                        SystemEntityPath.fromString("TEST.SET"), "SET",
                        Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", id), Map.of(), "test", "test"));
            }
            if (failFirstUnknown) {
                assertThrows(IllegalStateException.class, connector::dispose);
                connector.dispose();
            } else if (dispose) connector.dispose(); else connector.stop();
            for (int id = 1; id <= 3; id++) {
                LongUniqueId occurrence = new LongUniqueId(id);
                assertEquals(1, reports.stream().filter(r -> occurrence.equals(r.getOccurrenceId())
                        && r.getStatus() == ActivityReportState.UNKNOWN && r.getState() == ActivityOccurrenceState.EXECUTION
                        && r.getNextState() == ActivityOccurrenceState.EXECUTION).count());
                assertEquals(0, reports.stream().filter(r -> occurrence.equals(r.getOccurrenceId())
                        && r.getStatus() == ActivityReportState.FATAL).count());
            }
            assertEquals(0, connector.commandDebugInfo().stream().filter(i -> i.getName().equals("Accepted SETs"))
                    .findFirst().orElseThrow().getMeasure());
            int reportCount = reports.size();
            if (dispose) connector.dispose(); else connector.stop();
            assertEquals(reportCount, reports.size());
            release.countDown();
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(0, sends.get());
            assertEquals(reportCount, reports.size());
        } finally {
            release.countDown();
            connector.dispose();
        }
    }
}
