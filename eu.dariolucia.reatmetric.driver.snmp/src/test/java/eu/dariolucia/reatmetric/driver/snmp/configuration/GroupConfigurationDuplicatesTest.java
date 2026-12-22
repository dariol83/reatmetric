package eu.dariolucia.reatmetric.driver.snmp.configuration;

import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.VariableBinding;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Checks duplicate mappings and replacement of the resolved mapping snapshot. */
class GroupConfigurationDuplicatesTest {
    @Test
    void rejectsCanonicalOidDuplicatesAndDuplicatePaths() {
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "One", OidEntryType.INTEGER),
                new OidEntry(".1.3.6.1.1", "Two", OidEntryType.INTEGER)));
        assertThrows(IllegalArgumentException.class, () -> group.initialise("TEST", model(false)));
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "One", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.2", "One", OidEntryType.INTEGER)));
        assertThrows(IllegalArgumentException.class, () -> group.initialise("TEST", model(false)));
    }

    @Test
    void rejectsDifferentPathsResolvedToSameId() {
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "One", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.2", "Two", OidEntryType.INTEGER)));
        assertThrows(IllegalArgumentException.class, () -> group.initialise("TEST", model(true)));
    }

    @Test
    void reinitialisationDropsOldResolvedOids() {
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "One", OidEntryType.INTEGER)));
        group.initialise("TEST", model(false));
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.2", "Two", OidEntryType.INTEGER)));
        group.initialise("TEST", model(false));
        PDU response = new PDU();
        response.setType(PDU.RESPONSE);
        response.setVariableBindings(List.of(new VariableBinding(new OID("1.3.6.1.1"), new Integer32(1)),
                new VariableBinding(new OID("1.3.6.1.2"), new Integer32(2))));
        SnmpDevice device = new SnmpDevice();
        device.setName("device");
        List<ParameterSample> samples = group.mapResponse(device, new ResponseEvent<>(this, null, null, response, null), Instant.now());
        assertEquals(List.of(2), samples.stream().map(ParameterSample::getId).toList());
    }

    @Test
    void failedReinitialisationKeepsPreviousSnapshot() {
        GroupConfiguration group = new GroupConfiguration();
        OidEntry old = new OidEntry("1.3.6.1.1", "One", OidEntryType.INTEGER);
        group.setOidEntryList(List.of(old));
        group.initialise("TEST", model(false));
        old.setType(OidEntryType.STRING);
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.2", "One", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.3", "Two", OidEntryType.INTEGER)));
        assertThrows(IllegalArgumentException.class, () -> group.initialise("TEST", model(true)));
        PDU response = new PDU();
        response.setType(PDU.RESPONSE);
        response.add(new VariableBinding(new OID("1.3.6.1.1"), new Integer32(7)));
        SnmpDevice device = new SnmpDevice();
        device.setName("device");
        List<ParameterSample> samples = group.mapResponse(device, new ResponseEvent<>(this, null, null, response, null), Instant.now());
        assertEquals(1, samples.size());
        assertEquals(7, samples.getFirst().getValue());
    }

    private IProcessingModel model(boolean sameId) {
        return (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getDescriptorOf")) return eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]);
                    if (method.getName().equals("getExternalIdOf")) {
                        String path = ((SystemEntityPath) args[0]).asString();
                        return sameId || path.endsWith("One") ? 1 : 2;
                    }
                    return null;
                });
    }
}
