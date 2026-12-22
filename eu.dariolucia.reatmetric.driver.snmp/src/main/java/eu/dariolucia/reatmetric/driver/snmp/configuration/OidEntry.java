/*
 * Copyright (c)  2024 Dario Lucia (https://www.dariolucia.eu)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *           http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package eu.dariolucia.reatmetric.driver.snmp.configuration;

import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlTransient;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.Counter64;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.OctetString;
import org.snmp4j.smi.UnsignedInteger32;
import org.snmp4j.smi.Variable;

@XmlAccessorType(XmlAccessType.FIELD)
public class OidEntry {

    @XmlAttribute(name = "oid", required = true)
    private String oid;

    @XmlAttribute(name = "path", required = true)
    private String path;

    @XmlAttribute(name = "type", required = true)
    private OidEntryType type;

    public OidEntry() {
        // Nothing
    }

    public OidEntry(String oid, String path, OidEntryType type) {
        this.oid = oid;
        this.path = path;
        this.type = type;
    }

    public String getOid() {
        return oid;
    }

    public void setOid(String oid) {
        this.oid = oid;
    }

    public OID toOid() {
        return new OID(oid);
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public OidEntryType getType() {
        return type;
    }

    public void setType(OidEntryType type) {
        this.type = type;
    }

    @Override
    public String toString() {
        return "{'" + oid + "' -> " + path + " (" + type + ')';
    }

    @XmlTransient
    private int externalId;

    public void setExternalId(int id) {
        this.externalId = id;
    }

    public int getExternalId() {
        return externalId;
    }

    public Object extractValue(Variable variable) {
        if (variable == null || variable instanceof Null || Null.isExceptionSyntax(variable.getSyntax())) {
            return null;
        }
        switch (type) {
            case INTEGER: return extractInt(variable);
            case LONG: return extractLong(variable);
            case BYTE_ARRAY: return extractByteArray(variable);
            case STRING: return extractString(variable);
            case DOUBLE: return extractReal(variable);
            case OID: return extractOidLastValue(variable);
            default: return null;
        }
    }

    private Object extractOidLastValue(Variable variable) {
        if (!(variable instanceof OID oid) || oid.size() == 0 || oid.lastUnsigned() > Integer.MAX_VALUE) {
            return null;
        }
        return (int) oid.lastUnsigned();
    }

    private Object extractReal(Variable variable) {
        if (variable instanceof OctetString) {
            String itemValue = variable.toString();
            try {
                double value = Double.parseDouble(itemValue);
                return Double.isFinite(value) ? value : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private Object extractByteArray(Variable variable) {
        if (variable instanceof OctetString) {
            return ((OctetString) variable).toByteArray();
        }
        return null;
    }

    private Object extractString(Variable variable) {
        if (variable instanceof OctetString) {
            return variable.toString();
        }
        return null;
    }

    private Object extractLong(Variable variable) {
        if (variable instanceof OctetString) {
            String itemValue = variable.toString();
            try {
                return Long.parseLong(itemValue);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return exactNativeInteger(variable);
    }

    private Object extractInt(Variable variable) {
        if (variable instanceof OctetString) {
            String itemValue = variable.toString();
            try {
                return Integer.parseInt(itemValue);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        Long value = exactNativeInteger(variable);
        return value != null && value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? value.intValue() : null;
    }

    private Long exactNativeInteger(Variable variable) {
        if (variable instanceof Integer32 signed) {
            return (long) signed.getValue();
        }
        if (variable instanceof UnsignedInteger32 unsigned) {
            return unsigned.getValue();
        }
        if (variable instanceof Counter64 counter) {
            long value = counter.getValue();
            return value >= 0 ? value : null;
        }
        return null;
    }
}
