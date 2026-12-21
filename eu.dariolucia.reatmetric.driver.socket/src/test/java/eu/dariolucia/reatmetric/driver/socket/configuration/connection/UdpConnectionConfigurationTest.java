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

import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import org.junit.jupiter.api.Test;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises UDP binding and datagram exchange through the connection lifecycle. */
class UdpConnectionConfigurationTest {

    @Test
    void bindsExplicitLocalPortAndExchangesDatagrams() throws Exception {
        int localPort;
        try (DatagramSocket reservation = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            localPort = reservation.getLocalPort();
        }
        exchangeDatagrams(localPort);
    }

    @Test
    void bindsEphemeralLocalPortAndExchangesDatagrams() throws Exception {
        exchangeDatagrams(0);
    }

    @Test
    void dropsOversizedDatagramsAndKeepsTheSessionUsable() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (DatagramSocket peer = new DatagramSocket(0, loopback)) {
            peer.setSoTimeout(2000);
            BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
            RouteConfiguration route = new RouteConfiguration() {
                @Override
                public void onBinaryMessageReceived(byte[] message, long generation) {
                    received.add(message);
                }
            };
            UdpConnectionConfiguration connection = new UdpConnectionConfiguration();
            connection.setName("limited-udp");
            connection.setInit(InitType.ON_DEMAND);
            connection.setProtocol(ProtocolType.BINARY);
            connection.setRoute(route);
            connection.setHost(loopback.getHostAddress());
            connection.setRemotePort(peer.getLocalPort());
            connection.setMaxPduSize(4);
            connection.openConnection();
            try {
                assertTrue(connection.waitForActive(1500));
                assertTrue(connection.writeMessage(new byte[] {1}));
                DatagramPacket request = new DatagramPacket(new byte[8], 8);
                peer.receive(request);
                peer.send(new DatagramPacket(new byte[] {1, 2, 3, 4, 5}, 5, loopback, request.getPort()));
                peer.send(new DatagramPacket(new byte[] {6, 7, 8, 9}, 4, loopback, request.getPort()));
                assertArrayEquals(new byte[] {6, 7, 8, 9}, received.poll(2, TimeUnit.SECONDS));
                assertEquals(1, connection.getRejectedPduCount());
                assertTrue(connection.isActive());
            } finally {
                connection.closeConnection();
            }
        }
    }

    private void exchangeDatagrams(int configuredPort) throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (DatagramSocket peer = new DatagramSocket(0, loopback)) {
            peer.setSoTimeout(2000);
            BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
            RouteConfiguration route = new RouteConfiguration() {
                @Override
                public void onBinaryMessageReceived(byte[] message, long generation) {
                    received.add(message);
                }
            };
            route.setName("test-route");
            UdpConnectionConfiguration connection = new UdpConnectionConfiguration();
            connection.setName("test-udp");
            connection.setInit(InitType.ON_DEMAND);
            connection.setProtocol(ProtocolType.BINARY);
            connection.setRoute(route);
            connection.setHost(loopback.getHostAddress());
            connection.setLocalPort(configuredPort);
            connection.setRemotePort(peer.getLocalPort());

            int actualPort = configuredPort;
            try {
                connection.openConnection();
                assertTrue(connection.waitForActive(1500), "UDP connection did not bind");
                byte[] outbound = {1, 2, 3};
                assertTrue(connection.writeMessage(outbound));
                DatagramPacket request = new DatagramPacket(new byte[32], 32);
                peer.receive(request);
                actualPort = request.getPort();
                if (configuredPort != 0) {
                    assertEquals(configuredPort, actualPort);
                } else {
                    assertTrue(actualPort > 0);
                }
                assertArrayEquals(outbound, java.util.Arrays.copyOf(request.getData(), request.getLength()));

                byte[] inbound = {4, 5, 6};
                peer.send(new DatagramPacket(inbound, inbound.length, loopback, actualPort));
                assertArrayEquals(inbound, received.poll(2, TimeUnit.SECONDS));
            } finally {
                // Wake the pre-fix reader so the separate shutdown defect cannot hang this test.
                Thread closer = Thread.ofPlatform().daemon().start(connection::closeConnection);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                while (closer.isAlive() && System.nanoTime() < deadline) {
                    if (!connection.isOpen() && actualPort != 0) {
                        peer.send(new DatagramPacket(new byte[] {0}, 1, loopback, actualPort));
                    }
                    closer.join(20);
                }
                assertFalse(closer.isAlive(), "UDP connection did not close after being woken");
            }
        }
    }
}
