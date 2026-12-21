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
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that every TCP framing strategy enforces the default PDU size bound. */
class PduSizeLimitTest {

    private static final int DEFAULT_LIMIT = 1024 * 1024;

    @Test
    void configuredLimitAcceptsExactSizeAndRejectsTheNextByte() throws Exception {
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        connection.setMaxPduSize(4);
        AsciiDelimiterDecoding decoder = new AsciiDelimiterDecoding();
        decoder.setDelimiterCharacters("\\n");
        assertArrayEquals(new byte[] {'A', 'B', 'C', '\n'},
                decoder.readMessage(new ByteArrayInputStream(new byte[] {'A', 'B', 'C', '\n'}), connection));
        assertThrows(IOException.class, () -> decoder.readMessage(
                new ByteArrayInputStream(new byte[] {'A', 'B', 'C', 'D', '\n'}), connection));
    }

    @Test
    void rejectsOversizedAsciiFrameBeforeReadingTheWholeStream() {
        byte[] frame = new byte[DEFAULT_LIMIT + 10];
        Arrays.fill(frame, (byte) 'A');
        frame[frame.length - 1] = '\n';
        ByteArrayInputStream input = new ByteArrayInputStream(frame);
        AsciiDelimiterDecoding decoder = new AsciiDelimiterDecoding();
        decoder.setDelimiterCharacters("\\n");
        assertThrows(IOException.class, () -> decoder.readMessage(input, new TcpClientConnectionConfiguration()));
        assertTrue(input.available() > 0);
    }

    @Test
    void rejectsOversizedBinaryFrameBeforeReadingTheWholeStream() {
        byte[] frame = new byte[DEFAULT_LIMIT + 10];
        Arrays.fill(frame, (byte) 'A');
        frame[0] = 2;
        frame[frame.length - 1] = 3;
        ByteArrayInputStream input = new ByteArrayInputStream(frame);
        BinaryDelimiterDecoding decoder = new BinaryDelimiterDecoding();
        decoder.setStartSequence(new byte[] {2});
        decoder.setEndSequence(new byte[] {3});
        assertThrows(IOException.class, () -> decoder.readMessage(input, new TcpClientConnectionConfiguration()));
        assertTrue(input.available() > 0);
    }

    @Test
    void rejectsOversizedDeclaredLengthBeforeReadingTheBody() {
        byte[] frame = new byte[DEFAULT_LIMIT + 5];
        frame[1] = 0x10;
        frame[3] = 1;
        ByteArrayInputStream input = new ByteArrayInputStream(frame);
        LengthFieldDecoding decoder = new LengthFieldDecoding();
        decoder.setFieldLength(4);
        assertThrows(IOException.class, () -> decoder.readMessage(input, new TcpClientConnectionConfiguration()));
        assertEquals(frame.length - 4, input.available());
    }

    @Test
    void rejectsOversizedFixedLengthBeforeReading() {
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[DEFAULT_LIMIT + 1]);
        FixedLengthDecoding decoder = new FixedLengthDecoding();
        decoder.setLength(DEFAULT_LIMIT + 1);
        assertThrows(IOException.class, () -> decoder.readMessage(input, new TcpClientConnectionConfiguration()));
        assertEquals(DEFAULT_LIMIT + 1, input.available());
    }
}
