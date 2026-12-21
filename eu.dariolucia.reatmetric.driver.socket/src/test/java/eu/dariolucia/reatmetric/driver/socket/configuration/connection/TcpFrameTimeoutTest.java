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

import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Checks that TCP read timeouts cannot discard partially assembled frames. */
class TcpFrameTimeoutTest {

    @Test
    void preservesFixedLengthFrames() throws Exception {
        FixedLengthDecoding strategy = new FixedLengthDecoding();
        strategy.setLength(4);
        checkTimeoutAtEverySplit(strategy, bytes("ABCD"), bytes("WXYZ"));
    }

    @Test
    void preservesLengthFieldFrames() throws Exception {
        LengthFieldDecoding strategy = new LengthFieldDecoding();
        strategy.setHeaderNbBytesToSkip(1);
        strategy.setFieldLength(1);
        checkTimeoutAtEverySplit(strategy, new byte[] {0x7f, 3, 1, 2, 3}, new byte[] {0x7e, 3, 4, 5, 6});
    }

    @Test
    void preservesAsciiDelimitedFrames() throws Exception {
        AsciiDelimiterDecoding strategy = new AsciiDelimiterDecoding();
        strategy.setDelimiterCharacters("\\r\\n");
        checkTimeoutAtEverySplit(strategy, bytes("ABC\r\n"), bytes("DEF\r\n"));
    }

    @Test
    void preservesBinaryDelimitedFrames() throws Exception {
        BinaryDelimiterDecoding strategy = new BinaryDelimiterDecoding();
        strategy.setStartSequence(bytes("AB"));
        strategy.setEndSequence(bytes("CD"));
        checkTimeoutAtEverySplit(strategy, bytes("ABxCD"), bytes("AByCD"));
    }

    private void checkTimeoutAtEverySplit(IDecodingStrategy strategy, byte[] frame, byte[] following) throws Exception {
        BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
        RouteConfiguration route = new RouteConfiguration() {
            @Override
            public void onBinaryMessageReceived(byte[] message, long generation) {
                received.add(message);
            }
        };
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
            connection.setName("frame-timeout");
            connection.setInit(InitType.ON_DEMAND);
            connection.setProtocol(ProtocolType.BINARY);
            connection.setRoute(route);
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(server.getLocalPort());
            connection.setTimeout(40);
            connection.setDecodingStrategy(strategy);
            connection.openConnection();
            try (Socket peer = server.accept()) {
                peer.setTcpNoDelay(true);
                assertTrue(connection.waitForActive(1500));
                OutputStream output = peer.getOutputStream();
                for (int split = 1; split < frame.length; ++split) {
                    output.write(frame, 0, split);
                    output.flush();
                    Thread.sleep(120);
                    output.write(frame, split, frame.length - split);
                    output.write(following);
                    output.flush();
                    assertArrayEquals(frame, received.poll(2, TimeUnit.SECONDS), "frame split at " + split);
                    assertArrayEquals(following, received.poll(2, TimeUnit.SECONDS), "following frame after split " + split);
                }
            } finally {
                connection.closeConnection();
            }
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }
}
