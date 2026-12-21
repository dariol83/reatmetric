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

import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.*;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import jakarta.xml.bind.annotation.*;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

@XmlAccessorType(XmlAccessType.FIELD)
public abstract class AbstractConnectionConfiguration {

    private static final Logger LOG = Logger.getLogger(AbstractConnectionConfiguration.class.getName());
    private static final long STOP_TIMEOUT_MILLIS = 5000;

    @XmlID
    @XmlAttribute(name = "name", required = true)
    private String name;

    @XmlAttribute(name = "source", required = true)
    private String source;

    @XmlAttribute
    private InitType init = InitType.CONNECTOR;

    @XmlAttribute(required = true)
    private ProtocolType protocol;

    // Only considered if protocol == ASCII
    @XmlAttribute(name = "ascii-encoding")
    private AsciiEncoding asciiEncoding = AsciiEncoding.US_ASCII;

    // Special value: * in case of role == SERVER to indicate bind on all interfaces
    @XmlAttribute(required = true)
    private String host;

    // Special value: 0 to indicate auto-assignment
    @XmlAttribute(name="local-port", required = true)
    private int localPort;

    @XmlAttribute(name="remote-port", required = true)
    private int remotePort;

    @XmlAttribute(name = "timeout")
    private int timeout = 5000; // timeout in ms

    @XmlAttribute(name = "tx-buffer")
    private int txBuffer = 0; // use OS default

    @XmlAttribute(name = "rx-buffer")
    private int rxBuffer = 0; // use OS default

    @XmlAttribute(name = "max-pdu-size")
    private int maxPduSize = 1024 * 1024;

    @XmlAttribute(name = "pdu-assembly-timeout")
    private int pduAssemblyTimeout = 30000;

    @XmlAttribute(name = "write-timeout")
    private int writeTimeout = 5000;

    @XmlAttribute(name = "activation-timeout")
    private int activationTimeout = 0;

    @XmlElements({
            @XmlElement(name="datagramDecoding",type= DatagramDecoding.class),
            @XmlElement(name="fixedLengthDecoding",type= FixedLengthDecoding.class),
            @XmlElement(name="asciiDelimiterDecoding",type= AsciiDelimiterDecoding.class),
            @XmlElement(name="lengthFieldDecoding",type= LengthFieldDecoding.class),
            @XmlElement(name="binaryDelimiterDecoding",type= BinaryDelimiterDecoding.class)
    })
    private IDecodingStrategy decodingStrategy;

    @XmlElement(required = true)
    private RouteConfiguration route;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public abstract ConnectionType getType();

    public InitType getInit() {
        return init;
    }

    public void setInit(InitType init) {
        this.init = init;
    }

    public ProtocolType getProtocol() {
        return protocol;
    }

