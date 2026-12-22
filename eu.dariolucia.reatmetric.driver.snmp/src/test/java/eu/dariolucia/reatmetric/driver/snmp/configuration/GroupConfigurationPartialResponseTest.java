package eu.dariolucia.reatmetric.driver.snmp.configuration;

import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.VariableBinding;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Verifies that an invalid binding does not discard other values in a poll. */
class GroupConfigurationPartialResponseTest {
    @Test
    void invalidOidValueDoesNotDiscardValidSiblings() {
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "Bad", OidEntryType.OID),
                new OidEntry("1.3.6.1.2", "One", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.3", "Two", OidEntryType.INTEGER)));
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getDescriptorOf")) return eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]);
                    if (method.getName().equals("getExternalIdOf")) {
                        String path = ((SystemEntityPath) args[0]).asString();
                        return path.endsWith("Bad") ? 1 : path.endsWith("One") ? 2 : 3;
                    }
                    return null;
                });
        group.initialise("TEST", model);
        SnmpDevice device = new SnmpDevice();
        device.setName("device");
        for (int position = 0; position < 3; position++) {
            List<VariableBinding> bindings = new ArrayList<>(List.of(
                    new VariableBinding(new OID("1.3.6.1.2"), new Integer32(2)),
                    new VariableBinding(new OID("1.3.6.1.3"), new Integer32(3))));
            bindings.add(position, new VariableBinding(new OID("1.3.6.1.1"), new OctetString("not-an-oid")));
            PDU response = new PDU();
            response.setType(PDU.RESPONSE);
            response.setVariableBindings(bindings);
            GroupConfiguration.MappingResult result = group.mapResponseWithStatus(device,
                    new ResponseEvent<>(this, null, null, response, null), Instant.now());
            assertEquals(List.of(2, 3), result.samples().stream().map(ParameterSample::getId).toList());
            assertEquals(1, result.invalidCount());
            assertEquals(0, result.missingCount());
            assertEquals(0, result.unknownCount());
            assertFalse(result.complete());
        }
        PDU incomplete = new PDU();
        incomplete.setType(PDU.RESPONSE);
        incomplete.setVariableBindings(List.of(
                new VariableBinding(new OID("1.3.6.1.2"), new Integer32(2)),
                new VariableBinding(new OID("1.3.6.1.2"), new Integer32(2)),
                new VariableBinding(new OID("1.3.6.1.9"), new Integer32(9))));
        GroupConfiguration.MappingResult result = group.mapResponseWithStatus(device,
                new ResponseEvent<>(this, null, null, incomplete, null), Instant.now());
        assertEquals(List.of(2), result.samples().stream().map(ParameterSample::getId).toList());
        assertEquals(1, result.invalidCount());
        assertEquals(2, result.missingCount());
        assertEquals(1, result.unknownCount());
    }
}
