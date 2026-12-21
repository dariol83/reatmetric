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

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.SocketException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises socket ownership during failed setup and concurrent shutdown. */
class ConnectionOwnershipTest {

    @Test
    void closingDuringTcpConnectClosesTheConnectingSocket() throws Exception {
        CountDownLatch connectStarted = new CountDownLatch(1);
        CountDownLatch socketClosed = new CountDownLatch(1);
        Socket socket = new Socket() {
            @Override
            public void connect(SocketAddress endpoint, int timeout) throws IOException {
                connectStarted.countDown();
                boolean interrupted = false;
                while (true) {
                    try {
                        if (!socketClosed.await(5, TimeUnit.SECONDS)) {
                            throw new IOException("Test socket was not closed");
                        }
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new SocketException("Socket closed during connect");
            }

            @Override
            public synchronized void close() throws IOException {
                super.close();
                socketClosed.countDown();
            }
        };
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration() {
            @Override
            Socket createSocket() {
                return socket;
            }
        };
        connection.setName("connecting-tcp");
        connection.setInit(InitType.ON_DEMAND);
        connection.setRoute(new RouteConfiguration());
        connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
        connection.setRemotePort(1);
        connection.setTimeout(0);
        Thread closer = null;
        try {
            connection.openConnection();
            assertTrue(connectStarted.await(2, TimeUnit.SECONDS));
            closer = Thread.ofPlatform().daemon().start(connection::closeConnection);
            closer.join(1000);
            assertFalse(closer.isAlive(), "close could not cancel the in-progress connect");
            assertTrue(socket.isClosed());
        } finally {
            socket.close();
            if (closer != null) {
                closer.join(2000);
            }
            if (connection.isOpen()) {
                connection.closeConnection();
            }
        }
    }

    @Test
    void failedTcpConnectReleasesTheBoundLocalPort() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        int localPort;
        int remotePort;
        try (ServerSocket local = new ServerSocket(0, 1, loopback);
             ServerSocket remote = new ServerSocket(0, 1, loopback)) {
            localPort = local.getLocalPort();
            remotePort = remote.getLocalPort();
        }
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration();
        connection.setName("failed-tcp");
        connection.setHost(loopback.getHostAddress());
        connection.setLocalPort(localPort);
        connection.setRemotePort(remotePort);
        connection.setTimeout(500);
        connection.setOpen(true);
        Method establish = TcpClientConnectionConfiguration.class.getDeclaredMethod("establishConnection");
        establish.setAccessible(true);
        try {
            for (int attempt = 0; attempt < 3; ++attempt) {
                InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                        () -> establish.invoke(connection));
                assertInstanceOf(java.io.IOException.class, failure.getCause());
                try (ServerSocket rebound = new ServerSocket()) {
                    rebound.bind(new InetSocketAddress(loopback, localPort));
                }
            }
        } finally {
            connection.setOpen(false);
        }
    }

    @Test
    void concurrentCloseCannotReleaseSessionBeforeRouteResetFinishes() throws Exception {
        CountDownLatch firstResetStarted = new CountDownLatch(1);
        CountDownLatch finishFirstReset = new CountDownLatch(1);
        AtomicInteger resetCount = new AtomicInteger();
        RouteConfiguration route = new RouteConfiguration() {
            @Override
            public void notifyConnectionDisconnection() {
                if (resetCount.incrementAndGet() == 1) {
                    firstResetStarted.countDown();
                    try {
                        if (!finishFirstReset.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Timed out waiting to finish route reset");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                super.notifyConnectionDisconnection();
            }
        };
        try (DatagramSocket peer = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            UdpConnectionConfiguration connection = new UdpConnectionConfiguration();
            connection.setName("concurrent-close");
            connection.setInit(InitType.ON_DEMAND);
            connection.setRoute(route);
            connection.setHost(InetAddress.getLoopbackAddress().getHostAddress());
            connection.setRemotePort(peer.getLocalPort());
            AtomicReference<Throwable> closeError = new AtomicReference<>();
            Thread first = null;
            Thread second = null;
            try {
                connection.openConnection();
                assertTrue(connection.waitForActive(1500));
                first = Thread.ofPlatform().daemon().unstarted(connection::closeConnection);
                first.setUncaughtExceptionHandler((thread, error) -> closeError.compareAndSet(null, error));
                first.start();
                assertTrue(firstResetStarted.await(2, TimeUnit.SECONDS));
                CountDownLatch secondStarted = new CountDownLatch(1);
                second = Thread.ofPlatform().daemon().unstarted(() -> {
                    secondStarted.countDown();
                    connection.closeConnection();
                });
                second.setUncaughtExceptionHandler((thread, error) -> closeError.compareAndSet(null, error));
                second.start();
                assertTrue(secondStarted.await(1, TimeUnit.SECONDS));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                while (second.isAlive() && second.getState() != Thread.State.WAITING
                        && second.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                    Thread.onSpinWait();
                }
                assertThrows(IllegalStateException.class, connection::openConnection);
                assertEquals(1, resetCount.get());
            } finally {
                finishFirstReset.countDown();
                if (first != null) {
                    first.join(2000);
                }
                if (second != null) {
                    second.join(2000);
                }
                if (connection.isOpen()) {
                    connection.closeConnection();
                }
            }
            assertNull(closeError.get());
        }
    }
}
