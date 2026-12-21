package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import org.junit.jupiter.api.Test;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies ordinary telemetry is harmless when no command subscribes to it. */
class UnsubscribedTelemetryTest {
    @Test
    void verificationWithoutSubscribersIsNoOp() throws Exception {
        RouteConfiguration route = new RouteConfiguration();
        Method verify = RouteConfiguration.class.getDeclaredMethod("internalVerifyAcknowledgement", Instant.class,
                String.class, String.class, Map.class, byte[].class, String.class);
        verify.setAccessible(true);
        assertDoesNotThrow(() -> verify.invoke(route, Instant.now(), "TELEMETRY", null, Map.of(), new byte[]{1}, "route"));
        assertDoesNotThrow(() -> verify.invoke(route, Instant.now(), "UNMAPPED", "SUB", Map.of(), new byte[]{1}, "route"));
    }
}
