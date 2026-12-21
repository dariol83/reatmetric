package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.common.LongUniqueId;
import eu.dariolucia.reatmetric.api.rawdata.Quality;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.*;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.BinaryMessageDefinition;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Checks binary identification and archived rendering across independent definitions. */
class BinaryDefinitionSelectionTest {
    @Test
    void archivedMessagesUseTheDefinitionIdentifiedFromTheirBytes() {
        Fixture f = new Fixture(false);
        assertEquals("first", f.route.render(raw((byte) 1)).get("schema"));
        assertEquals("second", f.route.render(raw((byte) 2)).get("schema"));
    }

    @Test
    void ambiguousWireMatchesAreRejectedForReceiveAndRendering() throws Exception {
        Fixture f = new Fixture(true);
        assertTrue(f.route.render(raw((byte) 1)).isEmpty());
        Field processor = RouteConfiguration.class.getDeclaredField("dataProcessor");
        processor.setAccessible(true);
        processor.set(f.route, Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{IDataProcessor.class},
                (p, m, a) -> { if(m.getName().equals("forwardRawData")) f.distributed.incrementAndGet();
                    return m.getName().equals("getNextRawDataId") ? new LongUniqueId(1) : null; }));
        Method receive = RouteConfiguration.class.getDeclaredMethod("internalBinaryMessageReceived", byte[].class, Instant.class, long.class);
        receive.setAccessible(true);
        receive.invoke(f.route, new byte[]{1}, Instant.now(), 0L);
        assertEquals(0, f.distributed.get());
    }

    private static RawData raw(byte value) {
        Instant now = Instant.now();
        return new RawData(new LongUniqueId(1), now, "SHARED", "SOCKET", "route", "source",
                Quality.GOOD, null, new byte[]{value}, now, "driver", true, null);
    }

    private static class Fixture {
        final RouteConfiguration route = new RouteConfiguration();
        final AtomicInteger distributed = new AtomicInteger();
        Fixture(boolean ambiguous) {
            BinaryMessageDefinition first = definition("first", 1, false);
            BinaryMessageDefinition second = definition("second", 2, ambiguous);
            InboundMessageMapping a = mapping(first);
            InboundMessageMapping b = mapping(second);
            route.setInboundMessages(List.of(a, b));
            TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
            connection.setProtocol(ProtocolType.BINARY);
            connection.setRoute(route);
            route.initialise(connection);
        }
        private static InboundMessageMapping mapping(BinaryMessageDefinition message) {
            InboundMessageMapping result = new InboundMessageMapping();
            result.setMessageDefinition(message);
            result.setSecondaryId("SHARED");
            return result;
        }
        private static BinaryMessageDefinition definition(String id, int value, boolean acceptAll) {
            BinaryMessageDefinition result = new BinaryMessageDefinition() {
                @Override public String identify(byte[] bytes) { return acceptAll || bytes[0] == value ? "SHARED" : null; }
                @Override public Map<String, Object> decode(String secondary, byte[] bytes) { return Map.of("schema", id); }
            };
            result.setId(id);
            return result;
        }
    }
}