    public void setProtocol(ProtocolType protocol) {
        this.protocol = protocol;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public int getLocalPort() {
        return localPort;
    }

    public void setLocalPort(int localPort) {
        this.localPort = localPort;
    }

    public int getRemotePort() {
        return remotePort;
    }

    public void setRemotePort(int remotePort) {
        this.remotePort = remotePort;
    }

    public AsciiEncoding getAsciiEncoding() {
        return asciiEncoding;
    }

    public void setAsciiEncoding(AsciiEncoding asciiEncoding) {
        this.asciiEncoding = asciiEncoding;
    }

    public int getTimeout() {
        return timeout;
    }

    public void setTimeout(int timeout) {
        this.timeout = timeout;
    }

    public int getTxBuffer() {
        return txBuffer;
    }

    public void setTxBuffer(int txBuffer) {
        this.txBuffer = txBuffer;
    }

    public int getRxBuffer() {
        return rxBuffer;
    }

    public void setRxBuffer(int rxBuffer) {
        this.rxBuffer = rxBuffer;
    }

    public int getMaxPduSize() {
        return maxPduSize;
    }

    public void setMaxPduSize(int maxPduSize) {
        this.maxPduSize = maxPduSize;
    }

    public int getPduAssemblyTimeout() {
        return pduAssemblyTimeout;
    }

    public void setPduAssemblyTimeout(int pduAssemblyTimeout) {
        this.pduAssemblyTimeout = pduAssemblyTimeout;
    }

    public int getWriteTimeout() {
        return writeTimeout;
    }

    public int getActivationTimeout() {
        return activationTimeout == 0 ? (timeout == 0 ? 5000 : timeout) : activationTimeout;
    }

    public void setActivationTimeout(int activationTimeout) {
        this.activationTimeout = activationTimeout;
    }

    public void setWriteTimeout(int writeTimeout) {
        this.writeTimeout = writeTimeout;
    }

    public IDecodingStrategy getDecodingStrategy() {
        return decodingStrategy;
    }

    public void setDecodingStrategy(IDecodingStrategy decodingStrategy) {
        this.decodingStrategy = decodingStrategy;
    }

    public RouteConfiguration getRoute() {
        return route;
    }

    public void setRoute(RouteConfiguration route) {
        this.route = route;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    /* ***************************************************************
     * Channel operations
     * ***************************************************************/

    @XmlTransient
    private final AtomicBoolean active = new AtomicBoolean(false);

    @XmlTransient
    private final AtomicLong rejectedPduCount = new AtomicLong();

    @XmlTransient
    private final AtomicLong droppedPduCount = new AtomicLong();

    @XmlTransient private final AtomicLong receivedBytes = new AtomicLong();
    @XmlTransient private final AtomicLong receivedPdus = new AtomicLong();
    @XmlTransient private final AtomicLong transmittedBytes = new AtomicLong();
    @XmlTransient private final AtomicLong transmittedPdus = new AtomicLong();

    @XmlTransient
    private volatile boolean running;

    @XmlTransient
    private volatile Thread readingThread;

    @XmlTransient
    private Thread closingThread;

    @XmlTransient
    private volatile long sessionGeneration;

    @XmlTransient
    private volatile IConnectionStatusListener listener;

    @XmlTransient
    private boolean disposing;

    public void setListener(IConnectionStatusListener listener) {
        this.listener = listener;
    }

    public synchronized void openConnection() {
        if(disposing) throw new IllegalStateException("Connection " + getName() + " is disposing");
        if(isOpen()) {
            return;
        }
        if(maxPduSize <= 0 || pduAssemblyTimeout <= 0 || writeTimeout <= 0) {
            throw new IllegalStateException("PDU size, assembly timeout and write timeout must be positive");
        }
        if(this.closingThread != null || this.readingThread != null) {
            throw new IllegalStateException("Connection " + getName() + " is still stopping");
        }
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Opening connection %s (route %s)", getName(), getRoute().getName()));
        }
        setOpen(true);
        this.readingThread = new Thread(this::connectionLoop);
        this.readingThread.setName("ReatMetric Socket Connector " + getName() + " Reading Thread");
        this.readingThread.setDaemon(true);
        this.readingThread.start();
        if(getInit() == InitType.CONNECTOR) {
            getRoute().startDispatchingOfPeriodicCommands();
        }
    }

    protected abstract void connectionLoop();

    public void closeConnection() {
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Request to close connection %s (route %s)", getName(), getRoute().getName()));
        }
        Thread oldReadingThread;
        boolean stopPeriodicCommands;
        synchronized (this) {
            if(this.closingThread == Thread.currentThread()) {
                return;
            }
            if(this.closingThread != null) {
                long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MILLIS);
                while(this.closingThread != null) {
                    long remaining = deadline - System.nanoTime();
                    if(remaining <= 0) {
                        throw new IllegalStateException("Connection " + getName() + " is still stopping");
                    }
                    try {
                        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this, remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Interrupted while stopping connection " + getName(), e);
                    }
                }
                return;
            }
            if(!isOpen() && this.readingThread == null) {
                return;
            }
            this.closingThread = Thread.currentThread();
            stopPeriodicCommands = isOpen() && getInit() == InitType.CONNECTOR;
            if(isOpen()) {
                setOpen(false);
            }
            oldReadingThread = this.readingThread;
            if(oldReadingThread != null) {
                oldReadingThread.interrupt();
            }
        }
        boolean stopped = false;
        try {
            if(stopPeriodicCommands) {
                getRoute().stopDispatchingOfPeriodicCommands();
            }
            if(oldReadingThread != null) {
                if(oldReadingThread == Thread.currentThread()) {
                    throw new IllegalStateException("Connection " + getName() + " cannot join its own reader");
                }
                try {
                    oldReadingThread.join(STOP_TIMEOUT_MILLIS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while stopping connection " + getName(), e);
                }
                if(oldReadingThread.isAlive()) {
                    throw new IllegalStateException("Connection " + getName() + " did not stop within " + STOP_TIMEOUT_MILLIS + " ms");
                }
            }
            getRoute().notifyConnectionDisconnection();
            stopped = true;
        } finally {
            synchronized (this) {
                if(stopped && this.readingThread == oldReadingThread) {
                    this.readingThread = null;
                }
                this.closingThread = null;
                this.notifyAll();
            }
        }
    }

