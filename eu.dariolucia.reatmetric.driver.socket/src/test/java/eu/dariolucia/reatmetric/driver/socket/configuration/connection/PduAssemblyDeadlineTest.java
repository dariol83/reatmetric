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
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that a partial TCP PDU has a finite total assembly time. */
class PduAssemblyDeadlineTest {

    @Test
    void deadlineInterruptsAnIdlePartialFrameEvenWithoutAReadTimeout() throws Exception {
        checkDeadline(0, false);
    }

    @Test
    void deadlineInterruptsAContinuouslyArrivingPartialFrame() throws Exception {
        checkDeadline(500, true);
    }

    private void checkDeadline(int readTimeout, boolean continuous) throws Exception {
        CountDownLatch disconnected = new CountDownLatch(1);
        CountDownLatch delivered = new CountDownLatch(1);
        AtomicInteger forwarded = new AtomicInteger();
        RouteConfiguration route = new RouteConfiguration() {
            @Override
            public void onBinaryMessageReceived(byte[] message, long generation) {
                forwarded.incrementAndGet();
                delivered.countDown();
            }
        };
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
            connection.setName("assembly-deadline");
            connection.setInit(InitType.ON_DEMAND);
            connection.setProtocol(ProtocolType.BINARY);
            connection.setRoute(route);
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(server.getLocalPort());
            connection.setTimeout(readTimeout);
            connection.setPduAssemblyTimeout(200);
            AsciiDelimiterDecoding decoder = new AsciiDelimiterDecoding();
            decoder.setDelimiterCharacters("\\n");
            connection.setDecodingStrategy(decoder);
            connection.setListener((ignored, active) -> {
                if (!active) {
                    disconnected.countDown();
                }
            });
            connection.openConnection();
            try (Socket peer = server.accept()) {
                peer.setTcpNoDelay(true);
                assertTrue(connection.waitForActive(1500));
                peer.getOutputStream().write('A');
                peer.getOutputStream().flush();
                if (continuous) {
                    for (int i = 0; i < 10; ++i) {
                        Thread.sleep(45);
                        if (disconnected.getCount() == 0) {
                            break;
                        }
                        try {
                            peer.getOutputStream().write('A');
                            peer.getOutputStream().flush();
                        } catch (java.io.IOException e) {
                            if (!disconnected.await(1, TimeUnit.SECONDS)) {
                                throw e;
                            }
                            break;
                        }
                    }
                }
                assertTrue(disconnected.await(1500, TimeUnit.MILLISECONDS), "partial PDU exceeded its deadline");
                assertEquals(0, forwarded.get());
                assertEquals(1, connection.getRejectedPduCount());
            } finally {
                connection.closeConnection();
            }
            connection.openConnection();
            try (Socket recoveredPeer = server.accept()) {
                assertTrue(connection.waitForActive(1500));
                recoveredPeer.getOutputStream().write(new byte[] {'O', 'K', '\n'});
                recoveredPeer.getOutputStream().flush();
                assertTrue(delivered.await(1500, TimeUnit.MILLISECONDS));
                assertEquals(1, forwarded.get());
            } finally {
                connection.closeConnection();
            }
        }
    }
}
