/*
 * Copyright (c)  2021 Dario Lucia (https://www.dariolucia.eu)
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

import eu.dariolucia.reatmetric.api.common.DebugInformation;
import eu.dariolucia.reatmetric.api.common.IUniqueId;
import eu.dariolucia.reatmetric.api.common.SystemStatus;
import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.processing.input.EventOccurrence;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.rawdata.IRawDataArchive;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.api.transport.ITransportConnector;
import eu.dariolucia.reatmetric.core.api.AbstractDriver;
import eu.dariolucia.reatmetric.core.api.IRawDataRenderer;
import eu.dariolucia.reatmetric.core.api.IServiceCoreContext;
import eu.dariolucia.reatmetric.core.api.exceptions.DriverException;
import eu.dariolucia.reatmetric.core.configuration.ServiceCoreConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.SocketConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.IDataProcessor;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 *
 */
public class SocketDriver extends AbstractDriver implements IDataProcessor, IRawDataRenderer {
    private static final Logger LOG = Logger.getLogger(SocketDriver.class.getName());
    public static final String SOCKET_MESSAGE_TYPE = "SOCKET";
    private SocketConfiguration configuration;
    private SocketDriverConnector connector;
    private SocketActivityHandler activityHandler;
    private ScheduledExecutorService globalDriverTimer;
    private ExecutorService actionThreadPool;
    private Map<RouteConfiguration, RouteWorker> routeWorkers;
    private IRawDataArchive rawDataArchive;

    @Override
    public List<DebugInformation> currentDebugInfo() {
        if(configuration == null) return Collections.emptyList();
        List<DebugInformation> info = new java.util.ArrayList<>();
        for(AbstractConnectionConfiguration connection : configuration.getConnections()) {
            RouteConfiguration route = connection.getRoute();
            String name = route.getName();
            info.add(DebugInformation.of(name, "rx-bytes", connection.getReceivedBytes(), null, "bytes"));
            info.add(DebugInformation.of(name, "tx-bytes", connection.getTransmittedBytes(), null, "bytes"));
            info.add(DebugInformation.of(name, "rx-pdus", connection.getReceivedPdus(), null, "PDUs"));
            info.add(DebugInformation.of(name, "tx-pdus", connection.getTransmittedPdus(), null, "PDUs"));
            info.add(DebugInformation.of(name, "rejected-pdus", connection.getRejectedPduCount(), null, "PDUs"));
            info.add(DebugInformation.of(name, "dropped-pdus", connection.getDroppedPduCount(), null, "PDUs"));
            info.add(DebugInformation.of(name, "session-generation", connection.getSessionGeneration(), null, null));
            info.add(DebugInformation.of(name, "active-trackers", route.getActiveTrackerCount(), route.getQueueCapacity(), null));
            info.add(DebugInformation.of(name, "verification-timeouts", route.getVerificationTimeoutCount(), null, null));
            info.add(DebugInformation.of(name, "identification-failures", route.getIdentificationFailureCount(), null, null));
            info.add(DebugInformation.of(name, "decode-failures", route.getDecodeFailureCount(), null, null));
            RouteWorker worker = routeWorkers == null ? null : routeWorkers.get(route);
            info.add(DebugInformation.of(name, "queue-depth", worker == null ? 0 : worker.getQueue().size(), route.getQueueCapacity(), null));
            info.add(DebugInformation.of(name, "queue-high-water", worker == null ? 0 : worker.highWater.get(), route.getQueueCapacity(), null));
        }
        return info;
    }

    @Override
    public List<IRawDataRenderer> getRawDataRenderers() {
        return Collections.singletonList(this);
    }

    @Override
    public String getHandler() {
        return getName();
    }

    @Override
    public List<String> getSupportedTypes() {
        return Collections.singletonList(SOCKET_MESSAGE_TYPE);
    }

    @Override
    public LinkedHashMap<String, String> render(RawData rawData) throws ReatmetricException {
        if (!rawData.getHandler().equals(getHandler())) {
            throw new ReatmetricException("Raw data with handler " + rawData.getHandler() + " cannot be processed by driver " + configuration.getName() + ", expecting handler " + getHandler());
        }
        // Look-up the route configuration: handler and type should match at this stage
        String route = rawData.getRoute();
        RouteConfiguration theConf = configuration.getConnections().stream().map(AbstractConnectionConfiguration::getRoute).filter(r -> r.getName().equals(route)).findFirst().orElse(null);
        if (theConf == null) {
            throw new ReatmetricException("Raw data with route " + rawData.getRoute() + " cannot be processed by driver " + configuration.getName() + ", expecting types " + getSupportedTypes());
        }
        // Ok, now check if raw data has contents. If not, retrieve the one with the contents.
        if (!rawData.isContentsSet() && rawDataArchive != null) {
            rawData = rawDataArchive.retrieve(rawData.getInternalId());
        }
        return theConf.render(rawData);
    }

