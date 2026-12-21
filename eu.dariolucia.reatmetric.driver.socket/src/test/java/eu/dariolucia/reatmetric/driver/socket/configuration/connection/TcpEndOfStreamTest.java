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

package eu.dariolucia.reatmetric.driver.socket.configuration.connection;

import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.AsciiDelimiterDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.BinaryDelimiterDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.FixedLengthDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.IDecodingStrategy;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.LengthFieldDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that EOF never forwards empty or incomplete TCP frames. */
class TcpEndOfStreamTest {

    @Test
    void disconnectsOnEveryFixedFramePrefix() throws Exception {
        FixedLengthDecoding decoder = new FixedLengthDecoding();
        decoder.setLength(4);
        checkEveryPrefix(decoder, bytes("ABCD"));
    }

    @Test
    void disconnectsOnEveryLengthFieldFramePrefix() throws Exception {
        LengthFieldDecoding decoder = new LengthFieldDecoding();
        decoder.setHeaderNbBytesToSkip(1);
        decoder.setFieldLength(1);
        checkEveryPrefix(decoder, new byte[] {0x7f, 3, 1, 2, 3});
    }

    @Test
    void disconnectsOnEveryAsciiDelimitedFramePrefix() throws Exception {
        AsciiDelimiterDecoding decoder = new AsciiDelimiterDecoding();
        decoder.setDelimiterCharacters("\\r\\n");
        checkEveryPrefix(decoder, bytes("ABC\r\n"));
    }

    @Test
    void disconnectsOnEveryBinaryDelimitedFramePrefix() throws Exception {
        BinaryDelimiterDecoding decoder = new BinaryDelimiterDecoding();
        decoder.setStartSequence(bytes("AB"));
        decoder.setEndSequence(bytes("CD"));
        checkEveryPrefix(decoder, bytes("ABxCD"));
    }

    private void checkEveryPrefix(IDecodingStrategy decoder, byte[] frame) throws Exception {
        for (int prefix = 0; prefix < frame.length; ++prefix) {
            AtomicInteger forwarded = new AtomicInteger();
            CountDownLatch disconnected = new CountDownLatch(1);
            RouteConfiguration route = new RouteConfiguration() {
                @Override
                public void onBinaryMessageReceived(byte[] message, long generation) {
                    forwarded.incrementAndGet();
                }
            };
            try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                server.setSoTimeout(2000);
                TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
                connection.setName("frame-eof");
                connection.setInit(InitType.ON_DEMAND);
                connection.setProtocol(ProtocolType.BINARY);
                connection.setRoute(route);
                connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
                connection.setRemotePort(server.getLocalPort());
                connection.setTimeout(500);
                connection.setDecodingStrategy(decoder);
                connection.setListener((ignored, active) -> {
                    if (!active) {
                        disconnected.countDown();
                    }
                });
                connection.openConnection();
                try (Socket peer = server.accept()) {
                    assertTrue(connection.waitForActive(1500));
                    peer.getOutputStream().write(frame, 0, prefix);
                    peer.shutdownOutput();
                    assertTrue(disconnected.await(1500, TimeUnit.MILLISECONDS), "still active at prefix " + prefix);
                    assertEquals(0, forwarded.get(), "incomplete PDU at prefix " + prefix);
                    assertFalse(connection.isActive());
                } finally {
                    connection.closeConnection();
                }
            }
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
