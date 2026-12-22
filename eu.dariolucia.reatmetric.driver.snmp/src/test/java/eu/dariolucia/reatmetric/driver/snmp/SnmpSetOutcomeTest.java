package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpConfiguration;
import jakarta.xml.bind.JAXBContext;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies SET-specific retry policy and uncertain outcome reporting. */
class SnmpSetOutcomeTest {
    /** Alarm reporting mode is optional and supports the two documented XML values. */
    @Test
    void alarmReportingModeHasDefaultAndXmlOverride() throws Exception {
        String xml = """
                <snmp-configuration xmlns="http://dariolucia.eu/reatmetric/driver/snmp" name="test">
                  <device xmlns="" name="default"/>
                  <device xmlns="" name="cycle" report-alarm="PER-POLLING-CYCLE"/>
                </snmp-configuration>
                """;
        SnmpConfiguration config = (SnmpConfiguration) JAXBContext.newInstance(SnmpConfiguration.class)
                .createUnmarshaller().unmarshal(new StringReader(xml));
        var getter = SnmpDevice.class.getMethod("getReportAlarm");
        assertEquals("PER_GROUP", getter.invoke(config.getSnmpDeviceList().getFirst()).toString());
        assertEquals("PER_POLLING_CYCLE", getter.invoke(config.getSnmpDeviceList().getLast()).toString());
    }
    /** A timeout result is timestamped when the send returns, not when dispatch began. */
    @Test
    void resultTimestampReflectsSendCompletion() throws Exception {
        Result result = dispatch(0, false);
        assertFalse(result.last().getGenerationTime().isBefore(result.sendCompletion()));
    }
    @Test
    void writeRetrySettingsAreOptionalXmlAttributes() throws Exception {
        String xml = """
                <snmp-configuration xmlns="http://dariolucia.eu/reatmetric/driver/snmp" name="test">
                  <device xmlns="" name="default" timeout="5000" connection-string="udp:127.0.0.1/161" path="TEST">
                    <configuration>unused</configuration>
                    <set-command path="TEST.SET"/>
                  </device>
                  <device xmlns="" name="custom" timeout="5000" set-timeout="1234" set-retries="2" connection-string="udp:127.0.0.1/161" path="TEST">
                    <configuration>unused</configuration>
                    <set-command path="TEST.SET" max-pending="2" max-queue-age="100"/>
                  </device>
                </snmp-configuration>
                """;
        SnmpConfiguration config = (SnmpConfiguration) JAXBContext.newInstance(SnmpConfiguration.class)
                .createUnmarshaller().unmarshal(new StringReader(xml));
        assertEquals(0, config.getSnmpDeviceList().getFirst().getSetRetries());
        assertEquals(5000, config.getSnmpDeviceList().getFirst().getSetTimeout());
        assertEquals(2, config.getSnmpDeviceList().getLast().getSetRetries());
        assertEquals(1234, config.getSnmpDeviceList().getLast().getSetTimeout());
        assertEquals(128, config.getSnmpDeviceList().getFirst().getSetCommandConfiguration().getMaxPending());
        assertEquals(60000, config.getSnmpDeviceList().getFirst().getSetCommandConfiguration().getMaxQueueAge());
        assertEquals(2, config.getSnmpDeviceList().getLast().getSetCommandConfiguration().getMaxPending());
        assertEquals(100, config.getSnmpDeviceList().getLast().getSetCommandConfiguration().getMaxQueueAge());
    }

    @Test
    void timeoutDoesNotInheritGetRetriesAndReportsUncertainOutcome() throws Exception {
        Result result = dispatch(0, false);
        assertEquals(0, result.retries());
        assertEquals(3, result.readRetries());
        assertEquals(1, result.sends());
        assertEquals(ActivityReportState.FATAL, result.last().getStatus());
        assertTrue(String.valueOf(result.last().getResult()).contains("UNKNOWN"));
        assertEquals(1L, result.setRequests());
    }

