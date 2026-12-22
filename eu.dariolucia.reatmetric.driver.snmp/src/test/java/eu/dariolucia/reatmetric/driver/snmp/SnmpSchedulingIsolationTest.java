package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntryType;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SetCommandConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Integer32;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises independent polling and command scheduling with a blocked GET. */
class SnmpSchedulingIsolationTest {
    @Test
    void slowGroupDoesNotPreventAnotherGroupOrASet() throws Exception {
        verifySlowGroup(false);
    }

    @Test
    void slowProcessingDoesNotPreventAnotherGroupOrASet() throws Exception {
        verifySlowGroup(true);
    }

    private void verifySlowGroup(boolean blockMapping) throws Exception {
        CountDownLatch blocked = new CountDownLatch(1), release = new CountDownLatch(1);
        CountDownLatch secondPoll = new CountDownLatch(1), setSent = new CountDownLatch(2), duplicatePoll = new CountDownLatch(1);
        AtomicInteger firstRequests = new AtomicInteger();
        List<Integer> setOrder = new CopyOnWriteArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) ->
                        method.getName().equals("getExternalIdOf") ? 1 : method.getName().equals("getDescriptorOf") ? TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]) : null);
        GroupConfiguration first = group("first", 1, blockMapping ? () -> {
            blocked.countDown();
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        } : null), second = group("second", 2, null);
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(first, second));
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        SetCommandConfiguration command = new SetCommandConfiguration();
        command.setPath("TEST.SET");
        device.setSetCommandConfiguration(command);
        Field configurationField = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configurationField.setAccessible(true);
        configurationField.set(device, configuration);
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void open() { updateConnectionStatus(TransportConnectionStatus.OPEN); }
        }
        Connector connector = new Connector();
        connector.prepare();
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    if (request.getType() == PDU.SET) {
                        setOrder.add(request.get(0).getVariable().toInt());
                        setSent.countDown();
                    } else if (request.getRequestID().getValue() == 1) {
                        if (firstRequests.incrementAndGet() > 1) duplicatePoll.countDown();
                        if (!blockMapping) {
                            blocked.countDown();
                            try {
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("test timed out");
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                throw new IOException(e);
                            }
                        }
                    } else {
                        secondPoll.countDown();
                    }
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    response.setVariableBindings(request.getVariableBindings());
                    return new ResponseEvent<>(this, null, request, response, null);
                }
                @Override public void close() { }
            });
            connector.open();
            Field timerField = SnmpTransportConnector.class.getDeclaredField("deviceTimer");
            timerField.setAccessible(true);
            Timer timer = (Timer) timerField.get(connector);
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildScheduledPollingTask", GroupConfiguration.class);
            build.setAccessible(true);
            TimerTask firstTask = (TimerTask) build.invoke(connector, first);
            timer.schedule(firstTask, 0);
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            firstTask.run();
            firstTask.run();
            assertEquals(2L, connector.commandDebugInfo().stream()
                    .filter(i -> i.getElement().equals("test/first") && i.getName().equals("Coalesced polls"))
                    .findFirst().orElseThrow().getMeasure());
            assertTrue(((Long) connector.commandDebugInfo().stream()
                    .filter(i -> i.getElement().equals("test/first") && i.getName().equals("Last timer lateness"))
                    .findFirst().orElseThrow().getMeasure()) >= 0);
            assertFalse(duplicatePoll.await(200, TimeUnit.MILLISECONDS));
            timer.schedule((TimerTask) build.invoke(connector, second), 0);
            connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test"));
            connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(2), 1, Instant.now(),
                    SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 2), Map.of(), "test", "test"));
            assertTrue(secondPoll.await(1, TimeUnit.SECONDS), "second group should not wait for the slow GET");
            assertTrue(setSent.await(1, TimeUnit.SECONDS), "SET should not wait for the slow GET");
            assertEquals(List.of(1, 2), setOrder);
        } finally {
            release.countDown();
            connector.dispose();
        }
    }

    private GroupConfiguration group(String name, int id, Runnable beforeMapping) {
        GroupConfiguration group = new GroupConfiguration() {
            @Override public PDU preparePollRequest() {
                PDU request = super.preparePollRequest();
                request.setRequestID(new Integer32(id));
                return request;
            }
            @Override public MappingResult mapResponseWithStatus(SnmpDevice d, ResponseEvent<?> response, Instant time) {
                if (beforeMapping != null) beforeMapping.run();
                return new MappingResult(List.of(ParameterSample.of(id, time, time, null, id, d.getName(), null)), 0, 0, 0);
            }
        };
        group.setName(name);
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1." + id, name, OidEntryType.INTEGER)));
        return group;
    }
}
