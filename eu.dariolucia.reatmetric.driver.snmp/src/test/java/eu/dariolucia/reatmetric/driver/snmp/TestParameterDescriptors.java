package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.parameters.ParameterDescriptor;
import eu.dariolucia.reatmetric.api.value.ValueTypeEnum;

/** Parameter descriptors for the synthetic processing models used by SNMP unit tests. */
public final class TestParameterDescriptors {
    private TestParameterDescriptors() { throw new AssertionError(); }

    public static ParameterDescriptor forPath(SystemEntityPath path) {
        ValueTypeEnum type = switch (path.getLastPathElement()) {
            case "Description" -> ValueTypeEnum.CHARACTER_STRING;
            case "Temperature" -> ValueTypeEnum.REAL;
            case "Payload" -> ValueTypeEnum.OCTET_STRING;
            case "Counter" -> ValueTypeEnum.SIGNED_INTEGER;
            default -> ValueTypeEnum.ENUMERATED;
        };
        return new ParameterDescriptor(path, 1, null, type, type, null, false, false, false, null, null, null, null);
    }
}
