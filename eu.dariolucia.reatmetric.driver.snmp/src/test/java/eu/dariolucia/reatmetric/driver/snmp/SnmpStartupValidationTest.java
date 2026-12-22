package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntryType;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SetCommandConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDeviceConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpVersionEnum;
import eu.dariolucia.reatmetric.api.common.SystemStatus;
import eu.dariolucia.reatmetric.api.activity.ActivityDescriptor;
import eu.dariolucia.reatmetric.api.activity.ActivityPlainArgumentDescriptor;
import eu.dariolucia.reatmetric.api.value.ValueTypeEnum;
import eu.dariolucia.reatmetric.api.model.SystemEntityPath;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.core.api.IServiceCoreContext;
import eu.dariolucia.reatmetric.core.api.exceptions.DriverException;
import eu.dariolucia.reatmetric.core.configuration.ServiceCoreConfiguration;
import org.junit.jupiter.api.Test;
import org.snmp4j.TransportMapping;
import org.snmp4j.smi.UdpAddress;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that invalid startup configurations are rejected before creating live connectors. */
class SnmpStartupValidationTest {
    /** Setter descriptors must identify an SNMP activity with the arguments consumed by the driver. */
    @Test
    void validatesSetterTypeAndArguments() {
        SystemEntityPath path = SystemEntityPath.fromString("TEST.SET");
        ActivityPlainArgumentDescriptor oid = argument("OID", ValueTypeEnum.CHARACTER_STRING);
        ActivityPlainArgumentDescriptor value = argument("Value", ValueTypeEnum.DERIVED);
        ActivityDescriptor valid = new ActivityDescriptor(path, 1, null, null, "SNMP", List.of(oid, value), List.of(), null);
        assertDoesNotThrow(() -> SnmpDriver.validateSetterDescriptor("TEST.SET", valid));
        ActivityDescriptor wrongType = new ActivityDescriptor(path, 1, null, null, "OTHER", List.of(oid, value), List.of(), null);
        ActivityDescriptor missingValue = new ActivityDescriptor(path, 1, null, null, "SNMP", List.of(oid), List.of(), null);
        ActivityDescriptor wrongOid = new ActivityDescriptor(path, 1, null, null, "SNMP", List.of(argument("OID", ValueTypeEnum.ENUMERATED), value), List.of(), null);
        assertThrows(IllegalArgumentException.class, () -> SnmpDriver.validateSetterDescriptor("TEST.SET", wrongType));
        assertThrows(IllegalArgumentException.class, () -> SnmpDriver.validateSetterDescriptor("TEST.SET", missingValue));
        assertThrows(IllegalArgumentException.class, () -> SnmpDriver.validateSetterDescriptor("TEST.SET", wrongOid));
    }

