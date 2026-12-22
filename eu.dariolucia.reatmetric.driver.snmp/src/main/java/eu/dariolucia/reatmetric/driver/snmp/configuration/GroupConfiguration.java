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

import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.parameters.ParameterDescriptor;
import eu.dariolucia.reatmetric.api.value.ValueTypeEnum;
import jakarta.xml.bind.annotation.*;
import org.snmp4j.PDU;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.VariableBinding;

import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

@XmlAccessorType(XmlAccessType.FIELD)
public class GroupConfiguration {

    private static final Logger LOG = Logger.getLogger(GroupConfiguration.class.getName());

    @XmlAttribute(name = "name", required = true)
    private String name;

    @XmlAttribute(name = "polling-time")
    private int pollingTime = 2000;

    @XmlAttribute(name = "distribute-pdu")
    private boolean distributePdu = false;

    @XmlAttribute(name = "max-bindings")
    private int maxBindings = 32;

    @XmlAttribute(name = "max-pdu-bytes")
    private int maxPduBytes = 1400;

    @XmlAttribute(name = "strict-mappings")
    private boolean strictMappings;

    @XmlElement(name = "entry")
    private List<OidEntry> oidEntryList = new LinkedList<>();

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int getPollingTime() {
        return pollingTime;
    }

    public void setPollingTime(int pollingTime) {
        this.pollingTime = pollingTime;
    }

    public List<OidEntry> getOidEntryList() {
        return oidEntryList;
    }

    public void setOidEntryList(List<OidEntry> oidEntryList) {
        this.oidEntryList = oidEntryList;
    }

    public boolean isDistributePdu() {
        return distributePdu;
    }

    public void setDistributePdu(boolean distributePdu) {
        this.distributePdu = distributePdu;
    }

    public int getMaxBindings() {
        return maxBindings;
    }

    public void setMaxBindings(int maxBindings) {
        this.maxBindings = maxBindings;
    }

    public int getMaxPduBytes() {
        return maxPduBytes;
    }

    public void setMaxPduBytes(int maxPduBytes) {
        this.maxPduBytes = maxPduBytes;
    }

    public boolean isStrictMappings() { return strictMappings; }

    public void setStrictMappings(boolean strictMappings) { this.strictMappings = strictMappings; }

    @XmlTransient
    private volatile Map<OID, ResolvedMapping> oid2parameterMap = Map.of();

    @XmlTransient
    private volatile boolean mappingInitialised;

    private record ResolvedMapping(OidEntry entry, int externalId) { }

    /** Samples and acquisition diagnostics for one response. */
    public record MappingResult(List<ParameterSample> samples, int invalidCount, int missingCount, int unknownCount) {
        public MappingResult {
            samples = List.copyOf(samples);
        }

        public boolean complete() {
            return invalidCount == 0 && missingCount == 0 && unknownCount == 0;
        }
    }

    /** Rejects ambiguous OIDs and destination paths within this polling group. */
    public void validateUniqueMappings() {
        Set<OID> oids = new HashSet<>();
        Set<String> paths = new HashSet<>();
        for (OidEntry entry : getOidEntryList()) {
            if (entry == null || entry.getOid() == null || entry.getPath() == null) {
                throw new IllegalArgumentException("Incomplete mapping in SNMP group " + name);
            }
            if (!oids.add(entry.toOid())) {
                throw new IllegalArgumentException("Duplicate OID " + entry.getOid() + " in SNMP group " + name);
            }
            if (!paths.add(entry.getPath())) {
                throw new IllegalArgumentException("Duplicate parameter path " + entry.getPath() + " in SNMP group " + name);
            }
        }
    }

