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

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;

@XmlAccessorType(XmlAccessType.FIELD)
public class LengthFieldDecoding implements IDecodingStrategy {

    @XmlAttribute(name="header-nb-bytes-to-skip")
    private int headerNbBytesToSkip = 0; // in bytes

    @XmlAttribute(name="field-length", required = true)
    private int fieldLength = 0; // in bytes, max is 8

    // Endianness of the length field
    @XmlAttribute(name="big-endian")
    private boolean bigEndian = true;

    @XmlAttribute(name="field-mask")
    private long fieldMask = 0xFFFFFFFFFFFFFFFFL;

    @XmlAttribute(name="field-right-shift")
    private int fieldRightShift = 0;

    @XmlAttribute(name="field-value-offset")
    private int fieldValueOffset = 0;

    // If true, then the derived length considers also the skipped bytes, which must be then removed to complete the
    // reading of the message
    @XmlAttribute(name="consider-skipped-bytes")
    private boolean considerSkippedBytes = false;

    // If true, then the derived length considers also the field length, whose length must be then removed to complete the
    // reading of the message
    @XmlAttribute(name="consider-field-length")
    private boolean considerFieldLength = false;

    public int getHeaderNbBytesToSkip() {
        return headerNbBytesToSkip;
    }

    public void setHeaderNbBytesToSkip(int headerNbBytesToSkip) {
        this.headerNbBytesToSkip = headerNbBytesToSkip;
    }

    public int getFieldLength() {
        return fieldLength;
    }

    public void setFieldLength(int fieldLength) {
        this.fieldLength = fieldLength;
    }

    public boolean isBigEndian() {
        return bigEndian;
    }

    public void setBigEndian(boolean bigEndian) {
        this.bigEndian = bigEndian;
    }

    public long getFieldMask() {
        return fieldMask;
    }

    public void setFieldMask(long fieldMask) {
        this.fieldMask = fieldMask;
    }

    public int getFieldRightShift() {
        return fieldRightShift;
    }

    public void setFieldRightShift(int fieldRightShift) {
        this.fieldRightShift = fieldRightShift;
    }

    public int getFieldValueOffset() {
        return fieldValueOffset;
    }

    public void setFieldValueOffset(int fieldValueOffset) {
        this.fieldValueOffset = fieldValueOffset;
    }

    public boolean isConsiderSkippedBytes() {
        return considerSkippedBytes;
    }

    public void setConsiderSkippedBytes(boolean considerSkippedBytes) {
        this.considerSkippedBytes = considerSkippedBytes;
    }

    public boolean isConsiderFieldLength() {
        return considerFieldLength;
    }

    public void setConsiderFieldLength(boolean considerFieldLength) {
        this.considerFieldLength = considerFieldLength;
    }

    @Override
    public byte[] readMessage(InputStream is, AbstractConnectionConfiguration configuration) throws IOException {
        if(this.headerNbBytesToSkip < 0 || this.fieldLength < 1 || this.fieldLength > 8
                || this.fieldRightShift < 0 || this.fieldRightShift > 63) {
            throw new IOException("Invalid length-field configuration");
        }
        PduSizeLimit.check(configuration, (long) this.headerNbBytesToSkip + this.fieldLength);
        ByteArrayOutputStream buff = new ByteArrayOutputStream();
        // Read (and skip) the headerNbBytesToSkip bytes, if > 0
        if(this.headerNbBytesToSkip > 0) {
            byte[] skipBytes = is.readNBytes(this.headerNbBytesToSkip);
            if (skipBytes.length == 0) {
                throw new EOFException("End of stream before the header");
            }
            if (skipBytes.length != this.headerNbBytesToSkip) {
                throw new IOException("Incomplete header bytes");
            }
            buff.write(skipBytes);
        }
        // Read fieldLength bytes
        byte[] lengthField = is.readNBytes(this.fieldLength);
        if(lengthField.length == 0) {
            if(buff.size() == 0) {
                throw new EOFException("End of stream before the length field");
            }
            throw new IOException("Incomplete PDU: missing length field");
        }
        if(lengthField.length != this.fieldLength) {
            throw new IOException("Incomplete length field");
        }
        buff.write(lengthField);
        // Depending on the endianness, compute the number
        long lengthValue = 0;
        if(bigEndian) {
            // Big Endian
            for(int i = 0; i < lengthField.length; ++i) {
                lengthValue |= (lengthField[i] & 0x000000FF);
                if(i != lengthField.length - 1) {
                    lengthValue <<= 8;
                }
            }
        } else {
            // Little Endian
            for(int i = lengthField.length - 1; i >= 0; --i) {
                lengthValue |= (lengthField[i] & 0x000000FF);
                if(i != 0) {
                    lengthValue <<= 8;
                }
            }
        }
        // Apply mask
        lengthValue &= this.fieldMask;
        // Apply right shift
        lengthValue >>>= this.fieldRightShift;
        // A negative long here represents an unsigned value above Long.MAX_VALUE.
        if(lengthValue < 0) {
            throw new IOException("Length field exceeds the supported PDU size");
        }
        long adjustment = (long) this.fieldValueOffset
                - (this.considerSkippedBytes ? this.headerNbBytesToSkip : 0L)
                - (this.considerFieldLength ? this.fieldLength : 0L);
        try {
            lengthValue = Math.addExact(lengthValue, adjustment);
        } catch (ArithmeticException e) {
            throw new IOException("Length-field arithmetic overflow", e);
        }
        long headerLength = (long) this.headerNbBytesToSkip + this.fieldLength;
        if(lengthValue < 0 || lengthValue > Integer.MAX_VALUE - headerLength) {
            throw new IOException("Invalid or unsupported PDU length: " + lengthValue);
        }
        PduSizeLimit.check(configuration, headerLength + lengthValue);
        // Read the message
        byte[] restOfMessage = is.readNBytes((int) lengthValue);
        if(restOfMessage.length != lengthValue) {
            throw new IOException("Incomplete PDU body: expected " + lengthValue + " bytes, received " + restOfMessage.length);
        }
        buff.write(restOfMessage);
        // Return the message
        return buff.toByteArray();
    }
}
