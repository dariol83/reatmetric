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

import org.junit.jupiter.api.Test;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.FixedLengthDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.ServerSocket;
import java.net.InetAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that a stalled TCP write is cancelled at its configured deadline. */
class TcpWriteDeadlineTest {

    @Test
    void sendsNormallyBeforeTheDeadline() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(2000);
            TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
            connection.setName("write-test");
            connection.setInit(InitType.ON_DEMAND);
            connection.setRoute(new RouteConfiguration());
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(server.getLocalPort());
            connection.setWriteTimeout(1000);
            FixedLengthDecoding decoder = new FixedLengthDecoding();
            decoder.setLength(1);
            connection.setDecodingStrategy(decoder);
            connection.openConnection();
            try (Socket peer = server.accept()) {
                peer.setSoTimeout(2000);
                assertTrue(connection.waitForActive(1500));
                assertTrue(connection.writeMessage(new byte[] {1, 2, 3}));
                assertArrayEquals(new byte[] {1, 2, 3}, peer.getInputStream().readNBytes(3));
            } finally {
                connection.closeConnection();
            }
        }
    }

    @Test
    void stalledWriteClosesItsSessionAndReturns() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OutputStream blocked = new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("write interrupted", e);
                }
            }
        };
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        connection.setWriteTimeout(150);
        connection.setOpen(true);
        connection.setActive(true);
        Socket socket = new Socket();
        setField(connection, "socket", socket);
        setField(connection, "outputStream", blocked);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = Thread.ofPlatform().daemon().start(() -> {
            try {
                connection.writeMessage(new byte[] {1});
            } catch (Throwable e) {
                failure.set(e);
            }
        });
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            writer.join(1000);
            assertFalse(writer.isAlive(), "TCP write ignored its deadline");
            assertInstanceOf(SocketTimeoutException.class, failure.get());
            assertTrue(socket.isClosed());
        } finally {
            release.countDown();
            writer.join(2000);
            connection.setOpen(false);
        }
    }

    private static void setField(TcpClientConnectionConfiguration connection, String name, Object value) throws Exception {
        Field field = TcpClientConnectionConfiguration.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(connection, value);
    }
}
