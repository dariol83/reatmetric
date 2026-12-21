package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Checks computed fields are local to each inbound mapping. */
class InboundMappingIsolationTest {
    @Test
    void computedValuesDoNotChangeWireFieldsOrOtherMappings() throws Exception {
        RouteConfiguration route = route();
        Map<String, Object> wire = new LinkedHashMap<>(Map.of("id", 7));
        CapturingMapping first = mapping("id", "return 10");
        CapturingMapping second = mapping("other", "return id + 1");
        inject(route, wire, first);
        inject(route, wire, second);
        assertEquals(Map.of("id", 7), wire);
        assertEquals(Map.of("id", 10), first.values);
        assertEquals(Map.of("id", 7, "other", 8), second.values);
    }

    @Test
    void failedComputationDoesNotInjectOriginalField() throws Exception {
        RouteConfiguration route = route();
        CapturingMapping mapping = mapping("id", "return missingValue");
        inject(route, new LinkedHashMap<>(Map.of("id", 7)), mapping);
        assertNull(mapping.values);
    }

    private static RouteConfiguration route() throws Exception {
        RouteConfiguration route = new RouteConfiguration();
        route.setName("test");
        Field f = RouteConfiguration.class.getDeclaredField("dataProcessor");
        f.setAccessible(true);
        f.set(route, Proxy.newProxyInstance(InboundMappingIsolationTest.class.getClassLoader(),
                new Class<?>[]{IDataProcessor.class}, (p, m, a) -> null));
        return route;
    }

    private static CapturingMapping mapping(String name, String expression) {
        ComputedField field = new ComputedField();
        field.setField(name);
        field.setExpression(expression);
        field.initialise();
        CapturingMapping mapping = new CapturingMapping();
        AsciiMessageDefinition definition = new AsciiMessageDefinition();
        definition.setId("M");
        mapping.setMessageDefinition(definition);
        mapping.setComputedFields(List.of(field));
        return mapping;
    }

    private static void inject(RouteConfiguration route, Map<String, Object> wire, InboundMessageMapping mapping) throws Exception {
        Method m = RouteConfiguration.class.getDeclaredMethod("performInjection", Instant.class, Map.class, InboundMessageMapping.class);
        m.setAccessible(true);
        m.invoke(route, Instant.now(), wire, mapping);
    }

    private static class CapturingMapping extends InboundMessageMapping {
        Map<String, Object> values;
        @Override public List<ParameterSample> mapParameters(Map<String, Object> decoded, String route, Instant time) {
            values = new LinkedHashMap<>(decoded);
            return List.of();
        }
    }
}
