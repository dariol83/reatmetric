/*
 * Copyright (c)  2024 Dario Lucia (https://www.dariolucia.eu)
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

package eu.dariolucia.reatmetric.driver.snmp;

import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceReport;
import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.IUniqueId;
import eu.dariolucia.reatmetric.api.common.DebugInformation;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import eu.dariolucia.reatmetric.api.model.AlarmState;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.IProcessingModel;
import eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.rawdata.Quality;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.api.transport.AbstractTransportConnector;
import eu.dariolucia.reatmetric.api.transport.TransportConnectionStatus;
import eu.dariolucia.reatmetric.api.transport.exceptions.TransportException;
import eu.dariolucia.reatmetric.core.api.IRawDataBroker;
import eu.dariolucia.reatmetric.driver.snmp.configuration.GroupConfiguration;
import eu.dariolucia.reatmetric.driver.snmp.configuration.OidEntry;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpDevice;
import eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpVersionEnum;
import org.snmp4j.CommunityTarget;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.Target;
import org.snmp4j.TransportMapping;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.*;
import org.snmp4j.transport.DefaultTcpTransportMapping;
import org.snmp4j.transport.DefaultUdpTransportMapping;
import org.snmp4j.transport.AbstractTransportMapping;
import org.snmp4j.transport.TransportAuditEvent;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.rmi.RemoteException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

public class SnmpTransportConnector extends AbstractTransportConnector {

    private static final Logger LOG = Logger.getLogger(SnmpTransportConnector.class.getName());
    public static final String EXECUTION_REPORT_NAME = "Execution";

    private final String driverName;
    private final SnmpDevice device;
    private final IRawDataBroker rawDataBroker;
    private final IProcessingModel processingModel;
    private final Timer deviceTimer;
    private final ThreadPoolExecutor pollWorkers;
    private final ThreadPoolExecutor commandWorker;
    private final ScheduledThreadPoolExecutor commandDeadlines;
    private final CommunityTarget<Address> target;
    private final Target<Address> setTarget;
    private volatile Snmp connection;
    private boolean closing;
    private boolean disposed;
    private Thread stoppingThread;
    private int activeCallbacks;
    private final ThreadLocal<Integer> callbackDepth = ThreadLocal.withInitial(() -> 0);
    private final ThreadLocal<CommandTask> activeCommand = new ThreadLocal<>();

    private final List<TimerTask> pollingTasks = new LinkedList<>();
    private final Map<ActivityKey, CommandTask> commands = new LinkedHashMap<>();
    private long rejectedCommands;
    private long expiredCommands;
    private long setRequests;
    private long lastSetRequestNanos;
    private long lastSetQueueNanos;
    private long lastSetDispatchNanos;
    private int commandHighWater;
    private final Map<GroupConfiguration, GroupHealth> groupHealth = new IdentityHashMap<>();
    private final Map<GroupConfiguration, PollMetrics> pollMetrics = new IdentityHashMap<>();
    private final AtomicLong sentMessageBytes = new AtomicLong();
    private final AtomicLong receivedMessageBytes = new AtomicLong();
    private long bitrateStartedNanos;
    private long previousSentBytes;
    private long previousReceivedBytes;
    private final Map<GroupConfiguration, Integer> learnedBatchLimits = new IdentityHashMap<>();
    private long groupHealthVersion;

    private enum GroupState { UNINITIALIZED, HEALTHY, PARTIAL, FAILED }
    private record GroupHealth(GroupState state, Instant lastAttempt, Instant lastSuccessfulPdu, int validSamples) { }
    private static final class PollMetrics {
        long attempts, healthy, partial, failed, invalid, missing, unknown, lastDurationNanos;
        long getRequests, timeouts, transportFailures, lastRequestNanos;
        long coalesced, rejected, lastQueueNanos;
        long lastTimerLatenessMs, latePolls;
        Instant lastValidSample;
    }

    private record ActivityKey(int activityId, IUniqueId occurrenceId) { }

    private final class CommandTask extends TimerTask {
        private final ActivityKey key;
        private final IActivityHandler.ActivityInvocation invocation;
        private final Snmp session;
        private final long admittedNanos = System.nanoTime();
        private final long maxQueueNanos;
        private ScheduledFuture<?> deadline;
        private boolean running;
        private boolean cancelled;
        private boolean releaseReported;
        private RuntimeException dispatchFailure;
        private String cancellationReason = "NOT_SENT: queued SET cancelled during shutdown";

        private CommandTask(ActivityKey key, IActivityHandler.ActivityInvocation invocation, Snmp session) {
            this.key = key;
            this.invocation = invocation;
            this.session = session;
            this.maxQueueNanos = TimeUnit.MILLISECONDS.toNanos(device.getSetCommandConfiguration().getMaxQueueAge());
        }

        @Override
        public void run() {
            boolean expired;
            synchronized (SnmpTransportConnector.this) {
                if (cancelled) {
                    return;
                }
                expired = isExpired();
                if (!expired) {
                    if (!beginCallback(session)) {
                        return;
                    }
                    running = true;
                    lastSetQueueNanos = System.nanoTime() - admittedNanos;
                    deadline.cancel(false);
                }
            }
            if (expired) {
                expireCommand(this);
                return;
            }
            try {
                activeCommand.set(this);
                dispatchActivity(invocation, session);
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, "SNMP activity task failed for " + invocation.getPath(), e);
                synchronized (SnmpTransportConnector.this) {
                    dispatchFailure = e;
                    running = false;
                }
            } finally {
                activeCommand.remove();
                synchronized (SnmpTransportConnector.this) {
                    lastSetDispatchNanos = System.nanoTime() - admittedNanos;
                    if (dispatchFailure == null) {
                        commands.remove(key, this);
                    }
                }
                endCallback();
            }
        }

        private boolean isExpired() {
            return System.nanoTime() - admittedNanos >= maxQueueNanos;
        }
    }

    protected SnmpTransportConnector(String driverName, SnmpDevice device, IRawDataBroker rawDataBroker, IProcessingModel processingModel) {
        this(driverName, device, rawDataBroker, processingModel, prepareDevice(device, processingModel));
    }

    private SnmpTransportConnector(String driverName, SnmpDevice device, IRawDataBroker rawDataBroker,
                                   IProcessingModel processingModel, Address targetAddress) {
        super(device.getName(), "");
        this.driverName = driverName;
        this.device = device;
        this.rawDataBroker = rawDataBroker;
        this.processingModel = processingModel;
        // Build the target
        this.target = new CommunityTarget<>();
        this.target.setCommunity(new OctetString(device.getCommunity()));
        this.target.setAddress(targetAddress);
        this.target.setRetries(device.getRetries());
        this.target.setTimeout(device.getTimeout());
        this.target.setVersion(device.getVersion().toValue());
        this.setTarget = this.target.duplicate();
        this.setTarget.setRetries(device.getSetRetries());
        this.setTarget.setTimeout(device.getSetTimeout());
        int groupCount = Math.max(1, device.getDeviceConfiguration().getGroupConfigurationList().size());
        int pollThreads = Math.min(2, groupCount);
        this.pollWorkers = new ThreadPoolExecutor(pollThreads, pollThreads, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(groupCount), workerFactory("SNMP Device " + device.getName() + " Poll"));
        int commandCapacity = device.getSetCommandConfiguration() == null ? 1 : device.getSetCommandConfiguration().getMaxPending();
        this.commandWorker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(commandCapacity), workerFactory("SNMP Device " + device.getName() + " SET"));
        this.commandDeadlines = new ScheduledThreadPoolExecutor(1, workerFactory("SNMP Device " + device.getName() + " SET deadline"));
        this.commandDeadlines.setRemoveOnCancelPolicy(true);
        this.commandDeadlines.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        this.deviceTimer = new Timer("SNMP Device " + getName() + " Timer Service", true);
        resetGroupHealth();
    }

    private static ThreadFactory workerFactory(String name) {
        AtomicInteger sequence = new AtomicInteger();
        return task -> {
            Thread worker = new Thread(task, name + " " + sequence.incrementAndGet());
            worker.setDaemon(true);
            return worker;
        };
    }

    private static Address prepareDevice(SnmpDevice device, IProcessingModel processingModel) {
        Address address = validateDevice(device);
        device.getDeviceConfiguration().initialise(device.getPath(), processingModel);
        return address;
    }

    static Address validateDevice(SnmpDevice device) {
        if (device == null || device.getName() == null || device.getName().isBlank()
                || device.getPath() == null || device.getPath().isBlank()) {
            throw new IllegalArgumentException("SNMP device name and model path are required");
        }
        if (device.getTimeout() <= 0 || device.getRetries() < 0 || device.getSetTimeout() <= 0
                || device.getSetRetries() < 0 || device.getCommunity() == null || device.getVersion() == null
                || device.getReportAlarm() == null) {
            throw new IllegalArgumentException("Invalid timeout, retries, community, version or report-alarm for SNMP device " + device.getName());
        }
        if (device.getVersion() == eu.dariolucia.reatmetric.driver.snmp.configuration.SnmpVersionEnum.V3) {
            throw new IllegalArgumentException("SNMP V3 is unsupported for device " + device.getName());
        }
        if (device.getConnectionString() == null || device.getConnectionString().isBlank()) {
            throw new IllegalArgumentException("Missing endpoint for SNMP device " + device.getName());
        }
        Address address = GenericAddress.parse(device.getConnectionString());
        if ((!(address instanceof UdpAddress) && !(address instanceof TcpAddress)) || !address.isValid()) {
            throw new IllegalArgumentException("Unsupported or invalid SNMP endpoint: " + device.getConnectionString());
        }
        if (device.getDeviceConfiguration() == null || device.getDeviceConfiguration().getGroupConfigurationList() == null) {
            throw new IllegalArgumentException("Missing device configuration for SNMP device " + device.getName());
        }
        if (device.getSetCommandConfiguration() != null && (device.getSetCommandConfiguration().getPath() == null
                || device.getSetCommandConfiguration().getPath().isBlank() || device.getSetCommandConfiguration().getMaxPending() <= 0
                || device.getSetCommandConfiguration().getMaxQueueAge() <= 0)) {
            throw new IllegalArgumentException("Invalid SET activity path or queue limits for SNMP device " + device.getName());
        }
        for (GroupConfiguration group : device.getDeviceConfiguration().getGroupConfigurationList()) {
            if (group == null || group.getName() == null || group.getName().isBlank() || group.getPollingTime() <= 0
                    || group.getMaxBindings() <= 0 || group.getMaxPduBytes() <= 0
                    || group.getOidEntryList() == null || group.getOidEntryList().isEmpty()) {
                throw new IllegalArgumentException("Invalid polling group in SNMP device " + device.getName());
            }
            for (OidEntry entry : group.getOidEntryList()) {
                if (entry == null || entry.getOid() == null || !entry.getOid().matches("\\.?[0-9]+(\\.[0-9]+)+")
                        || !entry.toOid().isValid() || entry.getPath() == null || entry.getPath().isBlank() || entry.getType() == null) {
                    throw new IllegalArgumentException("Invalid OID mapping in SNMP group " + group.getName());
                }
                PDU single = new PDU();
                single.setType(PDU.GET);
                single.add(new VariableBinding(entry.toOid()));
                if (maxRequestPduLength(single) > group.getMaxPduBytes()) {
                    throw new IllegalArgumentException("OID does not fit configured PDU size in SNMP group " + group.getName());
                }
            }
            group.validateUniqueMappings();
        }
        return address;
    }

    @Override
    protected synchronized Pair<Long, Long> computeBitrate() {
        long now = System.nanoTime();
        long sent = sentMessageBytes.get();
        long received = receivedMessageBytes.get();
        long elapsed = now - bitrateStartedNanos;
        if (bitrateStartedNanos == 0 || elapsed <= 0) {
            bitrateStartedNanos = now;
            previousSentBytes = sent;
            previousReceivedBytes = received;
            return Pair.of(0L, 0L);
        }
        long tx = (long) ((sent - previousSentBytes) * 8_000_000_000.0 / elapsed);
        long rx = (long) ((received - previousReceivedBytes) * 8_000_000_000.0 / elapsed);
        bitrateStartedNanos = now;
        previousSentBytes = sent;
        previousReceivedBytes = received;
        return Pair.of(tx, rx);
    }

    @Override
    protected synchronized void doConnect() {
        if(this.connection != null || closing || disposed) {
            return;
        }
        updateAlarmState(AlarmState.NOT_APPLICABLE);
        updateConnectionStatus(TransportConnectionStatus.CONNECTING);
        resetGroupHealth();
        TransportMapping<?> transport = null;
        try {
            transport = createTransport();
            if (transport instanceof AbstractTransportMapping<?> auditable) {
                auditable.addTransportAuditListener(event -> {
                    byte[] message = event.getMessage();
                    if (message != null && event.getOperation() == TransportAuditEvent.TransportOperation.SEND) {
                        sentMessageBytes.addAndGet(message.length);
                    } else if (message != null && event.getOperation() == TransportAuditEvent.TransportOperation.RECEIVE) {
                        receivedMessageBytes.addAndGet(message.length);
                    }
                    return true;
                });
            }
            bitrateStartedNanos = System.nanoTime();
            previousSentBytes = sentMessageBytes.get();
            previousReceivedBytes = receivedMessageBytes.get();
            this.connection = new Snmp(transport);
            transport.listen();
            for(GroupConfiguration gc : device.getDeviceConfiguration().getGroupConfigurationList()) {
                TimerTask task = buildScheduledPollingTask(gc);
                this.pollingTasks.add(task);
                this.deviceTimer.schedule(task, 0, gc.getPollingTime());
            }
            updateConnectionStatus(TransportConnectionStatus.OPEN);
            updateAlarmState(groupHealth.isEmpty() ? AlarmState.NOT_APPLICABLE : AlarmState.NOT_CHECKED);
        } catch (IOException | RuntimeException e) {
            this.pollingTasks.forEach(TimerTask::cancel);
            this.pollingTasks.clear();
            this.deviceTimer.purge();
            try {
                if (this.connection != null) {
                    this.connection.close();
                } else if (transport != null) {
                    transport.close();
                }
            } catch (IOException | RuntimeException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            this.connection = null;
            LOG.log(Level.WARNING, "Cannot start SNMP session for " + getName(), e);
            updateConnectionStatus(TransportConnectionStatus.ERROR);
            updateAlarmState(AlarmState.ERROR);
        }
    }

    private TimerTask buildScheduledPollingTask(GroupConfiguration group) {
        TimerTask poll = buildTimerTask(group);
        Snmp session = connection;
        AtomicBoolean pending = new AtomicBoolean();
        return new TimerTask() {
            @Override
            public void run() {
                long scheduled = scheduledExecutionTime();
                if (scheduled > 0) {
                    long lateness = Math.max(0, System.currentTimeMillis() - scheduled);
                    synchronized (SnmpTransportConnector.this) {
                        PollMetrics metrics = pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics());
                        metrics.lastTimerLatenessMs = lateness;
                        if (lateness >= group.getPollingTime()) ++metrics.latePolls;
                    }
                }
                if (!pending.compareAndSet(false, true)) {
                    synchronized (SnmpTransportConnector.this) {
                        ++pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics()).coalesced;
                    }
                    return;
                }
                long enqueued = System.nanoTime();
                try {
                    pollWorkers.execute(() -> {
                        try {
                            synchronized (SnmpTransportConnector.this) {
                                pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics()).lastQueueNanos = System.nanoTime() - enqueued;
                            }
                            poll.run();
                        } finally {
                            pending.set(false);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    pending.set(false);
                    synchronized (SnmpTransportConnector.this) {
                        ++pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics()).rejected;
                    }
                    LOG.log(Level.WARNING, "SNMP polling work rejected for group " + group.getName(), e);
                    try {
                        reportPollFailure(session, group);
                    } catch (RuntimeException reportFailure) {
                        LOG.log(Level.SEVERE, "Cannot report rejected SNMP polling work for " + group.getName(), reportFailure);
                    }
                }
            }
        };
    }

    private TimerTask buildTimerTask(GroupConfiguration group) {
        Snmp scheduledConnection = connection;
        return new TimerTask() {
            @Override
            public void run() {
                try {
                    runPolling();
                } catch (RuntimeException e) {
                    LOG.log(Level.SEVERE, "SNMP polling task failed for group " + group.getName(), e);
                    try {
                        reportPollFailure(scheduledConnection, group);
                    } catch (RuntimeException reportFailure) {
                        LOG.log(Level.SEVERE, "Cannot report SNMP polling failure for group " + group.getName(), reportFailure);
                    }
                }
            }

            private void runPolling() {
                Snmp theConnection;
                synchronized (SnmpTransportConnector.this) {
                    theConnection = scheduledConnection;
                    if (theConnection == null || connection != theConnection || closing || disposed) {
                        return;
                    }
                    GroupHealth previous = groupHealth.getOrDefault(group, new GroupHealth(GroupState.UNINITIALIZED, null, null, 0));
                    groupHealth.put(group, new GroupHealth(previous.state(), Instant.now(), previous.lastSuccessfulPdu(), previous.validSamples()));
                    ++pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics()).attempts;
                }
                long started = System.nanoTime();
                try {
                    PDU request = group.preparePollRequest();
                    if (request.size() == 0 && group.hasUnresolvedMappings()) {
                        reportPollFailure(theConnection, group);
                        return;
                    }
                    PollResult result = pollBatches(theConnection, group, request);
                    if (result == null) {
                        return;
                    }
                    if (!beginCallback(theConnection)) {
                        return;
                    }
                    try {
                        handlePollResult(group, request, result);
                    } finally {
                        endCallback();
                    }
                } catch (IOException e) {
                    LOG.log(Level.WARNING, "Request to endpoint " + device.getConnectionString() + " returned an exception for group " + group.getName() + ": " + e.getMessage(), e);
                    try {
                        reportPollFailure(theConnection, group);
                    } finally {
                        stopSession(false, theConnection, true);
                    }
                } catch (Exception e) {
                    LOG.log(Level.WARNING, "Request to endpoint " + device.getConnectionString() + " returned an unknown exception for group " + group.getName() + ": " + e.getMessage(), e);
                    reportPollFailure(theConnection, group);
                } finally {
                    synchronized (SnmpTransportConnector.this) {
                        pollMetrics.get(group).lastDurationNanos = System.nanoTime() - started;
                    }
                }
            }
        };
    }

    private void handlePollResult(GroupConfiguration group, PDU request, PollResult pollResult) {
        if (pollResult.successfulResponses() == 0) {
            updateGroupHealth(group, GroupState.FAILED, 0, false);
            return;
        }
        Instant generationTime = Instant.now();
        ResponseEvent<?> responseEvent = new ResponseEvent<>(this, null, request, pollResult.response(), null);
        GroupConfiguration.MappingResult result = group.mapResponseWithStatus(device, responseEvent, generationTime);
        synchronized (this) {
            PollMetrics metrics = pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics());
            metrics.invalid += result.invalidCount();
            metrics.missing += result.missingCount();
            metrics.unknown += result.unknownCount();
            if (!result.samples().isEmpty()) metrics.lastValidSample = generationTime;
        }
        injectSamples(result.samples());
        boolean complete = !group.hasUnresolvedMappings() && pollResult.failedRequests() == 0 && result.complete()
                && (group.getOidEntryList().isEmpty() || !result.samples().isEmpty());
        if (!complete) {
            LOG.warning("Partial SNMP acquisition for group " + group.getName() + ": invalid=" + result.invalidCount()
                    + ", missing=" + result.missingCount() + ", unknown=" + result.unknownCount());
        }
        updateGroupHealth(group, complete ? GroupState.HEALTHY : GroupState.PARTIAL, result.samples().size(), true);
    }

    private record PollResult(PDU response, int successfulResponses, int failedRequests) { }

    private PollResult pollBatches(Snmp session, GroupConfiguration group, PDU request) throws IOException {
        int bindingLimit;
        synchronized (this) {
            bindingLimit = Math.min(group.getMaxBindings(), learnedBatchLimits.getOrDefault(group, group.getMaxBindings()));
        }
        Deque<PDU> pending = initialBatches(request, bindingLimit, group.getMaxPduBytes());
        long attemptLimit = Math.max(1L, 3L * request.size() + pending.size() + 1);
        long attempts = 0;
        int successful = 0;
        int failed = 0;
        PDU combined = new PDU();
        combined.setType(PDU.RESPONSE);
        while (!pending.isEmpty()) {
            if (!isCurrentSession(session)) {
                return null;
            }
            if (++attempts > attemptLimit) {
                LOG.warning("SNMP polling retry limit reached for group " + group.getName());
                ++failed;
                break;
            }
            PDU batch = pending.removeFirst();
            ResponseEvent<?> event;
            long requestStarted = System.nanoTime();
            synchronized (this) {
                ++pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics()).getRequests;
            }
            try {
                event = sendRequest(session, batch, target);
            } catch (IOException e) {
                synchronized (this) {
                    ++pollMetrics.get(group).transportFailures;
                }
                throw e;
            } finally {
                synchronized (this) {
                    pollMetrics.get(group).lastRequestNanos = System.nanoTime() - requestStarted;
                }
            }
            if (!isCurrentSession(session)) {
                return null;
            }
            if (event == null || (event.getResponse() == null && event.getError() == null)) {
                synchronized (this) {
                    ++pollMetrics.get(group).timeouts;
                }
                LOG.warning("SNMP GET timed out for group " + group.getName());
                throw new IOException("SNMP GET timed out for group " + group.getName());
            }
            if (event.getError() != null && event.getResponse() == null) {
                synchronized (this) {
                    ++pollMetrics.get(group).transportFailures;
                }
                throw new IOException("SNMP GET transport failed for group " + group.getName(), event.getError());
            }
            if (group.isDistributePdu()) {
                if (!beginCallback(session)) {
                    return null;
                }
                try {
                    distributeRawData(event, Instant.now(), group);
                } finally {
                    endCallback();
                }
            }
            PDU response = event.getResponse();
            if (event.getError() != null || response.getType() != PDU.RESPONSE) {
                if (event.getError() != null) {
                    synchronized (this) {
                        ++pollMetrics.get(group).transportFailures;
                    }
                    throw new IOException("SNMP GET transport failed for group " + group.getName(), event.getError());
                }
                ++failed;
                continue;
            }
            if (response.getErrorStatus() == PDU.tooBig && response.getErrorIndex() == 0 && batch.size() > 1) {
                int middle = batch.size() / 2;
                pending.addFirst(copyRequest(batch, batch.getVariableBindings().subList(middle, batch.size())));
                pending.addFirst(copyRequest(batch, batch.getVariableBindings().subList(0, middle)));
                synchronized (this) {
                    learnedBatchLimits.merge(group, (batch.size() + 1) / 2, Math::min);
                }
                continue;
            }
            int index = response.getErrorIndex();
            if (device.getVersion() == SnmpVersionEnum.V1 && response.getErrorStatus() == PDU.noSuchName
                    && index > 0 && index <= batch.size()) {
                LOG.warning("SNMPv1 OID unavailable in group " + group.getName() + ": " + batch.get(index - 1).getOid());
                ++failed;
                if (batch.size() > 1) {
                    PDU remainder = new PDU(batch);
                    remainder.remove(index - 1);
                    remainder.setRequestID(new Integer32(0));
                    pending.addFirst(remainder);
                }
                continue;
            }
            if (response.getErrorStatus() != PDU.noError || index != 0) {
                String oid = index > 0 && index <= batch.size() ? batch.get(index - 1).getOid().toString() : "unknown";
                LOG.warning("SNMP GET failed for group " + group.getName() + ": status=" + response.getErrorStatus()
                        + ", index=" + index + ", OID=" + oid);
                ++failed;
                continue;
            }
            Set<OID> expected = new HashSet<>();
            for (VariableBinding binding : batch.getVariableBindings()) {
                expected.add(binding.getOid());
            }
            for (VariableBinding binding : response.getVariableBindings()) {
                if (binding == null || !expected.contains(binding.getOid())) {
                    ++failed;
                    LOG.warning("Unexpected SNMP response binding in group " + group.getName());
                } else {
                    combined.add(binding);
                }
            }
            ++successful;
        }
        return new PollResult(combined, successful, failed);
    }

    private synchronized boolean isCurrentSession(Snmp session) {
        return !closing && !disposed && connection == session;
    }

    private static Deque<PDU> initialBatches(PDU request, int maxBindings, int maxPduBytes) {
        Deque<PDU> batches = new ArrayDeque<>();
        if (request.size() <= maxBindings && maxRequestPduLength(request) <= maxPduBytes) {
            batches.add(request);
            return batches;
        }
        PDU batch = copyRequest(request, List.of());
        for (VariableBinding binding : request.getVariableBindings()) {
            batch.add(binding);
            if (batch.size() > maxBindings || maxRequestPduLength(batch) > maxPduBytes) {
                batch.remove(batch.size() - 1);
                if (batch.size() == 0) {
                    throw new IllegalArgumentException("An SNMP GET binding exceeds the configured PDU size");
                }
                batches.addLast(batch);
                batch = copyRequest(request, List.of(binding));
                if (maxRequestPduLength(batch) > maxPduBytes) {
                    throw new IllegalArgumentException("An SNMP GET binding exceeds the configured PDU size");
                }
            }
        }
        if (batch.size() > 0) {
            batches.addLast(batch);
        }
        return batches;
    }

    private static PDU copyRequest(PDU template, List<? extends VariableBinding> bindings) {
        PDU copy = new PDU(template);
        copy.clear();
        copy.addAll(bindings);
        return copy;
    }

    private static int maxRequestPduLength(PDU request) {
        PDU sized = new PDU(request);
        sized.setRequestID(new Integer32(Integer.MAX_VALUE));
        return sized.getBERLength();
    }

    private synchronized void resetGroupHealth() {
        groupHealth.clear();
        ++groupHealthVersion;
        for (GroupConfiguration group : device.getDeviceConfiguration().getGroupConfigurationList()) {
            groupHealth.put(group, new GroupHealth(GroupState.UNINITIALIZED, null, null, 0));
        }
    }

    private void updateGroupHealth(GroupConfiguration group, GroupState state, int samples, boolean successfulPdu) {
        synchronized (this) {
            GroupHealth previous = groupHealth.getOrDefault(group, new GroupHealth(GroupState.UNINITIALIZED, null, null, 0));
            groupHealth.put(group, new GroupHealth(state, previous.lastAttempt(),
                    successfulPdu ? Instant.now() : previous.lastSuccessfulPdu(), samples));
            PollMetrics metrics = pollMetrics.computeIfAbsent(group, ignored -> new PollMetrics());
            if (state == GroupState.HEALTHY) ++metrics.healthy;
            else if (state == GroupState.PARTIAL) ++metrics.partial;
            else if (state == GroupState.FAILED) ++metrics.failed;
            ++groupHealthVersion;
        }
        for (;;) {
            AlarmState aggregate;
            long version;
            synchronized (this) {
                version = groupHealthVersion;
                boolean failed = groupHealth.values().stream().anyMatch(h -> h.state() == GroupState.FAILED || h.state() == GroupState.PARTIAL);
                boolean uninitialized = groupHealth.values().stream().anyMatch(h -> h.state() == GroupState.UNINITIALIZED);
                aggregate = failed ? AlarmState.ALARM : uninitialized ? AlarmState.NOT_CHECKED : AlarmState.NOMINAL;
            }
            updateAlarmState(aggregate);
            synchronized (this) {
                if (version == groupHealthVersion) {
                    return;
                }
            }
        }
    }

    private void distributeRawData(ResponseEvent<?> responseEvent, Instant generationTime, GroupConfiguration group) {
        if(!group.isDistributePdu()) {
            return;
        }
        try {
            PDU response = responseEvent.getResponse();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            response.encodeBER(bos);
            bos.close();
            byte[] serialize = bos.toByteArray();
            RawData rd = new RawData(rawDataBroker.nextRawDataId(), generationTime, group.getName(),
                    SnmpDriver.SNMP_MESSAGE_TYPE, device.getName(), device.getName(), Quality.GOOD, null, serialize,
                    generationTime, driverName, true, null);
            rd.setData(response);
            rawDataBroker.distribute(Collections.singletonList(rd));
        } catch (ReatmetricException e) {
            LOG.log(Level.SEVERE, "Error while distributing SNMP PDU from route " + device.getName(), e);
        } catch (IOException e) {
            LOG.log(Level.SEVERE, "Error while encoding SNMP PDU for distribution from route " + device.getName(), e);
        }
    }

    private void injectSamples(List<ParameterSample> parameterSamples) {
        this.processingModel.injectParameters(parameterSamples);
    }

    private ResponseEvent<?> sendRequest(Snmp theConnection, PDU request, Target<Address> requestTarget) throws IOException {
        return theConnection.send(request, requestTarget.duplicate());
    }

    private ResponseEvent<?> sendSetRequest(Snmp theConnection, PDU request) throws IOException, CommandExpiredException {
        Target<Address> requestTarget = setTarget.duplicate();
        CommandTask command = activeCommand.get();
        if (command != null && command.isExpired()) {
            throw new CommandExpiredException();
        }
        long start = System.nanoTime();
        synchronized (this) {
            ++setRequests;
        }
        try {
            return theConnection.send(request, requestTarget);
        } finally {
            synchronized (this) {
                lastSetRequestNanos = System.nanoTime() - start;
            }
        }
    }

    private static final class CommandExpiredException extends Exception { }

    @Override
    protected void doDisconnect() {
        stopSession(false, null, false);
    }

    @Override
    protected void doDispose() {
        stopSession(true, null, false);
    }

    private void stopSession(boolean disposing, Snmp expectedSession, boolean error) {
        if (callbackDepth.get() != 0) {
            throw new IllegalStateException("Cannot stop an SNMP connector from its own callback");
        }
        Snmp oldConnection;
        List<CommandTask> cancelledCommands = new ArrayList<>();
        synchronized (this) {
            while (closing) {
                if (stoppingThread == Thread.currentThread()) {
                    throw new IllegalStateException("Cannot recursively stop an SNMP connector");
                }
                waitForLifecycleChange();
            }
            if (expectedSession != null && connection != expectedSession) {
                return;
            }
            if (disposing) {
                disposed = true;
                deviceTimer.cancel();
                pollWorkers.shutdown();
                commandWorker.shutdown();
                commandDeadlines.shutdown();
            }
            oldConnection = connection;
            for (CommandTask command : commands.values()) {
                if (!command.running) {
                    command.cancelled = true;
                    command.cancel();
                    if (command.deadline != null) command.deadline.cancel(false);
                    commandWorker.remove(command);
                    cancelledCommands.add(command);
                }
            }
            if (oldConnection == null && cancelledCommands.isEmpty()) {
                return;
            }
            closing = true;
            stoppingThread = Thread.currentThread();
            connection = null;
            pollingTasks.forEach(TimerTask::cancel);
            pollingTasks.clear();
            deviceTimer.purge();
        }
        RuntimeException failure = null;
        if (oldConnection != null) {
            updateConnectionStatus(TransportConnectionStatus.DISCONNECTING);
            try {
                oldConnection.close();
            } catch (IOException ex) {
                LOG.log(Level.WARNING, "Cannot close SNMP session for " + getName(), ex);
                failure = new UncheckedIOException(ex);
            } catch (RuntimeException ex) {
                failure = ex;
            }
        }
        try {
            failure = reportCancelledCommands(cancelledCommands, failure);
            List<CommandTask> failedInFlight = new ArrayList<>();
            synchronized (this) {
                while (activeCallbacks != 0) {
                    waitForLifecycleChange();
                }
                for (CommandTask command : commands.values()) {
                    if (!command.running && !cancelledCommands.contains(command)) {
                        failedInFlight.add(command);
                    }
                }
            }
            failure = reportCancelledCommands(failedInFlight, failure);
            if (!error) updateConnectionStatus(TransportConnectionStatus.IDLE);
            synchronized (this) {
                groupHealth.clear();
                ++groupHealthVersion;
            }
            updateAlarmState(error ? AlarmState.ERROR : AlarmState.NOT_APPLICABLE);
        } finally {
            synchronized (this) {
                closing = false;
                stoppingThread = null;
                if (error && !disposed) updateConnectionStatus(TransportConnectionStatus.ERROR);
                notifyAll();
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private RuntimeException reportCancelledCommands(List<CommandTask> cancelledCommands, RuntimeException failure) {
        for (CommandTask command : cancelledCommands) {
            try {
                reportUnknownAfterShutdown(command.key.activityId(), command.key.occurrenceId(), command.cancellationReason);
                synchronized (this) {
                    commands.remove(command.key, command);
                }
            } catch (RuntimeException e) {
                LOG.log(Level.SEVERE, "Cannot report cancellation for SNMP activity " + command.key, e);
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        return failure;
    }

    private void reportCancelledCommand(CommandTask command) {
        if (command.dispatchFailure != null) {
            throw new IllegalStateException("SNMP activity progress failed; its outcome requires reconciliation for " + command.key,
                    command.dispatchFailure);
        }
        Instant time = Instant.now();
        if (!command.releaseReported) {
            reportActivityState(command.key.activityId(), command.key.occurrenceId(), time,
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME,
                    ActivityReportState.PENDING, ActivityOccurrenceState.TRANSMISSION);
            command.releaseReported = true;
        }
        reportActivityState(command.key.activityId(), command.key.occurrenceId(), Instant.now(),
                ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME,
                ActivityReportState.FATAL, ActivityOccurrenceState.RELEASE, command.cancellationReason);
        synchronized (this) {
            commands.remove(command.key, command);
        }
    }

    private void reportUnknownAfterShutdown(int activityId, IUniqueId occurrenceId, String reason) {
        reportActivityState(activityId, occurrenceId, Instant.now(), ActivityOccurrenceState.EXECUTION,
                EXECUTION_REPORT_NAME, ActivityReportState.UNKNOWN, ActivityOccurrenceState.EXECUTION, reason);
    }

    private void waitForLifecycleChange() {
        boolean interrupted = false;
        for (;;) {
            try {
                wait();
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
    public void abort() throws TransportException, RemoteException {
        disconnect();
    }

    public synchronized void executeActivity(IActivityHandler.ActivityInvocation activityInvocation) throws ActivityHandlingException {
        if(device.getSetCommandConfiguration() == null) {
            throw new ActivityHandlingException("No device set-command configuration provided, connector " + getName() + " cannot forward");
        }
        if(connection == null || closing || disposed || getConnectionStatus() != TransportConnectionStatus.OPEN) {
            throw new ActivityHandlingException("Connector " + getName() + " not started");
        }
        if(!activityInvocation.getPath().asString().equals(device.getSetCommandConfiguration().getPath())) {
            throw new ActivityHandlingException("Activity occurrence of path " + activityInvocation.getPath() + " provided to connector " + getName() + ", " +
                    "but the device configuration set command is specified as " + device.getSetCommandConfiguration().getPath() + ": activity occurrence cannot be " +
                    "processed by this connector");
        }
        if (commands.size() >= device.getSetCommandConfiguration().getMaxPending()) {
            ++rejectedCommands;
            throw new ActivityHandlingException("SNMP SET queue is full for " + getName());
        }
        ActivityKey key = new ActivityKey(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId());
        if (commands.containsKey(key)) {
            throw new ActivityHandlingException("Activity occurrence is already queued or executing on " + getName());
        }
        CommandTask task = new CommandTask(key, activityInvocation, connection);
        commands.put(key, task);
        try {
            task.deadline = commandDeadlines.schedule(() -> expireCommand(task),
                    device.getSetCommandConfiguration().getMaxQueueAge(), TimeUnit.MILLISECONDS);
            this.commandWorker.execute(task);
            commandHighWater = Math.max(commandHighWater, commands.size());
        } catch (RejectedExecutionException e) {
            commands.remove(key);
            if (task.deadline != null) task.deadline.cancel(false);
            ++rejectedCommands;
            throw new ActivityHandlingException("SNMP scheduler is not accepting activities for " + getName(), e);
        }
    }

    private void expireCommand(CommandTask command) {
        synchronized (this) {
            if (command.running || command.cancelled || commands.get(command.key) != command || !command.isExpired()
                    || !beginCallback(command.session)) {
                return;
            }
            command.running = true;
            command.cancelled = true;
            command.cancellationReason = "NOT_SENT: queued SET expired before transmission";
            command.cancel();
            if (command.deadline != null) command.deadline.cancel(false);
            commandWorker.remove(command);
            ++expiredCommands;
        }
        try {
            reportCancelledCommand(command);
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Cannot report expired SNMP activity " + command.key, e);
        } finally {
            synchronized (this) {
                command.running = false;
            }
            endCallback();
        }
    }

    synchronized List<DebugInformation> commandDebugInfo() {
        long now = System.nanoTime();
        long oldestNanos = 0;
        int queued = 0;
        for (CommandTask command : commands.values()) {
            if (!command.running && !command.cancelled) {
                ++queued;
                oldestNanos = Math.max(oldestNanos, now - command.admittedNanos);
            }
        }
        int limit = device.getSetCommandConfiguration() == null ? 0 : device.getSetCommandConfiguration().getMaxPending();
        List<DebugInformation> result = new ArrayList<>(List.of(DebugInformation.of(getName(), "Accepted SETs", commands.size(), limit, null),
                DebugInformation.of(getName(), "Queued SETs", queued, limit, null),
                DebugInformation.of(getName(), "SET high water", commandHighWater, limit, null),
                DebugInformation.of(getName(), "Oldest queued SET age", TimeUnit.NANOSECONDS.toMillis(oldestNanos), null, "ms"),
                DebugInformation.of(getName(), "Rejected SETs", rejectedCommands, null, null),
                DebugInformation.of(getName(), "Expired SETs", expiredCommands, null, null),
                DebugInformation.of(getName(), "SET requests", setRequests, null, null),
                DebugInformation.of(getName(), "Last SET request duration", TimeUnit.NANOSECONDS.toMillis(lastSetRequestNanos), null, "ms"),
                DebugInformation.of(getName(), "Last SET queue delay", TimeUnit.NANOSECONDS.toMillis(lastSetQueueNanos), null, "ms"),
                DebugInformation.of(getName(), "Last SET admission to dispatch end", TimeUnit.NANOSECONDS.toMillis(lastSetDispatchNanos), null, "ms"),
                DebugInformation.of(getName(), "SNMP message bytes sent", sentMessageBytes.get(), null, "bytes"),
                DebugInformation.of(getName(), "SNMP message bytes received", receivedMessageBytes.get(), null, "bytes")));
        for (var entry : pollMetrics.entrySet()) {
            String name = getName() + "/" + entry.getKey().getName();
            PollMetrics metrics = entry.getValue();
            result.add(DebugInformation.of(name, "Poll attempts", metrics.attempts, null, null));
            result.add(DebugInformation.of(name, "Successful polls", metrics.healthy, null, null));
            result.add(DebugInformation.of(name, "Partial polls", metrics.partial, null, null));
            result.add(DebugInformation.of(name, "Failed polls", metrics.failed, null, null));
            result.add(DebugInformation.of(name, "Invalid bindings", metrics.invalid, null, null));
            result.add(DebugInformation.of(name, "Missing bindings", metrics.missing, null, null));
            result.add(DebugInformation.of(name, "Unexpected bindings", metrics.unknown, null, null));
            result.add(DebugInformation.of(name, "Last poll duration", TimeUnit.NANOSECONDS.toMillis(metrics.lastDurationNanos), null, "ms"));
            result.add(DebugInformation.of(name, "GET requests", metrics.getRequests, null, null));
            result.add(DebugInformation.of(name, "GET timeouts", metrics.timeouts, null, null));
            result.add(DebugInformation.of(name, "GET transport failures", metrics.transportFailures, null, null));
            result.add(DebugInformation.of(name, "Last GET duration", TimeUnit.NANOSECONDS.toMillis(metrics.lastRequestNanos), null, "ms"));
            result.add(DebugInformation.of(name, "Coalesced polls", metrics.coalesced, null, null));
            result.add(DebugInformation.of(name, "Rejected polls", metrics.rejected, null, null));
            result.add(DebugInformation.of(name, "Last poll queue delay", TimeUnit.NANOSECONDS.toMillis(metrics.lastQueueNanos), null, "ms"));
            result.add(DebugInformation.of(name, "Last timer lateness", metrics.lastTimerLatenessMs, null, "ms"));
            result.add(DebugInformation.of(name, "Polls late by a period", metrics.latePolls, null, null));
            result.add(DebugInformation.of(name, "Last valid sample time", metrics.lastValidSample == null ? null : metrics.lastValidSample.toString(), null, "UTC"));
        }
        return List.copyOf(result);
    }

    private synchronized boolean beginCallback(Snmp session) {
        if (session == null || closing || disposed || connection != session) {
            return false;
        }
        ++activeCallbacks;
        callbackDepth.set(callbackDepth.get() + 1);
        return true;
    }

    private synchronized void endCallback() {
        int depth = callbackDepth.get() - 1;
        if (depth == 0) {
            callbackDepth.remove();
        } else {
            callbackDepth.set(depth);
        }
        --activeCallbacks;
        notifyAll();
    }

    private void reportPollFailure(Snmp session, GroupConfiguration group) {
        if (beginCallback(session)) {
            try {
                updateGroupHealth(group, GroupState.FAILED, 0, false);
            } finally {
                endCallback();
            }
        }
    }

    private void dispatchActivity(IActivityHandler.ActivityInvocation activityInvocation, Snmp admittedConnection) {
        if (!beginCallback(admittedConnection)) {
            Instant time = Instant.now();
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.PENDING,
                    ActivityOccurrenceState.TRANSMISSION);
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.RELEASE, "NOT_SENT: admission session is no longer available");
            return;
        }
        try {
            dispatchActiveActivity(activityInvocation, admittedConnection);
        } finally {
            endCallback();
        }
    }

    private void dispatchActiveActivity(IActivityHandler.ActivityInvocation activityInvocation, Snmp admittedConnection) {
        // Notify attempt to dispatch
        reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.PENDING,
                ActivityOccurrenceState.TRANSMISSION);
        // Get the connection
        Snmp theConnection;
        synchronized (SnmpTransportConnector.this) {
            theConnection = connection;
        }
        if (theConnection == null || theConnection != admittedConnection) {
            reportUnknownAfterShutdown(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    "NOT_SENT: admission session is no longer available");
            return;
        }

        PDU request = encodeSetRequest(activityInvocation);
        if(request == null) {
            LOG.severe("Cannot encode SNMP SET for activity " + activityInvocation.getPath());
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.RELEASE, "NOT_SENT: invalid SET arguments");
            return;
        }
        reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.OK,
                ActivityOccurrenceState.EXECUTION);
        reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                ActivityOccurrenceState.EXECUTION, EXECUTION_REPORT_NAME, ActivityReportState.PENDING,
                ActivityOccurrenceState.EXECUTION);
        ResponseEvent<?> responseEvent;
        try {
            responseEvent = sendSetRequest(theConnection, request);
        } catch (CommandExpiredException e) {
            synchronized (this) {
                ++expiredCommands;
            }
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                    ActivityOccurrenceState.EXECUTION, EXECUTION_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.EXECUTION, "NOT_SENT: SET expired before transmission");
            return;
        } catch (IOException | RuntimeException e) {
            LOG.log(Level.SEVERE, "SNMP SET transport failed for activity " + activityInvocation.getPath(), e);
            if (!isCurrentSession(admittedConnection)) {
                reportUnknownAfterShutdown(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        "UNKNOWN: session closed while SET was in flight");
                return;
            }
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                    ActivityOccurrenceState.EXECUTION, EXECUTION_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.EXECUTION, "UNKNOWN: transport failed after SET was handed to SNMP; the operation may have been applied");
            return;
        }
        if (!isCurrentSession(admittedConnection)) {
            reportUnknownAfterShutdown(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    "UNKNOWN: session closed while SET was in flight");
            return;
        }
        if (isSuccessfulSetResponse(request, responseEvent)) {
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                    ActivityOccurrenceState.EXECUTION, EXECUTION_REPORT_NAME, ActivityReportState.OK,
                    ActivityOccurrenceState.VERIFICATION);
        } else {
            String outcome = "UNKNOWN: no valid SET response was received; the operation may have been applied";
            if (responseEvent != null && responseEvent.getResponse() != null) {
                PDU response = responseEvent.getResponse();
                int index = response.getErrorIndex();
                String oid = index > 0 && index <= request.size() ? request.get(index - 1).getOid().toString() : "unknown";
                LOG.warning("SNMP SET failed or returned an invalid response: status=" + response.getErrorStatus()
                        + ", index=" + index + ", OID=" + oid);
                if (responseEvent.getError() == null && response.getType() == PDU.RESPONSE
                        && response.getErrorStatus() != PDU.noError && response.getErrorStatus() != PDU.commitFailed
                        && response.getErrorStatus() != PDU.undoFailed) {
                    outcome = "REJECTED: SNMP status=" + response.getErrorStatus() + ", index=" + index + ", OID=" + oid;
                } else if (response.getErrorStatus() == PDU.commitFailed || response.getErrorStatus() == PDU.undoFailed) {
                    outcome = "UNKNOWN: SNMP SET commit or undo failed; the operation may be partially applied, status="
                            + response.getErrorStatus() + ", index=" + index + ", OID=" + oid;
                }
            }
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), Instant.now(),
                    ActivityOccurrenceState.EXECUTION, EXECUTION_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.EXECUTION, outcome);
        }
    }

    TransportMapping<?> createTransport() throws IOException {
        return target.getAddress() instanceof TcpAddress ? new DefaultTcpTransportMapping() : new DefaultUdpTransportMapping();
    }

    private boolean isSuccessfulSetResponse(PDU request, ResponseEvent<?> event) {
        if (event == null || event.getError() != null || event.getResponse() == null) {
            return false;
        }
        PDU response = event.getResponse();
        if (response.getType() != PDU.RESPONSE || response.getErrorStatus() != PDU.noError
                || response.getErrorIndex() != 0 || response.size() != request.size()) {
            return false;
        }
        for (int i = 0; i < request.size(); ++i) {
            if (!request.get(i).getOid().equals(response.get(i).getOid())) {
                return false;
            }
        }
        return true;
    }

    private PDU encodeSetRequest(IActivityHandler.ActivityInvocation activityInvocation) {
        try {
            PDU pdu = new PDU();
            Object oidArgument = activityInvocation.getArguments().get("OID");
            if (!(oidArgument instanceof String oid) || !oid.matches("\\.?[0-9]+(\\.[0-9]+)+")) {
                throw new IllegalArgumentException("OID must be a dotted numeric OID");
            }
            OID theOid = new OID(oid);
            if (!theOid.isValid()) {
                throw new IllegalArgumentException("invalid OID");
            }
            Object value = activityInvocation.getArguments().get("Value");
            Variable theVar;
            if(value == null) {
                throw new IllegalArgumentException("Value is required");
            } else if(value instanceof String) {
                theVar = new OctetString((String) value);
            } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long
                    || value instanceof BigInteger || value instanceof BigDecimal || value instanceof Float || value instanceof Double) {
                theVar = new Integer32(new BigDecimal(value.toString()).intValueExact());
            } else {
                throw new IllegalArgumentException("value type " + value.getClass().getSimpleName() + " not supported");
            }
            pdu.setVariableBindings(Collections.singletonList(new VariableBinding(theOid, theVar)));
            pdu.setType(PDU.SET);
            return pdu;
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Cannot encode SNMP set request: " + e.getMessage(), e);
            return null;
        }
    }

    public void reportActivityState(int activityId, IUniqueId activityOccurrenceId, Instant time, ActivityOccurrenceState state, String releaseReportName, ActivityReportState status, ActivityOccurrenceState nextState) {
        reportActivityState(activityId, activityOccurrenceId, time, state, releaseReportName, status, nextState, null);
    }

    private void reportActivityState(int activityId, IUniqueId activityOccurrenceId, Instant time, ActivityOccurrenceState state,
                                     String reportName, ActivityReportState status, ActivityOccurrenceState nextState, Object result) {
        processingModel.reportActivityProgress(ActivityProgress.of(activityId, activityOccurrenceId, reportName, time, state, null, status, nextState, result));
    }
}
