package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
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
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies that failed GET responses are not mapped or injected as telemetry. */
class SnmpPollResponseTest {
    @Test
    void failedResponseIsNotInjectedAndFollowingSuccessIs() throws Exception {
        AtomicInteger injections = new AtomicInteger();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("injectParameters")) injections.incrementAndGet();
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        AtomicInteger mapped = new AtomicInteger();
        AtomicInteger invalid = new AtomicInteger();
        GroupConfiguration group = new GroupConfiguration() {
            @Override
            public MappingResult mapResponseWithStatus(SnmpDevice d, ResponseEvent<?> response, Instant time) {
                mapped.incrementAndGet();
                return new MappingResult(List.of(), invalid.get(), 0, 0);
            }
        };
        group.setName("group");
        AtomicInteger status = new AtomicInteger(PDU.genErr);
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, model);
        connector.prepare();
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override
                public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) {
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    response.setErrorStatus(status.get());
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            });
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            TimerTask poll = (TimerTask) build.invoke(connector, group);
            poll.run();
            assertEquals(0, mapped.get());
            assertEquals(0, injections.get());
            status.set(PDU.noError);
            poll.run();
            assertEquals(1, mapped.get());
            assertEquals(1, injections.get());
            assertEquals(AlarmState.NOMINAL, connector.getLastTransportStatus().getAlarmState());
            invalid.set(1);
            poll.run();
            assertEquals(2, injections.get());
            assertEquals(AlarmState.ALARM, connector.getLastTransportStatus().getAlarmState());
        } finally {
            connector.dispose();
        }
    }
}
