package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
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
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ThreadPoolExecutor;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Verifies that a failed task does not terminate the device polling timer. */
class SnmpTimerIsolationTest {
    @Test
    void failedRequestConstructionDoesNotStopOtherGroups() throws Exception {
        verifyTimerSurvives(false);
    }

    @Test
    void failedActivityReportDoesNotStopOtherGroups() throws Exception {
        verifyTimerSurvives(true);
    }

    private void verifyTimerSurvives(boolean failActivity) throws Exception {
        CountDownLatch failed = new CountDownLatch(1), healthy = new CountDownLatch(1);
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, m, a) -> {
                    if (m.getName().equals("reportActivityProgress")) {
                        failed.countDown();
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
            connector.open();
            Field timerField = SnmpTransportConnector.class.getDeclaredField("deviceTimer");
            timerField.setAccessible(true);
            Timer timer = (Timer) timerField.get(connector);
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            if (failActivity) {
                connector.executeActivity(new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 1, Instant.now(),
                        SystemEntityPath.fromString("TEST.SET"), "SET", Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test"));
            } else {
                GroupConfiguration broken = new GroupConfiguration() {
                    @Override public PDU preparePollRequest() {
                        failed.countDown();
                        throw new IllegalStateException("synthetic request failure");
                    }
                };
                broken.setName("broken");
                timer.schedule((TimerTask) build.invoke(connector, broken), 0);
            }
            assertTrue(failed.await(5, TimeUnit.SECONDS));
            GroupConfiguration good = new GroupConfiguration() {
                @Override public PDU preparePollRequest() {
                    healthy.countDown();
                    return super.preparePollRequest();
                }
            };
            good.setName("good");
            timer.schedule((TimerTask) build.invoke(connector, good), 0);
            assertTrue(healthy.await(5, TimeUnit.SECONDS), "healthy poll should still run");
            Field workerField = SnmpTransportConnector.class.getDeclaredField("commandWorker");
            workerField.setAccessible(true);
            ((ThreadPoolExecutor) workerField.get(connector)).shutdown();
            assertThrows(ActivityHandlingException.class, () -> connector.executeActivity(
                    new IActivityHandler.ActivityInvocation(new LongUniqueId(2), 1, Instant.now(),
                            SystemEntityPath.fromString("TEST.SET"), "SET",
                            Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test")));
        } finally {
            if (failActivity) {
                assertThrows(IllegalStateException.class, connector::dispose);
            } else {
                connector.dispose();
            }
        }
    }
}
