package eu.dariolucia.reatmetric.driver.snmp.configuration;

import org.junit.jupiter.api.Test;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.Variable;

import static org.junit.jupiter.api.Assertions.assertNull;

/** Ensures SNMP null and exception values never become parameter values. */
class OidEntryExceptionTest {
    @Test
    void nullAndExceptionSyntaxIsNotAValueForAnyMapping() {
        for (OidEntryType type : OidEntryType.values()) {
            OidEntry entry = new OidEntry("1.3.6.1", "value", type);
            for (Variable value : new Variable[]{Null.instance, Null.noSuchObject, Null.noSuchInstance, Null.endOfMibView}) {
                assertNull(entry.extractValue(value), type + " must reject " + value);
            }
        }
    }
}
