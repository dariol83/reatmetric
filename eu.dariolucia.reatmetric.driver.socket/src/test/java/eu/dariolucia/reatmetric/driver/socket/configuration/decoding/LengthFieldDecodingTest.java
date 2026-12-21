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

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** Checks unsigned length extraction, arithmetic bounds and empty bodies. */
class LengthFieldDecodingTest {

    @Test
    void acceptsAHeaderOnlyPdu() throws Exception {
        LengthFieldDecoding decoder = decoder(1, true);
        assertArrayEquals(new byte[] {0}, decoder.readMessage(stream(0), null));
    }

    @Test
    void rejectsLengthsThatWouldNarrowOrOverflow() {
        LengthFieldDecoding decoder = decoder(8, true);
        ByteArrayInputStream tooLarge = stream(0, 0, 0, 1, 0, 0, 0, 1, 42);
        assertThrows(IOException.class, () -> decoder.readMessage(tooLarge, null));
        assertEquals(1, tooLarge.available(), "body must not be consumed for an invalid length");

        decoder.setFieldValueOffset(1);
        assertThrows(IOException.class, () -> decoder.readMessage(stream(0x7f, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff), null));
        decoder.setFieldValueOffset(-1);
        assertThrows(IOException.class, () -> decoder.readMessage(stream(0, 0, 0, 0, 0, 0, 0, 0), null));
    }

    @Test
    void shiftsAnUnsignedEightByteField() throws Exception {
        LengthFieldDecoding decoder = decoder(8, true);
        decoder.setFieldRightShift(63);
        byte[] frame = {(byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 42};
        assertArrayEquals(frame, decoder.readMessage(new ByteArrayInputStream(frame), null));
    }

    @Test
    void supportsAllFieldWidthsAndEndiannesses() throws Exception {
        for (int width = 1; width <= 8; ++width) {
            for (boolean bigEndian : new boolean[] {true, false}) {
                byte[] frame = new byte[width + 3];
                frame[bigEndian ? width - 1 : 0] = 3;
                Arrays.fill(frame, width, frame.length, (byte) 9);
                assertArrayEquals(frame, decoder(width, bigEndian).readMessage(new ByteArrayInputStream(frame), null),
                        "width " + width + ", big endian " + bigEndian);
            }
        }
    }

    @Test
    void appliesMaskOffsetAndIncludedHeaderLengths() throws Exception {
        LengthFieldDecoding masked = decoder(1, true);
        masked.setFieldMask(0x0f);
        masked.setFieldRightShift(1);
        masked.setFieldValueOffset(-1);
        assertArrayEquals(new byte[] {(byte) 0xd6, 1, 2}, masked.readMessage(stream(0xd6, 1, 2), null));

        LengthFieldDecoding included = decoder(2, true);
        included.setHeaderNbBytesToSkip(2);
        included.setConsiderSkippedBytes(true);
        included.setConsiderFieldLength(true);
        assertArrayEquals(new byte[] {1, 2, 0, 6, 3, 4}, included.readMessage(stream(1, 2, 0, 6, 3, 4), null));
    }

    @Test
    void rejectsInvalidWidthsShiftsAndHeaderSizes() {
        for (int width : new int[] {0, 9}) {
            LengthFieldDecoding decoder = decoder(width, true);
            assertThrows(IOException.class, () -> decoder.readMessage(stream(0, 0, 0, 0, 0, 0, 0, 0, 1, 42), null));
        }
        for (int shift : new int[] {-1, 64}) {
            LengthFieldDecoding decoder = decoder(1, true);
            decoder.setFieldRightShift(shift);
            assertThrows(IOException.class, () -> decoder.readMessage(stream(1, 42), null));
        }
        LengthFieldDecoding decoder = decoder(1, true);
        decoder.setHeaderNbBytesToSkip(-1);
        assertThrows(IOException.class, () -> decoder.readMessage(stream(1, 42), null));
    }

    private static LengthFieldDecoding decoder(int width, boolean bigEndian) {
        LengthFieldDecoding decoder = new LengthFieldDecoding();
        decoder.setFieldLength(width);
        decoder.setBigEndian(bigEndian);
        return decoder;
    }

    private static ByteArrayInputStream stream(int... values) {
        byte[] bytes = new byte[values.length];
        for (int i = 0; i < values.length; ++i) {
            bytes[i] = (byte) values[i];
        }
        return new ByteArrayInputStream(bytes);
    }
}