    @Test
    void explicitWritePolicyUsesConfiguredRetriesAndTimeout() throws Exception {
        Result result = dispatch(0, false, 2, 1234, false);
        assertEquals(2, result.retries());
        assertEquals(1234, result.timeout());
        assertEquals(3, result.readRetries());
    }

    @Test
    void invalidRequestIsReportedAsNotSent() throws Exception {
        Result result = dispatch(0, false, 0, 2000, true);
        assertEquals(0, result.sends());
        assertTrue(String.valueOf(result.last().getResult()).contains("NOT_SENT"));
    }

    @Test
    void explicitRejectionAndTransportFailureHaveDifferentResults() throws Exception {
        Result rejection = dispatch(PDU.notWritable, false);
        Result failure = dispatch(0, true);
        assertTrue(String.valueOf(rejection.last().getResult()).contains("REJECTED"));
        assertTrue(String.valueOf(failure.last().getResult()).contains("UNKNOWN"));
        assertTrue(String.valueOf(dispatch(PDU.commitFailed, false).last().getResult()).contains("UNKNOWN"));
        assertTrue(String.valueOf(dispatch(PDU.undoFailed, false).last().getResult()).contains("UNKNOWN"));
    }

    private Result dispatch(int status, boolean ioFailure) throws Exception {
        return dispatch(status, ioFailure, 0, 2000, false);
    }

    private Result dispatch(int status, boolean ioFailure, int setRetries, int setTimeout, boolean invalid) throws Exception {
        List<ActivityProgress> reports = new ArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("reportActivityProgress")) reports.add((ActivityProgress) args[0]);
                    return null;
                });
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        device.setRetries(3);
        device.setSetRetries(setRetries);
        device.setSetTimeout(setTimeout);
        Field configuration = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configuration.setAccessible(true);
        configuration.set(device, new SnmpDeviceConfiguration());
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, model);
        connector.prepare();
        AtomicInteger retries = new AtomicInteger(-1), sends = new AtomicInteger();
        AtomicLong timeout = new AtomicLong(-1);
        AtomicReference<Instant> sendCompletion = new AtomicReference<>();
        try {
            Snmp session = new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    sends.incrementAndGet();
                    retries.set(target.getRetries());
                    timeout.set(target.getTimeout());
                    sendCompletion.set(Instant.now());
                    if (ioFailure) throw new IOException("synthetic loss");
                    if (status == 0) return null;
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    response.setErrorStatus(status);
                    response.setErrorIndex(1);
                    response.setVariableBindings(request.getVariableBindings());
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            };
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, session);
            Field readTarget = SnmpTransportConnector.class.getDeclaredField("target");
            readTarget.setAccessible(true);
            int readRetries = ((Target<?>) readTarget.get(connector)).getRetries();
            IActivityHandler.ActivityInvocation invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(1),
                    1, Instant.now(), SystemEntityPath.fromString("TEST.SET"), "SET",
                    Map.of("OID", invalid ? "invalid" : "1.3.6.1.2.1.1.1.0", "Value", 1), Map.of(), "test", "test");
            Method dispatch = SnmpTransportConnector.class.getDeclaredMethod("dispatchActivity", IActivityHandler.ActivityInvocation.class, Snmp.class);
            dispatch.setAccessible(true);
            dispatch.invoke(connector, invocation, session);
            long requests = connector.commandDebugInfo().stream().filter(i -> i.getName().equals("SET requests"))
                    .map(i -> (Long) i.getMeasure()).findFirst().orElseThrow();
            return new Result(retries.get(), timeout.get(), readRetries, sends.get(), reports.getLast(), sendCompletion.get(), requests);
        } finally {
            connector.dispose();
        }
    }

    private record Result(int retries, long timeout, int readRetries, int sends, ActivityProgress last, Instant sendCompletion, long setRequests) { }
}
