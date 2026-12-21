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

package eu.dariolucia.reatmetric.driver.socket.configuration.connection;

import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.PduLimitException;
import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlAttribute;
import jakarta.xml.bind.annotation.XmlTransient;

import java.io.FilterInputStream;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

@XmlAccessorType(XmlAccessType.FIELD)
public class TcpClientConnectionConfiguration extends AbstractConnectionConfiguration {

    private static final Logger LOG = Logger.getLogger(TcpClientConnectionConfiguration.class.getName());

    @XmlAttribute(name = "tcp-keep-alive")
    private boolean tcpKeepAlive = false;

    @XmlAttribute(name = "tcp-no-delay")
    private boolean tcpNoDelay = false;

    @Override
    public ConnectionType getType() {
        return ConnectionType.TCP;
    }
    
    public boolean isTcpKeepAlive() {
        return tcpKeepAlive;
    }

    public void setTcpKeepAlive(boolean tcpKeepAlive) {
        this.tcpKeepAlive = tcpKeepAlive;
    }

    public boolean isTcpNoDelay() {
        return tcpNoDelay;
    }

    public void setTcpNoDelay(boolean tcpNoDelay) {
        this.tcpNoDelay = tcpNoDelay;
    }

    /* ***************************************************************
     * Channel operations
     * ***************************************************************/

    @XmlTransient
    private volatile Socket socket;
    @XmlTransient
    private volatile InputStream inputStream;
    @XmlTransient
    private volatile OutputStream outputStream;

    @Override
    protected synchronized void setOpen(boolean running) {
        super.setOpen(running);
        Socket theSocket = this.socket;
        if(!running &&  theSocket != null) {
            try {
                theSocket.close();
            } catch (IOException e) {
                LOG.log(Level.FINE, "Cannot close TCP socket during shutdown", e);
            }
        }
    }

