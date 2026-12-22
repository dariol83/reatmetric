package eu.dariolucia.reatmetric.driver.snmp.configuration;

import eu.dariolucia.reatmetric.api.activity.ActivityDescriptor;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.parameters.ParameterDescriptor;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.value.ValueTypeEnum;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that telemetry mappings target parameters with compatible raw types. */
class GroupDescriptorValidationTest {
    @Test
    void excludesNonParametersAndIncompatibleRawTypes() {
        GroupConfiguration group = new GroupConfiguration();
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.1", "Good", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.2", "Activity", OidEntryType.INTEGER),
                new OidEntry("1.3.6.1.3", "WrongType", OidEntryType.INTEGER)));
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (proxy, method, args) -> {
                    SystemEntityPath path = (SystemEntityPath) args[0];
                    if (method.getName().equals("getExternalIdOf")) return path.asString().hashCode();
                    if (method.getName().equals("getDescriptorOf")) {
                        if (path.asString().endsWith("Activity")) return new ActivityDescriptor(path, 2, null, null, "SNMP", List.of(), List.of(), null);
                        ValueTypeEnum type = path.asString().endsWith("Good") ? ValueTypeEnum.ENUMERATED : ValueTypeEnum.CHARACTER_STRING;
                        return new ParameterDescriptor(path, path.asString().hashCode(), null, type, type, null, false, false, false, null, null, null, null);
                    }
                    throw new AssertionError(method.getName());
                });
        group.initialise("TEST", model);
        assertTrue(group.hasUnresolvedMappings());
        assertEquals(1, group.preparePollRequest().size());
        assertEquals("1.3.6.1.1", group.preparePollRequest().get(0).getOid().toString());
        group.setStrictMappings(true);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> group.initialise("TEST", model));
        assertTrue(failure.getMessage().contains("TEST.Activity"));
        assertTrue(failure.getMessage().contains("TEST.WrongType"));
        assertEquals(1, group.preparePollRequest().size());
    }
}
