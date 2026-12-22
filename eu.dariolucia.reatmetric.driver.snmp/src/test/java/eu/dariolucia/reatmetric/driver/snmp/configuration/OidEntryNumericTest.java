package eu.dariolucia.reatmetric.driver.snmp.configuration;

import org.junit.jupiter.api.Test;
import org.snmp4j.smi.Counter32;
import org.snmp4j.smi.Counter64;
import org.snmp4j.smi.Gauge32;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.IpAddress;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.TimeTicks;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises real SNMP4J numeric values at signed ReatMetric type boundaries. */
class OidEntryNumericTest {
    @Test
    void integerAndLongConversionsAreExactAndSyntaxChecked() {
        OidEntry integer = new OidEntry("1.3.6.1.1", "value", OidEntryType.INTEGER);
        OidEntry longValue = new OidEntry("1.3.6.1.1", "value", OidEntryType.LONG);
        assertEquals(Integer.MIN_VALUE, integer.extractValue(new Integer32(Integer.MIN_VALUE)));
        assertEquals(Integer.MAX_VALUE, integer.extractValue(new Integer32(Integer.MAX_VALUE)));
        assertEquals(Integer.MAX_VALUE, integer.extractValue(new Counter32(Integer.MAX_VALUE)));
        assertNull(integer.extractValue(new Counter32(2147483648L)));
        assertNull(integer.extractValue(new Gauge32(4294967295L)));
        assertNull(integer.extractValue(new TimeTicks(2147483648L)));
        assertNull(integer.extractValue(new Counter64(4294967297L)));
        assertEquals(4294967295L, longValue.extractValue(new Counter32(4294967295L)));
        assertEquals(4294967295L, longValue.extractValue(new Gauge32(4294967295L)));
        assertEquals(1234L, longValue.extractValue(new TimeTicks(1234)));
        assertEquals(Long.MAX_VALUE, longValue.extractValue(new Counter64(Long.MAX_VALUE)));
        assertNull(longValue.extractValue(new Counter64(Long.MIN_VALUE)));
        assertNull(longValue.extractValue(new Counter64(-1L)));
        assertEquals(-1L, longValue.extractValue(new Integer32(-1)));
        assertNull(integer.extractValue(new IpAddress("127.0.0.1")));
        assertNull(longValue.extractValue(new OID("1.3.6.1.1")));
    }

    @Test
    void oidAndRealConversionsRejectOutOfRangeOrNonFiniteValues() {
        OidEntry oid = new OidEntry("1.3.6.1.1", "value", OidEntryType.OID);
        OidEntry real = new OidEntry("1.3.6.1.1", "value", OidEntryType.DOUBLE);
        assertEquals(Integer.MAX_VALUE, oid.extractValue(new OID("1.3.6.1.2147483647")));
        assertNull(oid.extractValue(new OID("1.3.6.1.2147483648")));
        assertNull(oid.extractValue(new OID("1.3.6.1.4294967295")));
        assertNull(oid.extractValue(new OctetString("1.3.6.1.7")));
        assertEquals(1.25, real.extractValue(new OctetString("1.25")));
        assertNull(real.extractValue(new OctetString("NaN")));
        assertNull(real.extractValue(new OctetString("Infinity")));
        assertNull(real.extractValue(new OctetString("-Infinity")));
        assertNull(real.extractValue(new OctetString("1e309")));
    }
}
