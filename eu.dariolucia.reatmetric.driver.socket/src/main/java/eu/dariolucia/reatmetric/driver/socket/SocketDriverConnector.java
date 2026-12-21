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

package eu.dariolucia.reatmetric.driver.socket;

import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException;
import eu.dariolucia.reatmetric.api.transport.AbstractTransportConnector;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.api.transport.exceptions.TransportException;
import eu.dariolucia.reatmetric.driver.socket.configuration.SocketConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.IConnectionStatusListener;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.InitType;

import java.rmi.RemoteException;

public class SocketDriverConnector extends AbstractTransportConnector implements IConnectionStatusListener {

    private final SocketConfiguration configuration;
    private long lastRateTime = System.nanoTime();
    private long lastTxBytes;
    private long lastRxBytes;
    public SocketDriverConnector(SocketConfiguration configuration) {
        super(configuration.getName(), configuration.getDescription());
        this.configuration = configuration;
        this.configuration.getConnections().forEach(o -> o.setListener(this));
    }

    @Override
    protected synchronized Pair<Long, Long> computeBitrate() {
        long now = System.nanoTime();
        long tx = configuration.getConnections().stream().mapToLong(AbstractConnectionConfiguration::getTransmittedBytes).sum();
        long rx = configuration.getConnections().stream().mapToLong(AbstractConnectionConfiguration::getReceivedBytes).sum();
        long elapsed = now - lastRateTime;
        long txRate = elapsed <= 0 ? 0 : (long) ((tx - lastTxBytes) * 8.0 * 1_000_000_000 / elapsed);
        long rxRate = elapsed <= 0 ? 0 : (long) ((rx - lastRxBytes) * 8.0 * 1_000_000_000 / elapsed);
        lastRateTime = now;
        lastTxBytes = tx;
        lastRxBytes = rx;
        return Pair.of(txRate, rxRate);
    }

    @Override
    protected void doConnect() {
        updateAlarmState(AlarmState.NOT_APPLICABLE);
        updateConnectionStatus(TransportConnectionStatus.CONNECTING);
        for(AbstractConnectionConfiguration con : configuration.getConnections()) {
            if(con.getInit() == InitType.CONNECTOR) {
                con.openConnection();
            }
        }
        // Check
        updateConnectionStatus(TransportConnectionStatus.OPEN);
        deriveAlarmState();
    }

    @Override
    protected void doDisconnect() {
        updateAlarmState(AlarmState.NOT_APPLICABLE);
        updateConnectionStatus(TransportConnectionStatus.DISCONNECTING);
        for(AbstractConnectionConfiguration con : configuration.getConnections()) {
            if(con.getInit() == InitType.CONNECTOR) {
                con.closeConnection();
            }
        }
        updateConnectionStatus(TransportConnectionStatus.IDLE);
        deriveAlarmState();
    }

    @Override
    protected void doDispose() {
        this.configuration.getConnections().forEach(o -> o.setListener(null));
    }

    @Override
    public void abort() throws TransportException, RemoteException {
        disconnect();
    }

    public void executeActivity(IActivityHandler.ActivityInvocation activityInvocation) throws ActivityHandlingException {
        if(getConnectionStatus() != TransportConnectionStatus.OPEN) {
            throw new ActivityHandlingException("Connector " + getName() + " not started");
        }
        // Get the route
        String route = activityInvocation.getRoute();
        // Retrieve the connection linked to this route
        AbstractConnectionConfiguration connection = null;
        for(AbstractConnectionConfiguration con : configuration.getConnections()) {
            if(con.getRoute() != null && con.getRoute().getName().equals(route)) {
                connection = con;
                break;
            }
        }
        if(connection == null) {
            // No connection, error
            throw new ActivityHandlingException("No route " + route + " found on connector " + getName());
        }
        // OK, forward
        connection.getRoute().dispatchActivity(activityInvocation);
    }

    @Override
    public void onConnectionStatusUpdate(AbstractConnectionConfiguration connection, boolean activeStatus) {
        // Update the alarm state
        deriveAlarmState();
        // Send the commands that are marked to be sent at startup
        if(activeStatus) {
            connection.getRoute().dispatchOnConnectionCommands();
        }
    }

    private synchronized void deriveAlarmState() {
        // Recompute state
        if(getConnectionStatus().equals(TransportConnectionStatus.OPEN)) {
            int numConnections = 0;
            int activeConnections = 0;
            for(AbstractConnectionConfiguration con : configuration.getConnections()) {
                if(con.getInit() == InitType.CONNECTOR) {
                    ++numConnections;
                    if(con.isActive()) {
                        ++activeConnections;
                    }
                }
            }
            if(numConnections > 0) {
                if(activeConnections == 0) {
                    updateAlarmState(AlarmState.ALARM);
                } else if(activeConnections < numConnections) {
                    updateAlarmState(AlarmState.WARNING);
                } else {
                    updateAlarmState(AlarmState.NOMINAL);
                }
            } else {
                // No connections? This must be an error
                updateAlarmState(AlarmState.ERROR);
            }
        } else if(getConnectionStatus().equals(TransportConnectionStatus.IDLE)) {
            updateAlarmState(AlarmState.NOMINAL);
        } else {
            updateAlarmState(AlarmState.NOT_APPLICABLE);
        }
    }
}
