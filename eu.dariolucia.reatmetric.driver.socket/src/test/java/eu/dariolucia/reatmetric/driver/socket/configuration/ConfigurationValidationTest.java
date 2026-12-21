package eu.dariolucia.reatmetric.driver.socket.configuration;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Checks invalid configurations fail during load, before resources can start. */
class ConfigurationValidationTest {
    private static final String PREFIX = "<s:socket xmlns:s='http://dariolucia.eu/reatmetric/driver/socket' name='test'>";
    private static final String CONNECTION = "<tcp name='c' source='s' protocol='ASCII' host='localhost' local-port='0' remote-port='1'><asciiDelimiterDecoding><delimiter>;</delimiter></asciiDelimiterDecoding><route name='r'/></tcp>";
    private static final String MESSAGES = "<messages><ascii id='M'><template>hello</template></ascii></messages>";

    @Test
    void invalidConfigurationIsReportedAsIoFailure() {
        List<String> invalid = List.of(
                "<connections>" + CONNECTION + "</connections>",
                "<connections>" + CONNECTION.replace("<route name='r'/>", "") + "</connections>" + MESSAGES,
                "<connections>" + CONNECTION.replace("<asciiDelimiterDecoding><delimiter>;</delimiter></asciiDelimiterDecoding>", "<datagramDecoding/>") + "</connections>" + MESSAGES,
                "<connections>" + CONNECTION.replace("<route name='r'/>", "<route name='r' queue-capacity='0'/>") + "</connections>" + MESSAGES,
                "<connections>" + CONNECTION + CONNECTION.replace("name='c'", "name='c2'") + "</connections>" + MESSAGES,
                "<connections>" + CONNECTION.replace("<route name='r'/>", "<route name='r'><outbound id='p' message='M' type='PERIODIC' period='0'/></route>") + "</connections>" + MESSAGES);
        for(String body : invalid) {
            assertThrows(IOException.class, () -> load(body), body);
        }
    }

    @Test
    void minimalValidConfigurationLoads() throws Exception {
        assertNotNull(load("<connections>" + CONNECTION + "</connections>" + MESSAGES));
    }

    private static SocketConfiguration load(String body) throws IOException {
        return SocketConfiguration.load(new ByteArrayInputStream((PREFIX + body + "</s:socket>").getBytes(StandardCharsets.UTF_8)));
    }
}
