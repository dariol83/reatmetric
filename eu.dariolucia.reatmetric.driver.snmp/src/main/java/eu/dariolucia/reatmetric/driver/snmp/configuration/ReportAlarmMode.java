package eu.dariolucia.reatmetric.driver.snmp.configuration;

import jakarta.xml.bind.annotation.XmlEnum;
import jakarta.xml.bind.annotation.XmlEnumValue;

/** Controls when group acquisition results are reported as device alarm state. */
@XmlEnum
public enum ReportAlarmMode {
    @XmlEnumValue("PER-GROUP") PER_GROUP,
    @XmlEnumValue("PER-POLLING-CYCLE") PER_POLLING_CYCLE
}
