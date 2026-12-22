package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntryType;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.ReportAlarmMode;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Address;
import org.snmp4j.smi.Integer32;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Verifies that device health reflects every required polling group. */
class SnmpGroupHealthTest {
    @Test
    void successfulGroupDoesNotHideAnUnpolledOrFailedGroup() throws Exception {
        verifyLatestGroupStates(ReportAlarmMode.PER_GROUP);
    }

    /** Cycle mode reports failures immediately and considers all latest group results on every poll. */
    @Test
    void pollingCycleEvaluatesLatestStatesOnEveryGroupResult() throws Exception {
        verifyLatestGroupStates(ReportAlarmMode.PER_POLLING_CYCLE);
    }

    private void verifyLatestGroupStates(ReportAlarmMode mode) throws Exception {
        AtomicBoolean firstHealthy = new AtomicBoolean(false);
        AtomicBoolean secondPartial = new AtomicBoolean(false);
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getDescriptorOf")) return eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]);
                    if (method.getName().equals("getExternalIdOf")) return 1;
                    return null;
                });
        GroupConfiguration first = group("first", 1, new AtomicBoolean(false));
        GroupConfiguration second = group("second", 2, secondPartial);
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(first, second));
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setReportAlarm(mode);
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        Field configurationField = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        configurationField.setAccessible(true);
        configurationField.set(device, configuration);
        class Connector extends SnmpTransportConnector {
            Connector() { super("test", device, null, model); }
            void stop() { doDisconnect(); }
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
                    if (request.getRequestID().getValue() == 1 && !firstHealthy.get()) response.setErrorStatus(PDU.genErr);
                    return new ResponseEvent<>(this, null, request, response, null);
                }
            });
            Method build = SnmpTransportConnector.class.getDeclaredMethod("buildTimerTask", GroupConfiguration.class);
            build.setAccessible(true);
            TimerTask firstPoll = (TimerTask) build.invoke(connector, first);
            TimerTask secondPoll = (TimerTask) build.invoke(connector, second);
            secondPoll.run();
            assertEquals(1L, connector.commandDebugInfo().stream()
                    .filter(info -> info.getElement().equals("test/second") && info.getName().equals("Poll attempts"))
                    .findFirst().orElseThrow().getMeasure());
            assertEquals(AlarmState.NOT_CHECKED, connector.getLastTransportStatus().getAlarmState());
            firstPoll.run();
            assertEquals(AlarmState.ALARM, connector.getLastTransportStatus().getAlarmState());
            secondPoll.run();
            assertEquals(AlarmState.ALARM, connector.getLastTransportStatus().getAlarmState());
            firstHealthy.set(true);
            firstPoll.run();
            assertEquals(AlarmState.NOMINAL, connector.getLastTransportStatus().getAlarmState());
            secondPartial.set(true);
            secondPoll.run();
            assertEquals(AlarmState.ALARM, connector.getLastTransportStatus().getAlarmState());
            firstPoll.run();
            assertEquals(AlarmState.ALARM, connector.getLastTransportStatus().getAlarmState());
            secondPartial.set(false);
            secondPoll.run();
            assertEquals(AlarmState.NOMINAL, connector.getLastTransportStatus().getAlarmState());
            assertEquals(3L, metric(connector, "first", "Poll attempts"));
            assertEquals(2L, metric(connector, "first", "Successful polls"));
            assertEquals(1L, metric(connector, "first", "Failed polls"));
            assertEquals(3L, metric(connector, "first", "GET requests"));
            assertEquals(0L, metric(connector, "first", "GET timeouts"));
            assertEquals(0L, metric(connector, "first", "GET transport failures"));
            org.junit.jupiter.api.Assertions.assertNotNull(metric(connector, "first", "Last valid sample time"));
            assertEquals(4L, metric(connector, "second", "Poll attempts"));
            assertEquals(3L, metric(connector, "second", "Successful polls"));
            assertEquals(1L, metric(connector, "second", "Partial polls"));
            connector.stop();
            assertEquals(AlarmState.NOT_APPLICABLE, connector.getLastTransportStatus().getAlarmState());
        } finally {
            connector.dispose();
        }
    }

    private Object metric(SnmpTransportConnector connector, String group, String name) {
        return connector.commandDebugInfo().stream().filter(info -> info.getElement().equals("test/" + group)
                && info.getName().equals(name)).findFirst().orElseThrow().getMeasure();
    }

    private GroupConfiguration group(String name, int id, AtomicBoolean partial) {
        GroupConfiguration group = new GroupConfiguration() {
            @Override public PDU preparePollRequest() {
                PDU request = super.preparePollRequest();
                request.setRequestID(new Integer32(id));
                return request;
            }
            @Override public MappingResult mapResponseWithStatus(SnmpDevice d, ResponseEvent<?> response, Instant time) {
                List<ParameterSample> samples = partial.get() ? List.of()
                        : List.of(ParameterSample.of(id, time, time, null, id, d.getName(), null));
                return new MappingResult(samples, 0, 0, 0);
            }
        };
        group.setName(name);
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1." + id, name, OidEntryType.INTEGER)));
        return group;
    }
}
