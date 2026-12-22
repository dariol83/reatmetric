package eu.dariolucia.reatmetric.driver.snmp.util;

import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntryType;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.processing.definition.ParameterProcessingDefinition;
import eu.dariolucia.reatmetric.processing.definition.ProcessingDefinition;
import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Counter32;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.VariableBinding;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that outgoing interface discards and errors produce distinct generated mappings. */
class BasicComputerDriverGeneratorTest {
    @Test
    void omitsEmptyPollingGroupsFromGeneratedConfiguration() throws Exception {
        BasicComputerDriverGenerator generator = new BasicComputerDriverGenerator();
        ProcessingDefinition model = new ProcessingDefinition();
        model.setPathPrefix("TEST.");
        Field modelField = BasicComputerDriverGenerator.class.getDeclaredField("processingDefinition");
        modelField.setAccessible(true);
        modelField.set(generator, model);
        GroupConfiguration empty = new GroupConfiguration();
        empty.setName("empty");
        GroupConfiguration valid = new GroupConfiguration();
        valid.setName("valid");
        valid.getOidEntryList().add(new OidEntry("1.3.6.1.1", "Value", OidEntryType.INTEGER));
        SnmpDeviceConfiguration device = new SnmpDeviceConfiguration();
        device.getGroupConfigurationList().addAll(List.of(empty, valid));
        Field deviceField = BasicComputerDriverGenerator.class.getDeclaredField("snmpDeviceConfiguration");
        deviceField.setAccessible(true);
        deviceField.set(generator, device);
        Path prefix = Path.of("target", "snmp-empty-" + UUID.randomUUID());
        Files.createDirectories(prefix.getParent());
        Field pathField = BasicComputerDriverGenerator.class.getDeclaredField("pathPrefix");
        pathField.setAccessible(true);
        pathField.set(generator, prefix.toString());
        Path modelFile = Path.of(prefix + "_model.xml"), deviceFile = Path.of(prefix + "_device.xml");
        try {
            Method finish = BasicComputerDriverGenerator.class.getDeclaredMethod("finalise");
            finish.setAccessible(true);
            finish.invoke(generator);
            try (var input = Files.newInputStream(deviceFile)) {
                SnmpDeviceConfiguration generated = SnmpDeviceConfiguration.load(input);
                assertEquals(List.of("valid"), generated.getGroupConfigurationList().stream().map(GroupConfiguration::getName).toList());
            }
        } finally {
            Files.deleteIfExists(modelFile);
            Files.deleteIfExists(deviceFile);
        }
    }

    @Test
    void generatesAndMapsDistinctOutgoingCounters() throws Exception {
        BasicComputerDriverGenerator generator = new BasicComputerDriverGenerator();
        ProcessingDefinition model = new ProcessingDefinition();
        model.setPathPrefix("TEST.");
        Field modelField = BasicComputerDriverGenerator.class.getDeclaredField("processingDefinition");
        modelField.setAccessible(true);
        modelField.set(generator, model);
        Field idField = BasicComputerDriverGenerator.class.getDeclaredField("externalIdStart");
        idField.setAccessible(true);
        idField.setInt(generator, 100);
        GroupConfiguration group = new GroupConfiguration();
        group.setName("Network");
        Method process = BasicComputerDriverGenerator.class.getDeclaredMethod("processNetworkColumns", GroupConfiguration.class, VariableBinding[].class);
        process.setAccessible(true);
        VariableBinding discard = new VariableBinding(new OID("1.3.6.1.2.1.2.2.1.19.7"), new Counter32(17));
        VariableBinding errors = new VariableBinding(new OID("1.3.6.1.2.1.2.2.1.20.7"), new Counter32(42));
        process.invoke(generator, group, new VariableBinding[]{discard, errors});
        Map<String, OidEntry> entries = group.getOidEntryList().stream().collect(Collectors.toMap(OidEntry::getPath, e -> e));
        assertEquals(2, entries.size());
        assertEquals(discard.getOid(), entries.get("Network7.Out_Discards").toOid());
        assertEquals(errors.getOid(), entries.get("Network7.Out_Errors").toOid());
        Map<String, ParameterProcessingDefinition> definitions = model.getParameterDefinitions().stream()
                .collect(Collectors.toMap(ParameterProcessingDefinition::getLocation, d -> d));
        assertEquals("count", definitions.get("Network7.Out_Discards").getUnit());
        assertEquals("count", definitions.get("Network7.Out_Errors").getUnit());
        assertNotEquals(definitions.get("Network7.Out_Discards").getId(), definitions.get("Network7.Out_Errors").getId());

        SnmpDeviceConfiguration deviceConfiguration = new SnmpDeviceConfiguration();
        deviceConfiguration.setGroupConfigurationList(List.of(group));
        ByteArrayOutputStream deviceXml = new ByteArrayOutputStream();
        SnmpDeviceConfiguration.save(deviceConfiguration, deviceXml);
        String generated = deviceXml.toString(StandardCharsets.UTF_8);
        assertTrue(generated.contains("1.3.6.1.2.1.2.2.1.19.7"));
        assertTrue(generated.contains("1.3.6.1.2.1.2.2.1.20.7"));
        ByteArrayOutputStream modelXml = new ByteArrayOutputStream();
        ProcessingDefinition.save(model, modelXml);
        assertTrue(modelXml.toString(StandardCharsets.UTF_8).contains("Network7.Out_Errors"));

        IProcessingModel processingModel = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getExternalIdOf")) {
                        String path = ((SystemEntityPath) args[0]).asString().substring("TEST.".length());
                        return definitions.get(path).getId();
                    }
                    return null;
                });
        group.initialise("TEST", processingModel);
        PDU response = new PDU();
        response.setType(PDU.RESPONSE);
        response.setVariableBindings(List.of(discard, errors));
        SnmpDevice device = new SnmpDevice();
        device.setName("device");
        List<ParameterSample> samples = group.mapResponse(device, new ResponseEvent<>(this, null, null, response, null), Instant.now());
        assertEquals(List.of(17L, 42L), samples.stream().map(ParameterSample::getValue).toList());
        assertEquals(List.of(definitions.get("Network7.Out_Discards").getId(), definitions.get("Network7.Out_Errors").getId()),
                samples.stream().map(ParameterSample::getId).toList());
    }
}
