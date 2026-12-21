package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** Checks activity lookup selects only uniquely mapped activity-driven commands. */
class ActivityMappingSelectionTest {
    @Test
    void periodicMappingCannotShadowActivity() throws Exception {
        OutboundMessageMapping periodic = mapping(OutboundMessageType.PERIODIC, 4);
        OutboundMessageMapping activity = mapping(OutboundMessageType.ACTIVITY_DRIVEN, 4);
        RouteConfiguration route = route(List.of(periodic, activity), 2);
        route.initialise(new TcpClientConnectionConfiguration());
        Method lookup = RouteConfiguration.class.getDeclaredMethod("getOutboundMessageFor", IActivityHandler.ActivityInvocation.class);
        lookup.setAccessible(true);
        var invocation = new IActivityHandler.ActivityInvocation(new LongUniqueId(1), 6, Instant.now(), null,
                "type", Map.of(), Map.of(), "route", "test");
        assertSame(activity, lookup.invoke(route, invocation));
    }

    @Test
    void duplicateActivityIdsAndOverflowAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> route(List.of(mapping(OutboundMessageType.ACTIVITY_DRIVEN, 1),
                mapping(OutboundMessageType.ACTIVITY_DRIVEN, 1)), 0).initialise(new TcpClientConnectionConfiguration()));
        assertThrows(IllegalArgumentException.class, () -> route(List.of(mapping(OutboundMessageType.ACTIVITY_DRIVEN,
                Integer.MAX_VALUE)), 1).initialise(new TcpClientConnectionConfiguration()));
    }

    private static OutboundMessageMapping mapping(OutboundMessageType type, int entity) {
        OutboundMessageMapping mapping = new OutboundMessageMapping();
        mapping.setType(type);
        mapping.setEntity(entity);
        return mapping;
    }

    private static RouteConfiguration route(List<OutboundMessageMapping> mappings, int offset) {
        RouteConfiguration route = new RouteConfiguration();
        route.setOutboundMessages(mappings);
        route.setEntityOffset(offset);
        return route;
    }
}
