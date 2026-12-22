package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.DebugInformation;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException;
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
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises bounded SET admission, expiration and diagnostics while the command worker is blocked. */
class SnmpCommandAdmissionTest {
    @Test
    void expiryIsRecheckedBeforeTransmissionAfterSlowProgressCallback() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1), terminal = new CountDownLatch(1);
        AtomicInteger sends = new AtomicInteger();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("reportActivityProgress")) {
                        ActivityProgress progress = (ActivityProgress) args[0];
                        if (progress.getStatus() == ActivityReportState.PENDING && entered.getCount() != 0) {
                            entered.countDown();
                            assertTrue(release.await(5, TimeUnit.SECONDS));
                        }
                        if (progress.getStatus() == ActivityReportState.FATAL
                                && String.valueOf(progress.getResult()).contains("expired")) terminal.countDown();
                    }
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        SetCommandConfiguration command = new SetCommandConfiguration();
        command.setPath("TEST.SET");
        command.setMaxQueueAge(100);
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
        ScheduledExecutorService releaser = Executors.newSingleThreadScheduledExecutor();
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
            connector.executeActivity(invocation(1));
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            releaser.schedule(release::countDown, 300, TimeUnit.MILLISECONDS);
            assertTrue(terminal.await(5, TimeUnit.SECONDS));
            assertEquals(0, sends.get());
        } finally {
            release.countDown();
            releaser.shutdownNow();
            connector.dispose();
        }
    }

    @Test
    void rejectsCommandsAboveDefaultCapacity() throws Exception {
        try (Fixture fixture = new Fixture(128, 60000)) {
            for (int id = 1; id <= 128; id++) fixture.connector.executeActivity(invocation(id));
            assertThrows(ActivityHandlingException.class, () -> fixture.connector.executeActivity(invocation(129)));
            assertEquals(128, fixture.metric("Accepted SETs").intValue());
            assertEquals(128, fixture.metric("SET high water").intValue());
            assertEquals(1, fixture.metric("Rejected SETs").intValue());
        }
    }

    @Test
    void expiredCommandsAreFinalizedWhileWorkerIsBlocked() throws Exception {
        try (Fixture fixture = new Fixture(2, 100)) {
            fixture.connector.executeActivity(invocation(1));
            fixture.connector.executeActivity(invocation(2));
            assertThrows(ActivityHandlingException.class, () -> fixture.connector.executeActivity(invocation(3)));
            assertTrue(fixture.expired.await(5, TimeUnit.SECONDS));
            CountDownLatch deadlinesDrained = new CountDownLatch(1);
            fixture.deadlines.execute(deadlinesDrained::countDown);
            assertTrue(deadlinesDrained.await(5, TimeUnit.SECONDS));
            assertEquals(0, fixture.sends.get());
            assertEquals(2, fixture.metric("Expired SETs").intValue());
            assertEquals(0, fixture.metric("Accepted SETs").intValue());
            for (int id = 1; id <= 2; id++) {
                LongUniqueId occurrence = new LongUniqueId(id);
                assertEquals(1, fixture.reports.stream().filter(r -> occurrence.equals(r.getOccurrenceId())
                        && r.getStatus() == ActivityReportState.FATAL
                        && String.valueOf(r.getResult()).contains("expired")).count());
            }
            int reportCount = fixture.reports.size();
            CountDownLatch drained = new CountDownLatch(1);
            fixture.release.countDown();
            fixture.worker.execute(drained::countDown);
            assertTrue(drained.await(5, TimeUnit.SECONDS));
            assertEquals(0, fixture.sends.get());
            assertEquals(reportCount, fixture.reports.size());
        }
    }

    private static IActivityHandler.ActivityInvocation invocation(int id) {
        return new IActivityHandler.ActivityInvocation(new LongUniqueId(id), 1, Instant.now(),
                SystemEntityPath.fromString("TEST.SET"), "SET",
                Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", id), Map.of(), "test", "test");
    }

    private static final class Fixture implements AutoCloseable {
        private final CountDownLatch release = new CountDownLatch(1), expired = new CountDownLatch(2);
        private final List<ActivityProgress> reports = new CopyOnWriteArrayList<>();
        private final AtomicInteger sends = new AtomicInteger();
        private final SnmpTransportConnector connector;
        private final ThreadPoolExecutor worker;
        private final ScheduledThreadPoolExecutor deadlines;

        private Fixture(int limit, long age) throws Exception {
            IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                        if (method.getName().equals("reportActivityProgress")) {
                            ActivityProgress progress = (ActivityProgress) args[0];
                            reports.add(progress);
                            if (progress.getStatus() == ActivityReportState.FATAL && String.valueOf(progress.getResult()).contains("expired")) {
                                expired.countDown();
                            }
                        }
                        return null;
                    });
            SnmpDevice device = new SnmpDevice();
            device.setName("test");
            device.setPath("TEST");
            device.setConnectionString("udp:127.0.0.1/161");
            SetCommandConfiguration command = new SetCommandConfiguration();
            command.setPath("TEST.SET");
            command.setMaxPending(limit);
            command.setMaxQueueAge(age);
            device.setSetCommandConfiguration(command);
            Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
            configuration.setAccessible(true);
            configuration.set(device, new SnmpDeviceConfiguration());
            class Connector extends SnmpTransportConnector {
                Connector() { super("test", device, null, model); }
                void open() { updateConnectionStatus(TransportConnectionStatus.OPEN); }
            }
            Connector prepared = new Connector();
            connector = prepared;
            connector.prepare();
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) {
                    sends.incrementAndGet();
                    return null;
                }
            });
            prepared.open();
            Field workerField = SnmpTransportConnector.class.getDeclaredField("commandWorker");
            workerField.setAccessible(true);
            worker = (ThreadPoolExecutor) workerField.get(connector);
            Field deadlineField = SnmpTransportConnector.class.getDeclaredField("commandDeadlines");
            deadlineField.setAccessible(true);
            deadlines = (ScheduledThreadPoolExecutor) deadlineField.get(connector);
            CountDownLatch blocked = new CountDownLatch(1);
            worker.execute(() -> {
                blocked.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
        }

        private Number metric(String name) {
            return (Number) connector.commandDebugInfo().stream().filter(d -> d.getName().equals(name))
                    .map(DebugInformation::getMeasure).findFirst().orElseThrow();
        }

        @Override public void close() {
            try { connector.dispose(); } finally { release.countDown(); }
        }
    }
}
