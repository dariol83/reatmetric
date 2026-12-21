/*
 * Copyright (c) 2026 Dario Lucia (https://www.dariolucia.eu)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *           http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package eu.dariolucia.reatmetric.driver.socket.configuration.decoding;

import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Checks overlapping delimiter prefixes against independent string searches. */
class DelimiterOverlapTest {

    @Test
    void asciiDelimitersMatchTheFirstOccurrenceForOverlappingPrefixes() throws Exception {
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        for (String delimiter : new String[] {"AB", "AAB", "ABAB"}) {
            for (int pattern = 0; pattern < 64; ++pattern) {
                StringBuilder prefix = new StringBuilder();
                for (int bit = 0; bit < 6; ++bit) {
                    prefix.append((pattern & (1 << bit)) == 0 ? 'A' : 'B');
                }
                String input = prefix + delimiter + "Z" + delimiter;
                AsciiDelimiterDecoding decoder = new AsciiDelimiterDecoding();
                decoder.setDelimiterCharacters(delimiter);
                ByteArrayInputStream stream = new ByteArrayInputStream(bytes(input));
                int position = 0;
                while (position < input.length()) {
                    int end = input.indexOf(delimiter, position) + delimiter.length();
                    assertTrue(end >= delimiter.length(), "test input must end with a delimiter");
                    assertArrayEquals(bytes(input.substring(position, end)), decoder.readMessage(stream, connection),
                            "delimiter " + delimiter + " in " + input);
                    position = end;
                }
            }
        }
    }

    @Test
    void binaryStartPrefixOverlapRetainsOnlyTheMatchingStart() throws Exception {
        BinaryDelimiterDecoding decoder = new BinaryDelimiterDecoding();
        decoder.setStartSequence(bytes("AB"));
        decoder.setEndSequence(bytes("CD"));
        ByteArrayInputStream stream = new ByteArrayInputStream(bytes("AABXCDABYCD"));
        assertArrayEquals(bytes("ABXCD"), decoder.readMessage(stream, null));
        assertArrayEquals(bytes("ABYCD"), decoder.readMessage(stream, null));
    }

    @Test
    void binaryEndPrefixOverlapEndsAtTheFirstMatch() throws Exception {
        BinaryDelimiterDecoding decoder = new BinaryDelimiterDecoding();
        decoder.setStartSequence(bytes("<"));
        decoder.setEndSequence(bytes("AAB"));
        ByteArrayInputStream stream = new ByteArrayInputStream(bytes("<AAAB<XAAB"));
        assertArrayEquals(bytes("<AAAB"), decoder.readMessage(stream, null));
        assertArrayEquals(bytes("<XAAB"), decoder.readMessage(stream, null));
    }

    @Test
    void emptyDelimitersAreRejected() {
        AsciiDelimiterDecoding ascii = new AsciiDelimiterDecoding();
        ascii.setDelimiterCharacters("");
        assertThrows(IOException.class, () -> ascii.readMessage(new ByteArrayInputStream(bytes("A")),
                new TcpClientConnectionConfiguration()));
        BinaryDelimiterDecoding binary = new BinaryDelimiterDecoding();
        binary.setStartSequence(new byte[0]);
        binary.setEndSequence(bytes("Z"));
        assertThrows(IOException.class, () -> binary.readMessage(new ByteArrayInputStream(bytes("A")), null));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
