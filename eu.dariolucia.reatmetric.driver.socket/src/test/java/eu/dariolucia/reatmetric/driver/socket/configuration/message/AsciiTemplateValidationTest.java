package eu.dariolucia.reatmetric.driver.socket.configuration.message;

import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

/** Verifies that ASCII identification and decoding consume the entire template. */
class AsciiTemplateValidationTest {
    @Test
    void requiresExactLiteralPrefixAndSuffix() throws Exception {
        AsciiMessageDefinition definition = definition("A=${{x}}$;");
        assertEquals("M", definition.identify("A=7;"));
        assertEquals(Map.of("x", "7"), definition.decode(null, "A=7;"));
        for(String invalid : List.of("XA=7;", "XX7;", "A=7;X", "A=7")) {
            assertNull(definition.identify(invalid), invalid);
            assertThrows(ReatmetricException.class, () -> definition.decode(null, invalid));
        }
        assertEquals(Map.of("x", ""), definition.decode(null, "A=;"));
    }

    @Test
    void rejectsAdjacentFields() {
        assertThrows(IllegalArgumentException.class, () -> definition("${{x}}$${{y}}$"));
    }

    @Test
    void literalOnlyTemplateRequiresExactMatch() throws Exception {
        AsciiMessageDefinition definition = definition("HELLO");
        assertEquals("M", definition.identify("HELLO"));
        assertEquals(Map.of(), definition.decode(null, "HELLO"));
        assertNull(definition.identify("XHELLO"));
        assertThrows(ReatmetricException.class, () -> definition.decode(null, "HELLOX"));
    }

    private static AsciiMessageDefinition definition(String template) {
        SymbolTypeFormat x = new SymbolTypeFormat() {
            @Override public Object decode(String value) { return value; }
        };
        x.setName("x");
        SymbolTypeFormat y = new SymbolTypeFormat();
        y.setName("y");
        AsciiMessageDefinition definition = new AsciiMessageDefinition();
        definition.setId("M");
        definition.setSymbols(List.of(x, y));
        definition.setTemplate(template);
        definition.initialise();
        return definition;
    }
}