    private static ActivityPlainArgumentDescriptor argument(String name, ValueTypeEnum type) {
        return new ActivityPlainArgumentDescriptor(name, null, type, type, null, false, false, null, null, false, false, null, null);
    }
    /** A writable route with an unresolved setter is rejected before connectors are created. */
    @Test
    void missingSetterIsRejectedBeforeConnectorCreation() throws Exception {
        SnmpDevice device = device("device", "TEST");
        SetCommandConfiguration setter = new SetCommandConfiguration();
        setter.setPath("TEST.MissingSetter");
        device.setSetCommandConfiguration(setter);
        SnmpConfiguration configuration = new SnmpConfiguration();
        configuration.setSnmpDeviceList(List.of(device));
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getExternalIdOf")) return 1;
                    if (method.getName().equals("getDescriptorOf") && !((SystemEntityPath) args[0]).asString().endsWith("MissingSetter"))
                        return TestParameterDescriptors.forPath((SystemEntityPath) args[0]);
                    return null;
                });
        IServiceCoreContext context = (IServiceCoreContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IServiceCoreContext.class}, (p, method, args) -> method.getName().equals("getProcessingModel") ? model : null);
        SnmpDriver driver = new SnmpDriver() {
            @Override protected SystemStatus processConfiguration(String path, ServiceCoreConfiguration core, IServiceCoreContext ctx) {
                return SystemStatus.NOMINAL;
            }
        };
        Field field = SnmpDriver.class.getDeclaredField("configuration");
        field.setAccessible(true);
        field.set(driver, configuration);
        try {
            assertThrows(DriverException.class, () -> driver.initialise("test", "unused", context, null, (name, status) -> { }));
            assertTrue(driver.getTransportConnectors().isEmpty());
        } finally {
            driver.dispose();
        }
    }

    /** Unsupported v3 must be rejected during preflight, before connectors are created. */
    @Test
    void unsupportedVersionFailsPreflight() throws Exception {
        SnmpDevice device = device("device", "TEST");
        device.setVersion(SnmpVersionEnum.V3);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> SnmpTransportConnector.validateDevice(device));
        assertTrue(failure.getMessage().contains("V3"));
    }

    @Test
    void duplicateDeviceNamesFailBeforeConnectorCreation() throws Exception {
        SnmpConfiguration configuration = new SnmpConfiguration();
        configuration.setSnmpDeviceList(List.of(device("duplicate", "TEST.ONE"), device("duplicate", "TEST.TWO")));
        SnmpDriver driver = new SnmpDriver();
        Field field = SnmpDriver.class.getDeclaredField("configuration");
        field.setAccessible(true);
        field.set(driver, configuration);
        Method validate = SnmpDriver.class.getDeclaredMethod("validateDevices");
        validate.setAccessible(true);
        InvocationTargetException failure = assertThrows(InvocationTargetException.class, () -> validate.invoke(driver));
        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertTrue(failure.getCause().getMessage().contains("duplicate"));
        assertTrue(driver.getTransportConnectors().isEmpty());
    }

    @Test
    void schedulingFailureRollsBackStartedTransport() throws Exception {
        SnmpDevice device = device("device", "TEST");
        AtomicInteger periodReads = new AtomicInteger();
        GroupConfiguration second = new GroupConfiguration() {
            @Override public int getPollingTime() { return periodReads.incrementAndGet() == 1 ? 1000 : 0; }
        };
        second.setName("second");
        second.setOidEntryList(List.of(new OidEntry("1.3.6.1.2.1.1.2.0", "Other", OidEntryType.INTEGER)));
        device.getDeviceConfiguration().setGroupConfigurationList(List.of(
                device.getDeviceConfiguration().getGroupConfigurationList().getFirst(), second));
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) ->
                        method.getName().equals("getExternalIdOf") ? 1 : method.getName().equals("getDescriptorOf") ? eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]) : null);
        AtomicBoolean closed = new AtomicBoolean();
        TransportMapping<?> transport = (TransportMapping<?>) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{TransportMapping.class}, (p, method, args) -> {
                    if (method.getName().equals("getSupportedAddressClass")) return UdpAddress.class;
                    if (method.getName().equals("close")) closed.set(true);
                    if (method.getReturnType() == boolean.class) return false;
                    if (method.getReturnType() == int.class) return 65535;
                    return null;
                });
        SnmpTransportConnector connector = new SnmpTransportConnector("test", device, null, model) {
            @Override TransportMapping<?> createTransport() { return transport; }
        };
        connector.prepare();
        try {
            connector.connect();
            assertEquals(TransportConnectionStatus.ERROR, connector.getConnectionStatus());
            assertTrue(closed.get());
        } finally {
            connector.dispose();
        }
    }

    @Test
    void preflightRejectsInvalidDeviceSettingsAndMappings() throws Exception {
        SnmpDevice valid = device("device", "TEST");
        assertNotNull(SnmpTransportConnector.validateDevice(valid));
        valid.getDeviceConfiguration().getGroupConfigurationList().getFirst().getOidEntryList().getFirst()
                .setOid(".1.3.6.1.2.1.1.1.0");
        assertNotNull(SnmpTransportConnector.validateDevice(valid));
        SnmpDevice invalid = device("device", "TEST");
        invalid.setReportAlarm(null);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setReportAlarm(eu.dariolucia.reatmetric.driver.snmp.configuration.ReportAlarmMode.PER_GROUP);
        invalid.setTimeout(0);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setTimeout(100);
        invalid.setRetries(-1);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setRetries(0);
        invalid.setSetRetries(-1);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setSetRetries(0);
        invalid.setSetTimeout(0);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setSetTimeout(100);
        SetCommandConfiguration setter = new SetCommandConfiguration();
        setter.setPath("TEST.SET");
        setter.setMaxPending(0);
        invalid.setSetCommandConfiguration(setter);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        setter.setMaxPending(1);
        setter.setMaxQueueAge(0);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        setter.setMaxQueueAge(1000);
        invalid.setConnectionString("unknown:127.0.0.1/161");
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.setConnectionString("udp:127.0.0.1/161");
        invalid.getDeviceConfiguration().getGroupConfigurationList().getFirst().setMaxPduBytes(1);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.getDeviceConfiguration().getGroupConfigurationList().getFirst().setMaxPduBytes(1400);
        invalid.getDeviceConfiguration().getGroupConfigurationList().getFirst().setMaxBindings(0);
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
        invalid.getDeviceConfiguration().getGroupConfigurationList().getFirst().setMaxBindings(32);
        invalid.getDeviceConfiguration().getGroupConfigurationList().getFirst().getOidEntryList().getFirst().setOid("not-an-oid");
        assertThrows(IllegalArgumentException.class, () -> SnmpTransportConnector.validateDevice(invalid));
    }

    @Test
    void rollsBackPreparedConnectorsWhenLaterDeviceFails() throws Exception {
        SnmpConfiguration configuration = new SnmpConfiguration();
        configuration.setSnmpDeviceList(List.of(device("one", "TEST.ONE"), device("two", "TEST.TWO")));
        IProcessingModel model = (IProcessingModel) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IProcessingModel.class}, (p, method, args) -> {
                    if (method.getName().equals("getDescriptorOf")) return eu.dariolucia.reatmetric.driver.snmp.TestParameterDescriptors.forPath((eu.dariolucia.reatmetric.api.model.SystemEntityPath) args[0]);
                    if (method.getName().equals("getExternalIdOf")) {
                        if (((SystemEntityPath) args[0]).asString().startsWith("TEST.TWO")) {
                            throw new IllegalStateException("synthetic model failure");
                        }
                        return 1;
                    }
                    return null;
                });
        IServiceCoreContext context = (IServiceCoreContext) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{IServiceCoreContext.class}, (p, method, args) ->
                        method.getName().equals("getProcessingModel") ? model : null);
        SnmpDriver driver = new SnmpDriver() {
            @Override
            protected SystemStatus processConfiguration(String path, ServiceCoreConfiguration core, IServiceCoreContext ctx) {
                return SystemStatus.NOMINAL;
            }
        };
        Field field = SnmpDriver.class.getDeclaredField("configuration");
        field.setAccessible(true);
        field.set(driver, configuration);
        try {
            assertThrows(DriverException.class, () -> driver.initialise("test", "unused", context, null, (name, status) -> { }));
            assertTrue(driver.getTransportConnectors().isEmpty());
        } finally {
            driver.dispose();
        }
    }

    private SnmpDevice device(String name, String path) throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName(name);
        device.setPath(path);
        device.setConnectionString("udp:127.0.0.1/161");
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setOidEntryList(List.of(new OidEntry("1.3.6.1.2.1.1.1.0", "Value", OidEntryType.INTEGER)));
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(group));
        Field field = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        field.setAccessible(true);
        field.set(device, configuration);
        return device;
    }

    @Test
    void missingDeviceFileFailsConfigurationLoad() {
        String xml = """
                <snmp-configuration xmlns="http://dariolucia.eu/reatmetric/driver/snmp" name="test">
                  <device xmlns="" name="device" connection-string="udp:127.0.0.1/161" path="TEST">
                    <configuration>target/nonexistent-snmp-device-configuration.xml</configuration>
                  </device>
                </snmp-configuration>
                """;
        assertThrows(IOException.class, () -> SnmpConfiguration.load(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void zeroPollingPeriodIsRejectedBeforeConnectorPreparation() throws Exception {
        SnmpDevice device = new SnmpDevice();
        device.setName("test");
        device.setPath("TEST");
        device.setConnectionString("udp:127.0.0.1/161");
        GroupConfiguration group = new GroupConfiguration();
        group.setName("group");
        group.setPollingTime(0);
        SnmpDeviceConfiguration configuration = new SnmpDeviceConfiguration();
        configuration.setGroupConfigurationList(List.of(group));
        Field field = SnmpDevice.class.getDeclaredField("deviceConfiguration");
        field.setAccessible(true);
        field.set(device, configuration);
        AtomicReference<SnmpTransportConnector> connector = new AtomicReference<>();
        try {
            assertThrows(IllegalArgumentException.class, () -> connector.set(new SnmpTransportConnector("test", device, null, null)));
        } finally {
            if (connector.get() != null) {
                connector.get().prepare();
                connector.get().dispose();
            }
        }
    }
}