    @Override
    protected void connectionLoop() {
        boolean suppressFailure = false;
        while(isOpen()) {
            try {
                establishConnection();
                // Reset suppression of error messages
                suppressFailure = false;
                try {
                    readAndForward();
                } catch (Exception e) {
                    if(isOpen()) {
                        if(e instanceof PduLimitException) {
                            recordRejectedPdu();
                        }
                        Level level = e instanceof EOFException ? Level.FINE : Level.WARNING;
                        LOG.log(level, String.format("%s: error while reading from connection to %s:%d: %s", getName(), getHost(), getRemotePort(), e.getMessage()), e);
                    }
                    // Cleanup
                    cleanup();
                    // Wait and retry (hardcoded for now)
                    if(isOpen()) {
                        try {
                            Thread.sleep(5000);
                        } catch (InterruptedException ex) {
                            // Ignore
                        }
                    }
                }
            } catch (Exception e) {
                if(isOpen() && !suppressFailure) {
                    LOG.log(Level.WARNING, String.format("%s: cannot establish connection to %s:%d: %s", getName(), getHost(), getRemotePort(), e.getMessage()), e);
                    // Suppress failure, avoid spamming
                    suppressFailure = true;
                }
                // Wait and retry (hardcoded for now)
                if(isOpen()) {
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ex) {
                        // Ignore
                    }
                }
            }
        }
        cleanup();
    }

    private void readAndForward() throws IOException {
        // If you are here, it means that the socket exists
        InputStream is = this.inputStream;
        if(is == null) {
            throw new IOException("No input stream from socket");
        }
        try {
            long generation = getSessionGeneration();
            // Read the message
            byte[] message = getDecodingStrategy().readMessage(
                    new FrameInputStream(is, this.socket, getTimeout(), getPduAssemblyTimeout()), this);
            // At this stage, whatever other exception you might have, it is not related to the connection, so log and go ahead
            forwardToRoute(message, generation);
        } catch (SocketTimeoutException e) {
            // Just return, this method will be immediately called again, in case the reading must go on
        } catch (IOException e) {
            if(isOpen()) {
                // If you are trying to close the connection, do not raise the exception
                throw e;
            }
        }
        // If you have any other exception, then it is bad and the connection will be cleared
    }

    private static final class FrameInputStream extends FilterInputStream {

        private boolean started;
        private final Socket socket;
        private final int idleTimeout;
        private final long assemblyTimeoutNanos;
        private long deadline;
        private int currentTimeout = -1;

        private FrameInputStream(InputStream input, Socket socket, int idleTimeout, int assemblyTimeout) {
            super(input);
            this.socket = socket;
            this.idleTimeout = idleTimeout;
            this.assemblyTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(assemblyTimeout);
        }

        @Override
        public int read() throws IOException {
            while(true) {
                prepareRead();
                try {
                    int value = in.read();
                    recordRead(value >= 0 ? 1 : 0);
                    return value;
                } catch (SocketTimeoutException e) {
                    if(!started) {
                        throw e;
                    }
                }
            }
        }

        @Override
        public int read(byte[] data, int offset, int length) throws IOException {
            while(true) {
                prepareRead();
                try {
                    int count = in.read(data, offset, length);
                    recordRead(count);
                    return count;
                } catch (SocketTimeoutException e) {
                    if(!started) {
                        throw e;
                    }
                }
            }
        }

        private void prepareRead() throws IOException {
            int effectiveTimeout = idleTimeout;
            if(started) {
                long remaining = deadline - System.nanoTime();
                if(remaining <= 0) {
                    throw new PduLimitException("PDU assembly deadline exceeded");
                }
                long remainingMillis = 1 + (remaining - 1) / 1_000_000;
                effectiveTimeout = (int) Math.min(Integer.MAX_VALUE,
                        idleTimeout == 0 ? remainingMillis : Math.min(idleTimeout, remainingMillis));
            }
            if(currentTimeout != effectiveTimeout) {
                socket.setSoTimeout(effectiveTimeout);
                currentTimeout = effectiveTimeout;
            }
        }

        private void recordRead(int count) throws PduLimitException {
            if(count > 0) {
                long now = System.nanoTime();
                if(!started) {
                    started = true;
                    deadline = now + assemblyTimeoutNanos;
                } else if(deadline - now <= 0) {
                    throw new PduLimitException("PDU assembly deadline exceeded");
                }
            }
        }
    }

    private void establishConnection() throws IOException {
        // If there is no socket
        if(this.socket == null) {
            Socket s = createSocket();
            synchronized (this) {
                if(!isOpen()) {
                    s.close();
                    throw new IOException("Connection closed during socket setup");
                }
                // Publish before connect so that shutdown can cancel the blocking operation.
                this.socket = s;
            }
            try {
                if (getLocalPort() != 0) {
                    s.bind(new InetSocketAddress(getLocalPort()));
                }
                s.setSoTimeout(getTimeout());
                s.setKeepAlive(isTcpKeepAlive());
                s.setTcpNoDelay(isTcpNoDelay());
                if (getTxBuffer() > 0) {
                    s.setSendBufferSize(getTxBuffer());
                }
                if (getRxBuffer() > 0) {
                    s.setReceiveBufferSize(getRxBuffer());
                }
                s.connect(new InetSocketAddress(getHost(), getRemotePort()), getTimeout());
                this.inputStream = new BufferedInputStream(s.getInputStream());
                this.outputStream = s.getOutputStream();
                setActive(true);
            } catch (IOException | RuntimeException e) {
                cleanup();
                throw e;
            }
        }
    }

    Socket createSocket() throws IOException {
        return new Socket();
    }

    private void cleanup() {
        // Clean-up
        if(this.inputStream != null) {
            try {
                this.socket.shutdownInput();
                this.inputStream.close();
            } catch (IOException e) {
                // Ignore
            }
        }
        if(this.outputStream != null) {
            try {
                this.socket.shutdownOutput();
                this.outputStream.close();
            } catch (IOException e) {
                // Ignore
            }
        }
        if(this.socket != null) {
            try {
                if(LOG.isLoggable(Level.FINE)) {
                    LOG.log(Level.FINE, String.format("Connection %s: closing TCP socket to %s:%d", getName(), getHost(), getRemotePort()));
                }
                this.socket.close();
            } catch (IOException e) {
                // Ignore
            }
        }
        this.socket = null;
        this.inputStream = null;
        this.outputStream = null;
        setActive(false);
    }

    @Override
    public boolean writeMessage(byte[] message) throws IOException {
        return writeMessage(message, getSessionGeneration());
    }

    @Override
    public boolean writeMessage(byte[] message, long generation) throws IOException {
        OutputStream os;
        Socket sessionSocket;
        synchronized (this) {
            if(!isSessionCurrent(generation)) {
                return false;
            }
            os = this.outputStream;
            sessionSocket = this.socket;
        }
        if(os == null || sessionSocket == null) {
            return false;
        }
        TimedSocketWrite.run(getName(), getWriteTimeout(), sessionSocket, () -> {
            os.write(message);
            os.flush();
        });
        recordTransmittedPdu(message.length);
        return true;
    }
}