    public void initialise(String prefix, IProcessingModel processingModel) {
        validateUniqueMappings();
        Map<OID, ResolvedMapping> resolved = new HashMap<>();
        Map<OidEntry, Integer> resolvedIds = new HashMap<>();
        List<String> invalid = new java.util.ArrayList<>();
        Set<Integer> ids = new HashSet<>();
        for(OidEntry e : getOidEntryList()) {
            // Build path
            SystemEntityPath path = SystemEntityPath.fromString(prefix + "." + e.getPath());
            try {
                int id = processingModel.getExternalIdOf(path);
                var descriptor = processingModel.getDescriptorOf(path);
                if (!(descriptor instanceof ParameterDescriptor parameter)
                        || (parameter.getRawDataType() != e.getType().toValueTypeEnum()
                        && !(e.getType() == OidEntryType.LONG && parameter.getRawDataType() == ValueTypeEnum.UNSIGNED_INTEGER))) {
                    invalid.add(path.toString());
                    LOG.severe("Invalid parameter type for SNMP mapping " + path + " (" + e.getType() + ")");
                    continue;
                }
                if (!ids.add(id)) {
                    throw new IllegalArgumentException("Duplicate parameter ID " + id + " in SNMP group " + name);
                }
                resolvedIds.put(e, id);
                OidEntry snapshot = new OidEntry(e.getOid(), e.getPath(), e.getType());
                resolved.put(e.toOid(), new ResolvedMapping(snapshot, id));
            } catch (ReatmetricException ex) {
                invalid.add(path.toString());
                LOG.log(Level.SEVERE, "Cannot resolve parameter path " + path + " linked to OID " + e.getOid() + " to external ID: " + ex.getMessage(), e);
            }
        }
        if (strictMappings && !invalid.isEmpty()) {
            throw new IllegalArgumentException("Invalid SNMP mappings in group " + name + ": " + invalid);
        }
        resolvedIds.forEach(OidEntry::setExternalId);
        oid2parameterMap = Map.copyOf(resolved);
        mappingInitialised = true;
    }

    /** Whether every configured entry has a resolved destination. */
    public boolean hasUnresolvedMappings() {
        return mappingInitialised && oid2parameterMap.size() != oidEntryList.size();
    }

    public PDU preparePollRequest() {
        PDU pdu = new PDU();
        for(OidEntry oid : oidEntryList) {
            OID value = oid.toOid();
            if (!mappingInitialised || oid2parameterMap.containsKey(value)) {
                pdu.add(new VariableBinding(value));
            }
        }
        pdu.setType(PDU.GET);
        return pdu;
    }

    public List<ParameterSample> mapResponse(SnmpDevice device, ResponseEvent<?> responseEvent, Instant generationTime) {
        return new LinkedList<>(mapResponseWithStatus(device, responseEvent, generationTime).samples());
    }

    /** Maps valid bindings and counts missing, invalid and unexpected bindings. */
    public MappingResult mapResponseWithStatus(SnmpDevice device, ResponseEvent<?> responseEvent, Instant generationTime) {
        List<ParameterSample> toReturn = new LinkedList<>();
        String route = device.getName();
        Map<OID, ResolvedMapping> mappings = oid2parameterMap;
        Set<OID> seen = new HashSet<>();
        int invalid = 0;
        int unknown = 0;
        for(VariableBinding vb : responseEvent.getResponse().getAll()) {
            if (vb == null || vb.getOid() == null) {
                ++unknown;
                continue;
            }
            OID theOid = vb.getOid();
            ResolvedMapping mapping = mappings.get(theOid);
            if(mapping != null) {
                if (!seen.add(theOid)) {
                    ++invalid;
                    LOG.warning("Duplicate response binding for OID " + theOid);
                    continue;
                }
                try {
                    Object value = mapping.entry().extractValue(vb.getVariable());
                    if(value != null) {
                        ParameterSample sample = ParameterSample.of(mapping.externalId(), generationTime, generationTime, null, value, route, null);
                        toReturn.add(sample);
                    } else {
                        ++invalid;
                        LOG.warning("Cannot map value for OID " + theOid);
                    }
                } catch (RuntimeException e) {
                    ++invalid;
                    LOG.log(Level.WARNING, "Cannot map value for OID " + theOid, e);
                }
            } else {
                ++unknown;
                if(LOG.isLoggable(Level.WARNING)) {
                    LOG.log(Level.WARNING, String.format("OID %s not known, ignoring...", theOid));
                }
            }
        }
        return new MappingResult(toReturn, invalid, mappings.size() - seen.size(), unknown);
    }
}
