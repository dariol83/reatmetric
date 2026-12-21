package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import static org.junit.jupiter.api.Assertions.*;

/** Checks computed fields do not retain variables or share mutable script state. */
class ComputedFieldIsolationTest {
    @Test
    void missingVariableCannotReusePreviousMessage() throws Exception {
        ComputedField field = field("return value");
        assertEquals(12, field.compute("M", null, Map.of("value", 12)));
        assertThrows(ReatmetricException.class, () -> field.compute("M", null, Map.of()));
    }

    @Test
    void rejectsCollidingNormalizedNames() {
        ComputedField field = field("return a_b");
        assertThrows(ReatmetricException.class, () -> field.compute("M", null, Map.of("a-b", 1, "a b", 2)));
    }

    @Test
    void concurrentCallsUseIndependentBindings() throws Exception {
        ComputedField field = field("def original = value; Thread.sleep(5); return [original, value]");
        try (ExecutorService pool = Executors.newFixedThreadPool(12)) {
            var calls = IntStream.range(0, 100).<Callable<Object>>mapToObj(i ->
                    () -> field.compute("M", null, Map.of("value", i))).toList();
            var results = pool.invokeAll(calls);
            for(int i = 0; i < results.size(); ++i) {
                assertEquals(java.util.List.of(i, i), results.get(i).get());
            }
        }
    }

    private static ComputedField field(String expression) {
        ComputedField field = new ComputedField();
        field.setExpression(expression);
        field.initialise();
        return field;
    }
}
