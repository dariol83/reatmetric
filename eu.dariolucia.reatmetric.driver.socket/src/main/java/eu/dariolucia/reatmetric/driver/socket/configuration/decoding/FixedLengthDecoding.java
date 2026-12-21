/*
 * Copyright (c)  2023 Dario Lucia (https://www.dariolucia.eu)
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
 *
 */

package eu.dariolucia.reatmetric.driver.socket.configuration.decoding;

import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlAttribute;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

/**
 * This decoder reads a fixed number of bytes from the underlying channel.
 */
@XmlAccessorType(XmlAccessType.FIELD)
public class FixedLengthDecoding implements IDecodingStrategy {

    @XmlAttribute(required = true)
    private int length;

    public int getLength() {
        return length;
    }

    public void setLength(int length) {
        this.length = length;
    }

    @Override
    public byte[] readMessage(InputStream is, AbstractConnectionConfiguration configuration) throws IOException {
        if(length <= 0) {
            throw new IOException("Fixed frame length must be positive");
        }
        PduSizeLimit.check(configuration, length);
        byte[] data = is.readNBytes(length);
        if(data.length == 0) {
            throw new EOFException("End of stream");
        }
        if(data.length != length) {
            throw new IOException("Incomplete fixed-length PDU: expected " + length + " bytes, received " + data.length);
        }
        return data;
    }
}
