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

import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.logging.StreamHandler;

import static org.junit.jupiter.api.Assertions.*;

/** Verifies that an idle UDP receive is interrupted by connection shutdown. */
class UdpShutdownTest {

    @Test
    void closesAndReopensWithoutReceiveTimeout() throws Exception {
        closeAndReopen(0);
    }

    @Test
    void closesAndReopensWithReceiveTimeout() throws Exception {
        closeAndReopen(100);
    }

    @Test
    void refusesToReopenWhileAReaderFailsToStop() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AbstractConnectionConfiguration connection = new AbstractConnectionConfiguration() {
            @Override
            public ConnectionType getType() {
                return ConnectionType.UDP;
            }

            @Override
            protected void connectionLoop() {
                started.countDown();
                boolean interrupted = false;
                while (true) {
                    try {
                        release.await();
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override
            public boolean writeMessage(byte[] message) {
                return false;
            }
        };
        connection.setName("stuck-reader");
        connection.setInit(InitType.ON_DEMAND);
        connection.setRoute(new RouteConfiguration());
        connection.openConnection();
        try {
            assertTrue(started.await(1, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(8),
                    () -> assertThrows(IllegalStateException.class, connection::closeConnection));
            assertThrows(IllegalStateException.class, connection::openConnection);
        } finally {
            release.countDown();
            connection.closeConnection();
        }
        assertDoesNotThrow(connection::openConnection);
        connection.closeConnection();
    }

    private void closeAndReopen(int timeout) throws Exception {
        Logger logger = Logger.getLogger(UdpConnectionConfiguration.class.getName());
        AtomicReference<LogRecord> warning = new AtomicReference<>();
        Handler handler = new StreamHandler(OutputStream.nullOutputStream(), new SimpleFormatter()) {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.WARNING.intValue()) {
                    warning.compareAndSet(null, record);
                }
            }

        };
        logger.addHandler(handler);
        try (DatagramSocket peer = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            UdpConnectionConfiguration connection = new UdpConnectionConfiguration();
            connection.setName("idle-udp");
            connection.setInit(InitType.ON_DEMAND);
            connection.setRoute(new RouteConfiguration());
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(peer.getLocalPort());
            connection.setTimeout(timeout);
            DatagramSocket firstSocket = null;
            DatagramSocket secondSocket = null;
            Thread closer = null;
            try {
                connection.openConnection();
                assertTrue(connection.waitForActive(1500));
                firstSocket = socketOf(connection);
                int actualTimeout = firstSocket.getSoTimeout();
                // Give the reader an opportunity to block on the quiet peer.
                Thread.sleep(100);
                closer = Thread.ofPlatform().daemon().start(connection::closeConnection);
                closer.join(TimeUnit.SECONDS.toMillis(1));
                assertFalse(closer.isAlive(), "close blocked on UDP receive");
                assertFalse(connection.isActive());
                assertEquals(timeout, actualTimeout);
                assertNull(warning.get(), "intentional close logged a transport failure");

                connection.openConnection();
                assertTrue(connection.waitForActive(1500), "UDP connection did not reopen");
                secondSocket = socketOf(connection);
                assertNotSame(firstSocket, secondSocket);
                closer = Thread.ofPlatform().daemon().start(connection::closeConnection);
                closer.join(TimeUnit.SECONDS.toMillis(1));
                assertFalse(closer.isAlive(), "reopened UDP connection did not close");
                assertFalse(connection.isActive());
                assertNull(warning.get(), "intentional close logged a transport failure");
            } finally {
                // Also releases the reader when running the regression against the broken implementation.
                if (firstSocket != null) {
                    firstSocket.close();
                }
                if (secondSocket != null) {
                    secondSocket.close();
                }
                if (closer != null) {
                    closer.join(TimeUnit.SECONDS.toMillis(2));
                }
                if (connection.isOpen()) {
                    connection.closeConnection();
                }
            }
        } finally {
            logger.removeHandler(handler);
            handler.close();
        }
    }

    private DatagramSocket socketOf(UdpConnectionConfiguration connection) throws Exception {
        Field socketField = UdpConnectionConfiguration.class.getDeclaredField("socket");
        socketField.setAccessible(true);
        return (DatagramSocket) socketField.get(connection);
    }
}