    public abstract boolean writeMessage(byte[] message) throws IOException;

    public boolean writeMessage(byte[] message, long generation) throws IOException {
        return isSessionCurrent(generation) && writeMessage(message);
    }

    public synchronized boolean isOpen() {
        return this.running;
    }

    protected synchronized void setOpen(boolean running) {
        this.running = running;
        if(!running) {
            synchronized (active) { active.notifyAll(); }
        }
    }

    protected void setActive(boolean active) {
        boolean oldActive;
        boolean notifySessionLoss;
        long generation;
        IConnectionStatusListener currentListener;
        synchronized (this) {
            if(active && !this.running) {
                return;
            }
            synchronized (this.active) {
                oldActive = this.active.get();
                this.active.set(active);
                this.active.notifyAll();
            }
            if(!oldActive && active) {
                ++sessionGeneration;
            }
            generation = sessionGeneration;
            notifySessionLoss = oldActive && !active && this.running;
            currentListener = listener;
        }
        if(notifySessionLoss && getRoute() != null) {
            getRoute().notifyConnectionDisconnection(generation);
        }
        if(oldActive != active && currentListener != null) {
            currentListener.onConnectionStatusUpdate(this, active);
        }
    }

    public boolean isActive() {
        return active.get();
    }

    public long getSessionGeneration() {
        return sessionGeneration;
    }

    public synchronized boolean isSessionCurrent(long generation) {
        return running && active.get() && sessionGeneration == generation;
    }

    public long getRejectedPduCount() {
        return rejectedPduCount.get();
    }

    protected void recordRejectedPdu() {
        rejectedPduCount.incrementAndGet();
    }

    public long getDroppedPduCount() {
        return droppedPduCount.get();
    }

    public void recordDroppedPdu() {
        droppedPduCount.incrementAndGet();
    }

    public long getReceivedBytes() { return receivedBytes.get(); }
    public long getReceivedPdus() { return receivedPdus.get(); }
    public long getTransmittedBytes() { return transmittedBytes.get(); }
    public long getTransmittedPdus() { return transmittedPdus.get(); }

    protected void recordTransmittedPdu(int size) {
        transmittedBytes.addAndGet(size);
        transmittedPdus.incrementAndGet();
    }

    protected void forwardToRoute(byte[] message, long generation) {
        if(isSessionCurrent(generation) && message != null) {
            receivedBytes.addAndGet(message.length);
            receivedPdus.incrementAndGet();
            try {
                // If the protocol is ASCII, convert it to string and forward it to the route
                if (getProtocol() == ProtocolType.ASCII) {
                    String messageString = new String(message, getAsciiEncoding().getCharset());
                    getRoute().onAsciiMessageReceived(messageString, message, generation);
                } else {
                    // Otherwise inform the route directly
                    getRoute().onBinaryMessageReceived(message, generation);
                }
            } catch (Exception e) {
                LOG.log(Level.WARNING, "Unexpected exception while processing message from connection " + getName() + ": " + e.getMessage());
            }
        }
    }

    public boolean waitForActive(int msTimeout) {
        long endTime = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(msTimeout);
        synchronized (this.active) {
            while(!active.get() && running) {
                long remaining = endTime - System.nanoTime();
                if(remaining <= 0) {
                    return active.get();
                } else {
                    try {
                        java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(this.active, remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        }
        return active.get();
    }

    public void dispose() {
        beginDisposal();
        // In doubt, close the connection and inform the route that it has to cleanup
        closeConnection();
        getRoute().dispose();
    }

    public synchronized void beginDisposal() {
        disposing = true;
    }
}
