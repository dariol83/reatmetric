package eu.dariolucia.reatmetric.driver.socket.configuration.message;

import eu.dariolucia.reatmetric.api.value.ValueTypeEnum;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Locale;
import static org.junit.jupiter.api.Assertions.*;

/** Checks protocol numbers have the same representation under deployment locales. */
class ProtocolLocaleTest {
    @Test
    void explicitAndDerivedFormatsIgnoreDefaultLocale() {
        SymbolTypeFormat direct = new SymbolTypeFormat();
        direct.setType(ValueTypeEnum.REAL);
        direct.setFormat("%.1f");
        EncodeTypeFormat format = new EncodeTypeFormat();
        format.setId(ValueTypeEnum.REAL);
        format.setEncodeFormat("%.1f");
        SymbolTypeFormat derived = new SymbolTypeFormat();
        derived.setType(ValueTypeEnum.DERIVED);
        derived.setEncodeTypeFormatList(List.of(format));
        Locale previous = Locale.getDefault();
        try {
            for(Locale locale : List.of(Locale.US, Locale.GERMANY, Locale.ITALY)) {
                Locale.setDefault(locale);
                assertEquals("1.5", direct.encode(1.5));
                assertEquals("1.5", derived.encode(1.5));
            }
        } finally {
            Locale.setDefault(previous);
        }
    }
}