    @Override
    protected SystemStatus startProcessing() {
        // Init data
        this.rawDataArchive = getContext().getArchive() != null ? getContext().getArchive().getArchive(IRawDataArchive.class) : null;
        try {
        this.globalDriverTimer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            t.setName(getName() + " Timer Service");
            return t;
        });
        this.actionThreadPool = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(1024), r -> {
           Thread t = new Thread(r);
           t.setDaemon(true);
           t.setName(getName() + " Worker Thread");
           return t;
        });
        this.routeWorkers = new ConcurrentHashMap<>();
        for(AbstractConnectionConfiguration connection : configuration.getConnections()) {
            RouteConfiguration route = connection.getRoute();
            if(route.getQueueCapacity() <= 0) {
                throw new IllegalArgumentException("Route queue capacity must be positive: " + route.getName());
            }
            routeWorkers.put(route, new RouteWorker(route.getQueueCapacity(), getName() + " Route " + route.getName()));
        }
        // Create the transport connector
        createTransportConnector();
        // Create the activity handler
        createActivityHandler();
        // Forward the data processor interface for parameters/events forwarding and for activity verification and
        // for raw data, to be set on RouteConfiguration objects
        configuration.getConnections().forEach(o -> o.getRoute().setDataProcessor(this));
        // Done
        return SystemStatus.NOMINAL;
        } catch (RuntimeException e) {
            if(routeWorkers != null) routeWorkers.values().forEach(ExecutorService::shutdownNow);
            if(actionThreadPool != null) actionThreadPool.shutdownNow();
            if(globalDriverTimer != null) globalDriverTimer.shutdownNow();
            throw e;
        }
    }

    @Override
    public String getHandlerName() {
        return getName();
    }

    private void createActivityHandler() {
        this.activityHandler = new SocketActivityHandler(this.configuration, this.connector);
    }

    private void createTransportConnector() {
        this.connector = new SocketDriverConnector(this.configuration);
        this.connector.prepare();
    }

    @Override
    public List<ITransportConnector> getTransportConnectors() {
        return Collections.singletonList(this.connector);
    }

    @Override
    public List<IActivityHandler> getActivityHandlers() {
        return Collections.singletonList(this.activityHandler);
    }

    @Override
    protected SystemStatus processConfiguration(String driverConfiguration, ServiceCoreConfiguration coreConfiguration, IServiceCoreContext context) throws DriverException {
        if(LOG.isLoggable(Level.INFO)) {
            LOG.info(String.format("Loading driver configuration at %s", driverConfiguration));
        }
        try {
            try (FileInputStream input = new FileInputStream(driverConfiguration)) {
                this.configuration = SocketConfiguration.load(input);
            }
            return SystemStatus.NOMINAL;
        } catch (IOException e) {
            throw new DriverException(e);
        }
    }

    @Override
    public void dispose() {
        this.configuration.getConnections().forEach(c -> c.getRoute().beginShutdown());
        this.configuration.getConnections().forEach(AbstractConnectionConfiguration::beginDisposal);
        try {
            this.configuration.getConnections().forEach(AbstractConnectionConfiguration::dispose);
            this.connector.dispose();
            this.globalDriverTimer.shutdownNow();
            this.actionThreadPool.shutdown();
            this.routeWorkers.values().forEach(ExecutorService::shutdown);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            if(!this.actionThreadPool.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("Socket driver worker did not terminate");
            }
            for(RouteWorker worker : this.routeWorkers.values()) {
                if(!worker.awaitTermination(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                    throw new IllegalStateException("Socket route worker did not terminate");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            this.globalDriverTimer.shutdownNow();
            this.actionThreadPool.shutdownNow();
            this.routeWorkers.values().forEach(ExecutorService::shutdownNow);
            throw new IllegalStateException("Interrupted while stopping socket driver", e);
        } catch (RuntimeException e) {
            this.globalDriverTimer.shutdownNow();
            this.actionThreadPool.shutdownNow();
            this.routeWorkers.values().forEach(ExecutorService::shutdownNow);
            throw e;
        }
        this.globalDriverTimer = null;
        this.actionThreadPool = null;
        this.routeWorkers = null;
    }

    @Override
    public void forwardRawData(RawData data) {
        try {
            getContext().getRawDataBroker().distribute(Collections.singletonList(data), true);
        } catch (ReatmetricException e) {
            LOG.log(Level.WARNING, "Cannot store raw data " + data + " : " + e.getMessage(), e);
        }
    }

    @Override
    public void forwardParameters(List<ParameterSample> samples) {
        if(samples != null && !samples.isEmpty()) {
            getContext().getProcessingModel().injectParameters(samples);
        }
    }

    @Override
    public void forwardEvents(List<EventOccurrence> events) {
        if(events != null && !events.isEmpty()) {
            for (EventOccurrence eo : events) {
                getContext().getProcessingModel().raiseEvent(eo);
            }
        }
    }

    @Override
    public void forwardActivityProgress(ActivityProgress progressReport) {
        getContext().getProcessingModel().reportActivityProgress(progressReport);
    }

    @Override
    public IUniqueId getNextRawDataId() {
        return getContext().getRawDataBroker().nextRawDataId();
    }

    @Override
    public ScheduledExecutorService getTimerService() {
        return this.globalDriverTimer;
    }

    @Override
    public <V> Future<V> execute(Callable<V> task) {
        return this.actionThreadPool.submit(task);
    }

    @Override
    public Future<?> execute(Runnable task) {
        return this.actionThreadPool.submit(task);
    }

    public Future<?> execute(RouteConfiguration route, Runnable task) {
        return routeWorker(route).submit(task);
    }

    public Future<?> executeInbound(RouteConfiguration route, Runnable task, boolean backpressure) {
        return routeWorker(route).submit(task, backpressure);
    }

    public Future<?> executeControl(RouteConfiguration route, Runnable task) {
        RouteWorker worker = routeWorker(route);
        if(worker.isWorkerThread()) {
            task.run();
            return CompletableFuture.completedFuture(null);
        }
        return worker.submit(task, true);
    }

    public Future<?> executeShutdown(RouteConfiguration route, Runnable task) {
        RouteWorker worker = routeWorker(route);
        FutureTask<Void> future = new FutureTask<>(task, null);
        try {
            worker.prestartCoreThread();
            if(!worker.getQueue().offer(future, 5, TimeUnit.SECONDS)) {
                throw new RejectedExecutionException("Timed out queueing route cleanup");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RejectedExecutionException("Interrupted queueing route cleanup", e);
        }
        return future;
    }

    private RouteWorker routeWorker(RouteConfiguration route) {
        RouteWorker worker = this.routeWorkers.get(route);
        if(worker == null) {
            throw new RejectedExecutionException("No worker for route " + route.getName());
        }
        return worker;
    }

    private static final class RouteWorker extends ThreadPoolExecutor {
        private volatile Thread workerThread;
        private final java.util.concurrent.atomic.AtomicInteger highWater = new java.util.concurrent.atomic.AtomicInteger();

        private RouteWorker(int capacity, String name) {
            super(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(capacity), r -> {
                Thread thread = new Thread(r);
                thread.setName(name);
                thread.setDaemon(true);
                return thread;
            });
        }

        @Override
        protected void beforeExecute(Thread thread, Runnable task) {
            workerThread = thread;
            super.beforeExecute(thread, task);
        }

        private boolean isWorkerThread() {
            return Thread.currentThread() == workerThread;
        }

        @Override
        public void execute(Runnable task) {
            super.execute(task);
            highWater.accumulateAndGet(getQueue().size(), Math::max);
        }

        private Future<?> submit(Runnable task, boolean backpressure) {
            FutureTask<Void> future = new FutureTask<>(task, null);
            try {
                execute(future);
            } catch (RejectedExecutionException e) {
                if(!backpressure || isShutdown()) {
                    throw e;
                }
                try {
                    getQueue().put(future);
                    highWater.accumulateAndGet(getQueue().size(), Math::max);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new RejectedExecutionException("Interrupted waiting for route queue capacity", interrupted);
                }
                if(isShutdown() && getQueue().remove(future)) {
                    future.cancel(false);
                    throw new RejectedExecutionException("Route worker is shut down");
                }
            }
            return future;
        }
    }
}
