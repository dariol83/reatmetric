package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TimerTask;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that disconnect waits for an already active poll callback to drain. */
class SnmpPollShutdownTest {
    @Test
    void lateResponseAndIOExceptionCannotPublishAfterDisconnect() throws Exception {
        verifyLatePoll(false);
        verifyLatePoll(true);
    }

    @Test
    void disconnectWaitsForInFlightSetProgress() throws Exception {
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
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        CountDownLatch sent = new CountDownLatch(1), release = new CountDownLatch(1), stopped = new CountDownLatch(1);
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void stop() { doDisconnect(); }
        }
        Connector connector = new Connector();
        connector.prepare();
        Thread dispatchThread = null, stopThread = null;
        try {
            Snmp session = new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    sent.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("test timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    response.setVariableBindings(request.getVariableBindings());
                    return new ResponseEvent<>(this, null, request, response, null);
                }

                @Override public void close() { }
            };
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, session);
            IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(1),
                    1, Instant.now(), SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test");
            Method dispatch = SnmpTransportConnector.class.getDeclaredMethod("dispatchActivity", IActivityHandler.ActivityInvocation.class, Snmp.class);
            dispatch.setAccessible(true);
            dispatchThread = new Thread(() -> {
                try { dispatch.invoke(connector, invocation, session); }
                catch (ReflectiveOperationException e) { throw new AssertionError(e); }
            });
            dispatchThread.start();
            assertTrue(sent.await(5, TimeUnit.SECONDS));
            stopThread = new Thread(() -> { connector.stop(); stopped.countDown(); });
            stopThread.start();
            assertFalse(stopped.await(200, TimeUnit.MILLISECONDS));
            release.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            dispatchThread.join(5000);
            assertFalse(dispatchThread.isAlive());
            assertEquals(ActivityReportState.OK, reports.getLast().getStatus());
        } finally {
            release.countDown();
            if (dispatchThread != null) dispatchThread.join(5000);
            if (stopThread != null) stopThread.join(5000);
            connector.dispose();
        }
    }

    private void verifyLatePoll(boolean fail) throws Exception {
        AtomicInteger injections = new AtomicInteger();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("injectParameters")) injections.incrementAndGet();
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        CountDownLatch sent = new CountDownLatch(1), release = new CountDownLatch(1);
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void stop() { doDisconnect(); }
        }
        Connector connector = new Connector();
        connector.prepare();
        Thread pollThread = null;
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    sent.countDown();
                    try {
                        if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("test timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException(e);
                    }
                    if (fail) throw new IOException("session closed");
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    return new ResponseEvent<>(this, null, request, response, null);
                }

                @Override public void close() { }
            });
            GroupConfiguration group = new GroupConfiguration();
            group.setName("group");
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            pollThread = new Thread((TimerTask) build.invoke(connector, group));
            pollThread.start();
            assertTrue(sent.await(5, TimeUnit.SECONDS));
            connector.stop();
            connection.set(connector, new Snmp());
            release.countDown();
            pollThread.join(5000);
            assertFalse(pollThread.isAlive());
            assertEquals(0, injections.get());
            assertEquals(AlarmState.NOMINAL, connector.getLastTransportStatus().getAlarmState());
        } finally {
            release.countDown();
            if (pollThread != null) pollThread.join(5000);
            connector.dispose();
        }
    }

    @Test
    void disconnectDoesNotReturnWhileMappingIsActive() throws Exception {
        verifyMappingDrains(false);
    }

    @Test
    void disposalDoesNotReturnWhileMappingIsActive() throws Exception {
        verifyMappingDrains(true);
    }

    private void verifyMappingDrains(boolean dispose) throws Exception {
        AtomicInteger injections = new AtomicInteger();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("injectParameters")) injections.incrementAndGet();
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        CountDownLatch mapping = new CountDownLatch(1), release = new CountDownLatch(1), stopped = new CountDownLatch(1);
        GroupConfiguration group = new GroupConfiguration() {
            @Override public List<ParameterSample> mapResponse(SnmpDevice d, ResponseEvent<?> response, Instant time) {
                mapping.countDown();
                try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return List.of();
            }
        };
        group.setName("group");
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void stop() { doDisconnect(); }
        }
        Connector connector = new Connector();
        connector.prepare();
        Thread pollThread = null, stopThread = null;
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) {
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            });
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            TimerTask poll = (TimerTask) build.invoke(connector, group);
            pollThread = new Thread(poll);
            pollThread.start();
            assertTrue(mapping.await(5, TimeUnit.SECONDS));
            stopThread = new Thread(() -> {
                if (dispose) connector.dispose(); else connector.stop();
                stopped.countDown();
            });
            stopThread.start();
            assertFalse(stopped.await(200, TimeUnit.MILLISECONDS));
            release.countDown();
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            pollThread.join(5000);
            assertEquals(1, injections.get());
        } finally {
            release.countDown();
            if (pollThread != null) pollThread.join(5000);
            if (stopThread != null) stopThread.join(5000);
            connector.dispose();
        }
    }
}
