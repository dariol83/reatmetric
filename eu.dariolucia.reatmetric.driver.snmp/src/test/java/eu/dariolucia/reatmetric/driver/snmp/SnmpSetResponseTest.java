package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises activity progress for a rejected SET using a controlled SNMP response. */
class SnmpSetResponseTest {
    @Test
    void rejectedSetIsTerminalFailure() throws Exception {
        List<ActivityProgress> reports = dispatch(PDU.notWritable);
        ActivityProgress last = reports.getLast();
        assertEquals(ActivityReportState.FATAL, last.getStatus());
        assertEquals(ActivityOccurrenceState.EXECUTION, last.getNextState());
        assertTrue(reports.stream().noneMatch(r -> r.getState() == ActivityOccurrenceState.EXECUTION && r.getStatus() == ActivityReportState.OK));
    }

    @Test
    void successfulSetEntersVerification() throws Exception {
        ActivityProgress last = dispatch(PDU.noError).getLast();
        assertEquals(ActivityReportState.OK, last.getStatus());
        assertEquals(ActivityOccurrenceState.VERIFICATION, last.getNextState());
    }

    private List<ActivityProgress> dispatch(int status) throws Exception {
        List<ActivityProgress> reports = new ArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (proxy, method, args) -> {
                    if (method.getName().equals("reportActivityProgress")) reports.add((ActivityProgress) args[0]);
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setConnectionString("udp:127.0.0.1/161");
        device.setPath("TEST");
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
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
                    response.setErrorStatus(status);
                    response.setErrorIndex(status == PDU.noError ? 0 : 1);
                    response.setVariableBindings(request.getVariableBindings());
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            });
            IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(
                    new LongUniqueId(1), 1, Instant.now(), SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test");
            Method dispatch = SnmpTransportConnector.class.getDeclaredMethod("dispatchActivity", IActivityHandler.ActivityInvocation.class, Snmp.class);
            dispatch.setAccessible(true);
            dispatch.invoke(connector, invocation, connection.get(connector));
            return reports;
        } finally {
            connector.dispose();
        }
    }
}
