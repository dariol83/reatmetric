package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.core.api.IRawDataBroker;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntryType;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpVersionEnum;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.VariableBinding;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises bounded GET batches, tooBig subdivision and SNMPv1 error isolation. */
class SnmpPollingBatchTest {
    @Test
    void batchLimitsCanBeConfiguredInDeviceXml() throws Exception {
        String xml = """
                <snmp-device xmlns="http://dariolucia.eu/reatmetric/driver/snmp/device">
                  <group xmlns="" name="default"/>
                  <group xmlns="" name="custom" max-bindings="3" max-pdu-bytes="80"/>
                </snmp-device>
                """;
        SnmpDeviceConfiguration configuration = SnmpDeviceConfiguration.load(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals(32, configuration.getGroupConfigurationList().getFirst().getMaxBindings());
        assertEquals(1400, configuration.getGroupConfigurationList().getFirst().getMaxPduBytes());
        assertEquals(3, configuration.getGroupConfigurationList().getLast().getMaxBindings());
        assertEquals(80, configuration.getGroupConfigurationList().getLast().getMaxPduBytes());
    }

    @Test
    void largeGroupUsesBoundedRequestsAndPublishesEveryValueOnce() throws Exception {
        Result result = poll(70, 0, false);
        assertEquals(70, result.samples().size());
        assertEquals(70, result.samples().stream().map(ParameterSample::getId).distinct().count());
        assertTrue(result.sizes().stream().allMatch(size -> size <= 32));
        assertTrue(result.encodedLengths().stream().allMatch(size -> size <= 1400));
        assertEquals(AlarmState.NOMINAL, result.alarm());
    }

    @Test
    void tooBigIsSubdividedWithBoundedAttempts() throws Exception {
        Result result = poll(5, 2, false);
        assertEquals(5, result.samples().size());
        assertTrue(result.sizes().size() <= 9);
        assertEquals(AlarmState.NOMINAL, result.alarm());
    }

    @Test
    void v1NoSuchNameRetainsOtherBindingsAndSignalsPartial() throws Exception {
        Result result = poll(3, 0, true);
        assertEquals(List.of(1, 3), result.samples().stream().map(ParameterSample::getId).toList());
        assertEquals(List.of(3, 2), result.sizes());
        assertEquals(AlarmState.ALARM, result.alarm());
    }

    @Test
    void learnedBatchLimitAndV1ReprobeApplyOnSubsequentPolls() throws Exception {
        Result adaptive = poll(5, 2, false, 2, false, 1400);
        assertEquals(List.of(5, 2, 3, 1, 2, 2, 2, 1), adaptive.sizes());
        assertEquals(10, adaptive.samples().size());
        Result v1 = poll(3, 0, true, 2, false, 1400);
        assertEquals(List.of(3, 2, 3, 2), v1.sizes());
        assertEquals(List.of(1, 3, 1, 3), v1.samples().stream().map(ParameterSample::getId).toList());
    }

    @Test
    void encodedSizeLimitAndRawResponsesApplyToEachPhysicalPdu() throws Exception {
        Result bounded = poll(10, 0, false, 1, false, 60);
        assertEquals(10, bounded.samples().size());
        assertTrue(bounded.sizes().size() > 1);
        assertTrue(bounded.encodedLengths().stream().allMatch(size -> size <= 60));
        Result raw = poll(5, 2, false, 1, true, 1400);
        assertEquals(raw.sizes().size(), raw.rawData().size());
        assertEquals(2, raw.rawData().stream().filter(r -> ((PDU) r.getData()).getErrorStatus() == PDU.tooBig).count());
    }

    @Test
    void failureOfOneBatchKeepsSuccessfulBatchesAndMarksPartial() throws Exception {
        Result result = poll(70, 0, false, 1, false, 1400, 2);
        assertEquals(38, result.samples().size());
        assertEquals(38, result.samples().stream().map(ParameterSample::getId).distinct().count());
        assertEquals(AlarmState.ALARM, result.alarm());
        assertEquals(0L, result.transportFailures());
    }

    private Result poll(int count, int maxAccepted, boolean v1Error) throws Exception {
        return poll(count, maxAccepted, v1Error, 1, false, 1400);
    }

    private Result poll(int count, int maxAccepted, boolean v1Error, int repetitions, boolean archive, int maxPduBytes) throws Exception {
        return poll(count, maxAccepted, v1Error, repetitions, archive, maxPduBytes, -1);
    }

    private Result poll(int count, int maxAccepted, boolean v1Error, int repetitions, boolean archive, int maxPduBytes,
                        int failAtRequest) throws Exception {
        List<ParameterSample> samples = new ArrayList<>();
        List<RawData> rawData = new ArrayList<>();
        List<Integer> sizes = new ArrayList<>(), lengths = new ArrayList<>();
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getDescriptorOf")) return eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]);
                    if (method.getName().equals("getExternalIdOf")) {
                        String last = ((SystemEntityPath) args[0]).getLastPathElement();
                        return Integer.parseInt(last.substring(1));
                    }
                    if (method.getName().equals("injectParameters")) {
                        @SuppressWarnings("unchecked") List<ParameterSample> injected = (List<ParameterSample>) args[0];
                        samples.addAll(injected);
                    }
                    return null;
                });
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setDistributePdu(archive);
        group.setMaxPduBytes(maxPduBytes);
        for (int id = 1; id <= count; id++) {
            group.getOidEntryList().add(new OidEntry("1.3.6.1.4.1.9000." + id, "P" + id, OidEntryType.INTEGER));
        }
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(group));
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        if (v1Error) device.setVersion(SnmpVersionEnum.V1);
        Field configurationField = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configurationField.setAccessible(true);
        configurationField.set(device, configuration);
        AtomicInteger rawId = new AtomicInteger();
        IRawDataBroker broker = (IRawDataBroker) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IRawDataBroker.class}, (p, method, args) -> {
                    if (method.getName().equals("nextRawDataId")) return new LongUniqueId(rawId.incrementAndGet());
                    if (method.getName().equals("distribute")) {
                        @SuppressWarnings("unchecked") List<RawData> items = (List<RawData>) args[0];
                        rawData.addAll(items);
                    }
                    return null;
                });
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, broker, model);
        connector.prepare();
        try {
            Field connection = SnmpTransportConnector.class.getDeclaredField("connection");
            connection.setAccessible(true);
            connection.set(connector, new Snmp() {
                @Override public <A extends Address> ResponseEvent<A> send(PDU request, Target<A> target) throws IOException {
                    sizes.add(request.size());
                    lengths.add(request.getBERLength());
                    PDU response = new PDU();
                    response.setType(PDU.RESPONSE);
                    if (sizes.size() == failAtRequest) {
                        response.setErrorStatus(PDU.genErr);
                    } else if (maxAccepted > 0 && request.size() > maxAccepted) {
                        response.setErrorStatus(PDU.tooBig);
                    } else if (v1Error && request.getVariableBindings().stream().anyMatch(v -> v.getOid().last() == 2)) {
                        response.setErrorStatus(PDU.noSuchName);
                        for (int i = 0; i < request.size(); i++) {
                            if (request.get(i).getOid().last() == 2) response.setErrorIndex(i + 1);
                        }
                    } else {
                        for (VariableBinding binding : request.getVariableBindings()) {
                            response.add(new VariableBinding(binding.getOid(), new Integer32(binding.getOid().last())));
                        }
                    }
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            });
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            TimerTask poll = (TimerTask) build.invoke(connector, group);
            for (int i = 0; i < repetitions; i++) poll.run();
            return new Result(List.copyOf(samples), List.copyOf(sizes), List.copyOf(lengths), List.copyOf(rawData),
                    connector.getLastTransportStatus().getAlarmState(), (Long) connector.commandDebugInfo().stream()
                    .filter(i -> i.getName().equals("GET transport failures")).findFirst().orElseThrow().getMeasure());
        } finally {
            connector.dispose();
        }
    }

    private record Result(List<ParameterSample> samples, List<Integer> sizes, List<Integer> encodedLengths,
                          List<RawData> rawData, AlarmState alarm, long transportFailures) { }
}
