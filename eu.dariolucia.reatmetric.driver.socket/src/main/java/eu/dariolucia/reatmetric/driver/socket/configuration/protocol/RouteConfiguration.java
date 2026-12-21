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

package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceReport;
import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.IUniqueId;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.exceptions.ActivityHandlingException;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.processing.input.EventOccurrence;
import eu.dariolucia.reatmetric.api.processing.input.ParameterSample;
import eu.dariolucia.reatmetric.api.rawdata.Quality;
import eu.dariolucia.reatmetric.api.rawdata.RawData;
import eu.dariolucia.reatmetric.api.value.StringUtil;
import eu.dariolucia.reatmetric.api.value.ValueUtil;
import eu.dariolucia.reatmetric.driver.socket.SocketDriver;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ConnectionType;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.InitType;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.ProtocolType;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.BinaryMessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.MessageDefinition;
import jakarta.xml.bind.annotation.*;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

@XmlAccessorType(XmlAccessType.FIELD)
public class RouteConfiguration {

    private static final Logger LOG = Logger.getLogger(RouteConfiguration.class.getName());

    @XmlAttribute(required = true)
    private String name;

    @XmlAttribute(name = "entity-offset")
    private int entityOffset = 0;

    // If this is true, it means that the execution of this command must complete, before freeing up the connection to send the next one
    @XmlAttribute(name = "command-lock")
    private boolean commandLock = true;

    @XmlAttribute
    private boolean live = true;

    @XmlAttribute(name = "queue-capacity")
    private int queueCapacity = 1024;

    @XmlElementWrapper(name = "activity-types")
    @XmlElement(name="type")
    private List<String> activityTypes = new LinkedList<>();

    @XmlElement(name = "inbound")
    private List<InboundMessageMapping> inboundMessageMappings = new LinkedList<>();

    @XmlElement(name = "outbound")
    private List<OutboundMessageMapping> outboundMessageMappings = new LinkedList<>();

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<InboundMessageMapping> getInboundMessages() {
        return inboundMessageMappings;
    }

    public void setInboundMessages(List<InboundMessageMapping> inboundMessageMappings) {
        this.inboundMessageMappings = inboundMessageMappings;
    }

    public List<OutboundMessageMapping> getOutboundMessages() {
        return outboundMessageMappings;
    }

    public void setOutboundMessages(List<OutboundMessageMapping> outboundMessageMappings) {
        this.outboundMessageMappings = outboundMessageMappings;
    }

    public int getEntityOffset() {
        return entityOffset;
    }

    public void setEntityOffset(int entityOffset) {
        this.entityOffset = entityOffset;
    }

    public List<String> getActivityTypes() {
        return activityTypes;
    }

    public void setActivityTypes(List<String> activityTypes) {
        this.activityTypes = activityTypes;
    }

    public boolean isCommandLock() {
        return commandLock;
    }

    public void setCommandLock(boolean commandLock) {
        this.commandLock = commandLock;
    }

    public boolean isLive() {
        return live;
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
    }

    public void setLive(boolean live) {
        this.live = live;
    }

    /* ***************************************************************
     * Internal operations
     * ***************************************************************/

    @XmlTransient
    private AbstractConnectionConfiguration parentConnection;
    // <MessageDefinition ID>_<secondary ID> as key

    @XmlTransient
    private final Map<String, List<InboundMessageMapping>> messageId2mapping = new TreeMap<>();

    @XmlTransient
    private Map<Integer, OutboundMessageMapping> activityMappings = Map.of();

    @XmlTransient
    private List<MessageDefinition<?>> inboundDefinitions = List.of();

    @XmlTransient
    private volatile boolean shuttingDown;

    @XmlTransient
    private IDataProcessor dataProcessor;

    @XmlTransient
    private final Map<OutboundMessageMapping, CommandTracker> outboundMessage2lastCommand = new ConcurrentHashMap<>();

    @XmlTransient
    private volatile CommandTracker lastDispatchedCommand = null;

    @XmlTransient
    private final Map<VerificationKey, List<CommandTracker>> progressMessageId2commandTracker = new HashMap<>();

    record VerificationKey(String messageId, String secondaryId) { }

    @XmlTransient
    private final List<CommandTracker> activeCommandTrackers = new CopyOnWriteArrayList<>();

    @XmlTransient private final java.util.concurrent.atomic.AtomicLong verificationTimeouts = new java.util.concurrent.atomic.AtomicLong();
    @XmlTransient private final java.util.concurrent.atomic.AtomicLong identificationFailures = new java.util.concurrent.atomic.AtomicLong();
    @XmlTransient private final java.util.concurrent.atomic.AtomicLong decodeFailures = new java.util.concurrent.atomic.AtomicLong();

    public int getActiveTrackerCount() { return activeCommandTrackers.size(); }
    public long getVerificationTimeoutCount() { return verificationTimeouts.get(); }
    public long getIdentificationFailureCount() { return identificationFailures.get(); }
    public long getDecodeFailureCount() { return decodeFailures.get(); }

    @XmlTransient
    private final AtomicInteger connectionUsage = new AtomicInteger(0);

    @XmlTransient
    private final Semaphore connectionSequencer = new Semaphore(1);

    @XmlTransient
    private final List<ScheduledFuture<?>> periodCommandTasks = new CopyOnWriteArrayList<>();

    @XmlTransient
    private final Deque<PendingDispatch> delayedDispatches = new ArrayDeque<>();

    @XmlTransient
    private long nextDispatchNanos;

    @XmlTransient
    private boolean dispatchWakeupScheduled;

    @XmlTransient
    private CommandTracker writingTracker;

    @XmlTransient
    private final Deque<Runnable> delayedVerifications = new ArrayDeque<>();

    @XmlTransient
    private String driverName;

    @XmlTransient
    private final Map<String, AtomicInteger> autoIncrementSequencers = new ConcurrentHashMap<>();

    public void initialise(AbstractConnectionConfiguration parentConnection) {
        this.parentConnection = parentConnection;
        // Create the sequencers?
        Set<MessageDefinition<?>> definitions = new LinkedHashSet<>();
        for(InboundMessageMapping m : getInboundMessages()) {
            m.initialise(parentConnection, getEntityOffset());
            definitions.add(m.getMessageDefinition());
            messageId2mapping.computeIfAbsent(m.getMessageDefinition().getId() + "_" + m.getSecondaryId(), k -> new LinkedList<>()).add(m);
        }
        Map<Integer, OutboundMessageMapping> activityIndex = new HashMap<>();
        for(OutboundMessageMapping m : getOutboundMessages()) {
            if(m.getType() == OutboundMessageType.ACTIVITY_DRIVEN) {
                final int entity;
                try {
                    entity = Math.addExact(m.getEntity(), getEntityOffset());
                } catch (ArithmeticException e) {
                    throw new IllegalArgumentException("Activity entity ID overflows on route " + getName(), e);
                }
                if(activityIndex.putIfAbsent(entity, m) != null) {
                    throw new IllegalArgumentException("Duplicate activity entity " + entity + " on route " + getName());
                }
            }
            m.initialise(parentConnection, getEntityOffset());
        }
        inboundDefinitions = List.copyOf(definitions);
        activityMappings = Map.copyOf(activityIndex);
    }

    public void notifyConnectionDisconnection() {
        notifyConnectionDisconnection(parentConnection != null ? parentConnection.getSessionGeneration() : 0);
    }

    public void notifyConnectionDisconnection(long generation) {
        if(shuttingDown) return;
        if(this.dataProcessor == null) {
            internalConnectionDisconnection(generation);
        } else {
            executeControl(() -> internalConnectionDisconnection(generation));
        }
    }

    private Future<?> executeOnRoute(Runnable task) {
        if(dataProcessor instanceof SocketDriver driver) {
            return driver.execute(this, task);
        }
        return dataProcessor.execute(task);
    }

    private Future<?> executeControl(Runnable task) {
        if(dataProcessor instanceof SocketDriver driver) {
            return driver.executeControl(this, task);
        }
        return dataProcessor.execute(task);
    }

    private void executeInbound(Runnable task) {
        if(dataProcessor instanceof SocketDriver driver) {
            boolean backpressure = getParentConnection().getType() == ConnectionType.TCP;
            try {
                driver.executeInbound(this, task, backpressure);
            } catch (RejectedExecutionException e) {
                if(backpressure) {
                    throw e;
                }
                getParentConnection().recordDroppedPdu();
                LOG.warning("Dropped UDP PDU because the route queue is full: " + getName());
            }
        } else {
            dataProcessor.execute(task);
        }
    }

    private void internalConnectionDisconnection(long generation) {
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Resetting verification trackers and connection usage state on %s", getName()));
        }
        List<CommandTracker> trackers = new LinkedList<>(activeCommandTrackers);
        for(CommandTracker ct : trackers) {
            if(ct.getSessionGeneration() == generation) {
                try {
                    ct.unknownVerification(this.dataProcessor);
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Cannot report disconnected command " + ct.getId(), e);
                } finally {
                    try {
                        finalizeTracker(ct);
                    } catch (RuntimeException e) {
                        LOG.log(Level.WARNING, "Cannot finalize disconnected command " + ct.getId(), e);
                    }
                }
            }
        }
        outboundMessage2lastCommand.entrySet().removeIf(entry -> entry.getValue().getSessionGeneration() == generation);
        if(lastDispatchedCommand != null && lastDispatchedCommand.getSessionGeneration() == generation) {
            lastDispatchedCommand = null;
        }
    }

    public int getNextSequenceOf(String id) {
        AtomicInteger ai = autoIncrementSequencers.computeIfAbsent(id, o -> new AtomicInteger(0));
        return ai.incrementAndGet();
    }

    private void internalMessageReceived(Instant time, String messageId, String secondaryId, Map<String, Object> decodedMessage, byte[] rawMessage, long generation) {
        // Forward raw data
        RawData rawData = new RawData(dataProcessor.getNextRawDataId(), time, secondaryId != null ? secondaryId : messageId,
                SocketDriver.SOCKET_MESSAGE_TYPE, getName(), getParentConnection().getSource(),
                Quality.GOOD, null, rawMessage, time, driverName, isLive(), null);
        dataProcessor.forwardRawData(rawData);
        //
        if(secondaryId == null) {
            secondaryId = "";
        }
        String key = messageId + "_" + secondaryId;
        // If there is an InboundMessageMapping for the message
        List<InboundMessageMapping> inboundMessageMappingsForMessage = messageId2mapping.get(key);
        if(inboundMessageMappingsForMessage != null) {
            for(InboundMessageMapping imm : inboundMessageMappingsForMessage) {
                if(imm.getCommand() != null) {
                    // Just check the last command of the given type, if any
                    OutboundMessageMapping omm = imm.getCommand().getOutboundMapping();
                    CommandTracker lastCommand = null;
                    if(imm.getCommand().isLastCommand()) {
                        // Check the really last sent command
                        lastCommand = lastDispatchedCommand;
                    } else {
                        // Get the last sent command, if any, linked to this
                        lastCommand = outboundMessage2lastCommand.get(omm);
                    }
                    // At this stage, if the command is there and no specific argument is specified or the argument matches...
                    if (imm.getCommand().match(lastCommand)) {
                        // ... inject the message according to this definition
                        performInjection(time, decodedMessage, imm);
                    }
                } else {
                    // No link to command: mapping is OK, map parameters and events, and inject everything
                    performInjection(time, decodedMessage, imm);
                }
            }
        }
        // No mapping? Message ignored for injection, check for verification
        String verificationSecondaryId = secondaryId;
        if(writingTracker != null && (progressMessageId2commandTracker.containsKey(new VerificationKey(messageId, Objects.toString(secondaryId, "")))
                || progressMessageId2commandTracker.containsKey(new VerificationKey(messageId, null)))) {
            Map<String, Object> savedMessage = new LinkedHashMap<>(decodedMessage);
            deferVerification(() -> {
                if(getParentConnection().isSessionCurrent(generation)) {
                    internalVerifyAcknowledgement(time, messageId, verificationSecondaryId, savedMessage, rawMessage, getName());
                }
            });
        } else {
            internalVerifyAcknowledgement(time, messageId, secondaryId, decodedMessage, rawMessage, getName());
        }
    }

    private void performInjection(Instant time, Map<String, Object> decodedMessage, InboundMessageMapping imm) {
        Map<String, Object> mappingValues = new LinkedHashMap<>(decodedMessage);
        // Computed fields can overwrite fields within this mapping only.
        for(ComputedField cf : imm.getComputedFields()) {
            String field = cf.getField();
            Object value;
            try {
                value = cf.compute(imm.getMessageDefinition().getId(), imm.getSecondaryId(), mappingValues);
                mappingValues.put(field, value);
            } catch (ReatmetricException e) {
                LOG.log(Level.SEVERE, "Cannot compute field " + field + " for inbound message " + imm.getId() + ": " + e.getMessage(), e);
                return;
            }
        }
        List<ParameterSample> parameterSamples = imm.mapParameters(mappingValues, getName(), time);
        List<EventOccurrence> eventOccurrences = imm.mapEvents(mappingValues, getName(), time);
        injectAndRaise(parameterSamples, eventOccurrences);
    }

    private void injectAndRaise(List<ParameterSample> parameterSamples, List<EventOccurrence> eventOccurrences) {
        // Inject
        dataProcessor.forwardParameters(parameterSamples);
        dataProcessor.forwardEvents(eventOccurrences);
    }

    private void internalVerifyAcknowledgement(Instant time, String messageId, String secondaryId, Map<String, Object> decodedMessage, byte[] rawMessage, String route) {
        // Get the list of trackers registered on this message
        if(secondaryId == null) {
            secondaryId = "";
        }
        List<CommandTracker> exact = this.progressMessageId2commandTracker.get(new VerificationKey(messageId, secondaryId));
        List<CommandTracker> wildcard = this.progressMessageId2commandTracker.get(new VerificationKey(messageId, null));
        if((exact == null || exact.isEmpty()) && (wildcard == null || wildcard.isEmpty())) {
            return;
        }
        Set<CommandTracker> trackerList = new LinkedHashSet<>();
        if(exact != null) trackerList.addAll(exact);
        if(wildcard != null) trackerList.addAll(wildcard);
        CommandTracker matchingTracker = null;
        for(CommandTracker tracker : trackerList) {
            if(tracker.matchesMessage(messageId, secondaryId, decodedMessage, route)) {
                if(matchingTracker != null) {
                    LOG.warning("Ambiguous verification message " + messageId + " on route " + getName());
                    return;
                }
                matchingTracker = tracker;
            }
        }
        if(matchingTracker != null && matchingTracker.messageReceived(dataProcessor, time, messageId, secondaryId, decodedMessage, route)) {
            finalizeTracker(matchingTracker);
        }
    }

    public AbstractConnectionConfiguration getParentConnection() {
        return parentConnection;
    }

    public void onBinaryMessageReceived(byte[] message) {
        onBinaryMessageReceived(message, getParentConnection().getSessionGeneration());
    }

    public void onBinaryMessageReceived(byte[] message, long generation) {
        Instant receivedTime = Instant.now();
        executeInbound(() -> {
            if(getParentConnection().isSessionCurrent(generation)) {
                internalBinaryMessageReceived(message, receivedTime, generation);
            }
        });
    }

    private void internalBinaryMessageReceived(byte[] message, Instant receivedTime, long generation) {
        BinaryMatch match;
        try {
            match = identifyBinary(message);
        } catch (ReatmetricException e) {
            identificationFailures.incrementAndGet();
            LOG.log(Level.WARNING, "Cannot identify binary message on route " + getName() + ": " + e.getMessage());
            return;
        }
        String identifier = match == null ? null : match.definition().getId();
        String secondaryIdentifier = match == null ? null : match.secondaryId();
        BinaryMessageDefinition definition = match == null ? null : match.definition();
        //
        if(identifier != null) {
            // Decode the message and forward everything to onMessageReceived
            try {
                Map<String, Object> decodedMessage = definition.decode(secondaryIdentifier, message);
                if(LOG.isLoggable(Level.FINER)) {
                    LOG.log(Level.FINER, String.format("Binary message (%s, %s) received on route %s", identifier, secondaryIdentifier, getName()));
                }
                internalMessageReceived(receivedTime, identifier, secondaryIdentifier, decodedMessage, message, generation);
            } catch (Exception e) {
                decodeFailures.incrementAndGet();
                LOG.log(Level.SEVERE, String.format("Error detected when decoding binary message %s with definition %s on route %s: %s", secondaryIdentifier, definition.getId(), getName(), e.getMessage()), e);
            }
        } else {
            identificationFailures.incrementAndGet();
            if(LOG.isLoggable(Level.WARNING)) {
                LOG.log(Level.WARNING, String.format("Binary message not identified on route %s (%d bytes)", getName(), message.length));
            }
        }
    }

    public void onAsciiMessageReceived(String message, byte[] rawMessage) {
        onAsciiMessageReceived(message, rawMessage, getParentConnection().getSessionGeneration());
    }

    private BinaryMatch identifyBinary(byte[] message) throws ReatmetricException {
        BinaryMatch match = null;
        for(MessageDefinition<?> candidate : inboundDefinitions) {
            if(candidate instanceof BinaryMessageDefinition binary) {
                String secondaryId = binary.identify(message);
                if(secondaryId != null) {
                    if(match != null) {
                        throw new ReatmetricException("Binary message matches multiple definitions on route " + getName());
                    }
                    match = new BinaryMatch(binary, secondaryId);
                }
            }
        }
        return match;
    }

    private record BinaryMatch(BinaryMessageDefinition definition, String secondaryId) { }

    public void onAsciiMessageReceived(String message, byte[] rawMessage, long generation) {
        final Instant receivedTime = Instant.now();
        executeInbound(() -> {
            if(getParentConnection().isSessionCurrent(generation)) {
                internalAsciiMessageReceived(message, rawMessage, receivedTime, generation);
            }
        });
    }

    private void internalAsciiMessageReceived(String message, byte[] rawMessage, Instant receivedTime, long generation) {
        String identifier = null;
        AsciiMessageDefinition definition = null;
        // You received an ASCII message: get the message definition, identify the message
        for(MessageDefinition<?> def : inboundDefinitions) {
            if(def instanceof AsciiMessageDefinition) {
                AsciiMessageDefinition amd = (AsciiMessageDefinition) def;
                identifier = amd.identify(message);
                if (identifier != null) {
                    identifier = def.getId();
                    definition = amd;
                    break;
                }
            }
        }
        //
        if(identifier != null) {
            // Decode the message and forward everything to onMessageReceived
            try {
                Map<String, Object> decodedMessage = definition.decode(null, message);
                if(LOG.isLoggable(Level.FINER)) {
                    LOG.log(Level.FINER, String.format("ASCII message (%s) received on route %s", identifier, getName()));
                }
                internalMessageReceived(receivedTime, identifier, null, decodedMessage, rawMessage, generation);
            } catch (ReatmetricException e) {
                decodeFailures.incrementAndGet();
                LOG.log(Level.SEVERE, String.format("Error detected when decoding ASCII message with definition %s on route %s: %s", definition.getId(), getName(), e.getMessage()), e);
            }
        } else {
            LOG.log(Level.WARNING, String.format("ASCII message not identified on route %s", getName()));
        }
    }

    public void setDataProcessor(SocketDriver dataProcessor) {
        this.dataProcessor = dataProcessor;
        this.driverName = dataProcessor.getHandlerName();
    }

    public void dispatchActivity(IActivityHandler.ActivityInvocation activityInvocation) throws ActivityHandlingException {
        if(shuttingDown) throw new ActivityHandlingException("Route is shutting down: " + getName());
        if(LOG.isLoggable(Level.FINER)) {
            LOG.log(Level.FINER, String.format("Dispatching activity %s (%s) on route %s", activityInvocation.getPath(), activityInvocation.getActivityOccurrenceId(), getName()));
        }
        Instant time = Instant.now();
        long admittedGeneration = getParentConnection().getSessionGeneration();
        boolean admittedOnActiveSession = getParentConnection().isSessionCurrent(admittedGeneration);
        boolean bindToSession = admittedOnActiveSession || getParentConnection().getInit() == InitType.CONNECTOR;
        // Get the mapped OutboundMessageMapping
        OutboundMessageMapping mapping = getOutboundMessageFor(activityInvocation);
        if(mapping == null) {
            throw new ActivityHandlingException(String.format("No outbound message found, mapped to activity invocation for %s (%d)", activityInvocation.getPath(), activityInvocation.getActivityId()));
        }
        // Encode command
        Pair<byte[], Map<String, Object>> encodedCommand;
        try {
            encodedCommand = encodeCommand(activityInvocation, mapping);
        } catch (ReatmetricException e) {
            throw new ActivityHandlingException(String.format("Error while encoding command %d: %s", activityInvocation.getActivityId(), e.getMessage()), e);
        }
        // If the connection is one of those requiring a single command active at a time, then put the command in the dispatch
        // phase only if you actually can
        boolean commandLockAcquired = isCommandLock();
        if(commandLockAcquired) {
            try {
                if(!connectionSequencer.tryAcquire(mapping.getMaxWaitingTime(), TimeUnit.MILLISECONDS)) {
                    throw new ActivityHandlingException("Timed out waiting to dispatch activity " + activityInvocation.getActivityOccurrenceId());
                }
                if(LOG.isLoggable(Level.FINE)) {
                    LOG.log(Level.FINE, String.format("Acquired command lock semaphore on route %s", getName()));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ActivityHandlingException(String.format("Waiting dispatch interrupted for activity %s on route %s", activityInvocation.getActivityOccurrenceId(), getName()), e);
            }
        }
        // At this stage, the work can be done fully asynchronously
        try {
            executeOnRoute(() -> dispatchWhenReady(() -> {
                if(bindToSession && !getParentConnection().isSessionCurrent(admittedGeneration)) {
                    rejectQueuedActivity(activityInvocation, time, commandLockAcquired);
                } else {
                    internalDispatch(activityInvocation, time, mapping, encodedCommand,
                            bindToSession ? admittedGeneration : 0);
                }
            }, () -> rejectQueuedActivity(activityInvocation, time, commandLockAcquired)));
        } catch (RejectedExecutionException e) {
            if(commandLockAcquired) {
                connectionSequencer.release();
            }
            throw new ActivityHandlingException("Route queue is full for activity " + activityInvocation.getActivityOccurrenceId(), e);
        }
    }

    public void startDispatchingOfPeriodicCommands() {
        if(getParentConnection().getInit() == InitType.CONNECTOR) {
            if(LOG.isLoggable(Level.FINE)) {
                LOG.log(Level.FINE, String.format("Activating dispatch of periodic commands on connection %s (route %s)", getParentConnection().getName(), getName()));
            }
            // Schedule execution of all the periodic commands
            for (OutboundMessageMapping omm : getOutboundMessages()) {
                if (omm.getType() == OutboundMessageType.PERIODIC) {
                    AtomicBoolean pending = new AtomicBoolean();
                    Runnable periodTask = () -> {
                        if(!pending.compareAndSet(false, true)) {
                            return;
                        }
                        long generation = getParentConnection().getSessionGeneration();
                        try {
                            executeOnRoute(() -> dispatchWhenReady(() -> {
                                try {
                                    dispatchPeriodicCommand(omm, generation);
                                } catch (RuntimeException e) {
                                    LOG.log(Level.WARNING, "Periodic command failed on route " + getName(), e);
                                } finally {
                                    pending.set(false);
                                }
                            }, () -> pending.set(false)));
                        } catch (RuntimeException e) {
                            pending.set(false);
                            LOG.log(Level.WARNING, "Cannot schedule periodic command on route " + getName(), e);
                        }
                    };
                    this.periodCommandTasks.add(this.dataProcessor.getTimerService()
                            .scheduleAtFixedRate(periodTask, omm.getPeriod(), omm.getPeriod(), TimeUnit.SECONDS));
                }
            }
        } // ignore the ON-DEMAND connections
    }

    public void dispatchOnConnectionCommands() {
        for(OutboundMessageMapping omm : getOutboundMessages()) {
            if (omm.getType() == OutboundMessageType.CONNECTION_ACTIVE) {
                dispatchInternalCommand(omm);
            }
        }
    }

    /**
     * This method is invoked only for period and on-connection commands. In case of command lock, it waits for the
     * maximum waiting time specified in the definition.
     *
     * @param mapping the message to send
     */
    private void dispatchInternalCommand(OutboundMessageMapping mapping) {
        if(LOG.isLoggable(Level.FINEST)) {
            LOG.log(Level.FINEST, String.format("Dispatching internal command %s (%s) on route %s", mapping.getId(), mapping.getMessageDefinition().getId(), getName()));
        }
        Instant time = Instant.now();
        if(!getParentConnection().isOpen()) {
            return;
        }
        long admittedGeneration = getParentConnection().getSessionGeneration();
        boolean admittedOnActiveSession = getParentConnection().isSessionCurrent(admittedGeneration);
        if(!admittedOnActiveSession) {
            return;
        }
        // Encode command
        Pair<byte[], Map<String, Object>> encodedCommand;
        try {
            encodedCommand = encodeCommand(null, mapping);
        } catch (ReatmetricException e) {
            LOG.log(Level.SEVERE, String.format("Cannot encode command %s on route %s for internal dispatch: %s", mapping.getMessageDefinition().getId(), getName(), e.getMessage()), e);
            return;
        }
        // If you want a lock, wait for a while
        boolean commandLockAcquired = isCommandLock();
        if(commandLockAcquired) {
            try {
                boolean acquired = connectionSequencer.tryAcquire(mapping.getMaxWaitingTime(), TimeUnit.MILLISECONDS);
                if(!acquired) {
                    if(LOG.isLoggable(Level.WARNING)) {
                        LOG.log(Level.WARNING, String.format("Command lock active and channel is busy - Dispatch of internal command [%s,%s] on route %s skipped", mapping.getMessageDefinition().getId(), Objects.toString(mapping.getSecondaryId(),""), getName()));
                    }
                    return;
                }
                if(LOG.isLoggable(Level.FINE)) {
                    LOG.log(Level.FINE, String.format("Acquired command lock semaphore on route %s", getName()));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOG.log(Level.FINE, String.format("Command lock interrupted on dispatch of internal command %s on route %s", mapping.getMessageDefinition().getId(), getName()));
                return;
            }
        }
        try {
            executeOnRoute(() -> dispatchWhenReady(() -> {
                if(admittedOnActiveSession && !getParentConnection().isSessionCurrent(admittedGeneration)) {
                    if(commandLockAcquired) {
                        connectionSequencer.release();
                    }
                    LOG.fine("Discarded internal command queued for a disconnected session on route " + getName());
                } else {
                    internalDispatch(time, mapping, encodedCommand, admittedGeneration);
                }
            }, () -> {
                if(commandLockAcquired) {
                    connectionSequencer.release();
                }
                LOG.warning("Delayed command queue is full on route " + getName());
            }));
        } catch (RejectedExecutionException e) {
            if(commandLockAcquired) {
                connectionSequencer.release();
            }
            LOG.log(Level.WARNING, "Route queue is full for an internal command on " + getName(), e);
        }
    }

    private void internalDispatch(Instant time, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand) {
        internalDispatch(time, mapping, encodedCommand, 0);
    }

    private void dispatchPeriodicCommand(OutboundMessageMapping mapping, long generation) {
        if(!getParentConnection().isSessionCurrent(generation)) {
            return;
        }
        boolean ownsLock = isCommandLock();
        if(ownsLock && !connectionSequencer.tryAcquire()) {
            return;
        }
        boolean transferred = false;
        try {
            Pair<byte[], Map<String, Object>> encodedCommand = encodeCommand(null, mapping);
            if(!getParentConnection().isSessionCurrent(generation)) {
                return;
            }
            transferred = true;
            internalDispatch(Instant.now(), mapping, encodedCommand, generation);
        } catch (ReatmetricException | RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot dispatch periodic command on route " + getName(), e);
        } finally {
            if(ownsLock && !transferred) {
                connectionSequencer.release();
            }
        }
    }

    private void internalDispatch(Instant time, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand, long expectedGeneration) {
        CommandTracker tracker = null;
        try {
            tracker = registerToVerifier(time, null, mapping, encodedCommand);
            // If connection is on demand, start connector if connectionUsage = 0, mark connector as connectionUsage +1.
            acquireConnectionUsage(tracker);
            CommandTracker registered = tracker;
            submitWrite(registered, encodedCommand.getFirst(), expectedGeneration, () -> {
                outboundMessage2lastCommand.put(mapping, registered);
                lastDispatchedCommand = registered;
                finaliseVerificationInitialisation(mapping, registered);
            }, error -> failInternalDispatch(mapping, registered, error));
        } catch (IOException | RuntimeException e) {
            failInternalDispatch(mapping, tracker, e);
        }
    }

    private void failInternalDispatch(OutboundMessageMapping mapping, CommandTracker tracker, Throwable error) {
        LOG.log(Level.SEVERE, String.format("Cannot transmit command [%s,%s] on route %s for internal dispatch: %s", mapping.getMessageDefinition().getId(), Objects.toString(mapping.getSecondaryId(),""), getName(), error.getMessage()), error);
        if(tracker != null) {
            finalizeTracker(tracker);
        } else if(isCommandLock()) {
            connectionSequencer.release();
        }
    }

    private void finaliseVerificationInitialisation(OutboundMessageMapping mapping, CommandTracker tracker) {
        // If no stages for verification are present, deregister from verifier and release connection if on demand
        if(mapping.getVerification() == null) {
            // Wait post send delay
            recordPostSendDelay(mapping);
            finalizeTracker(tracker);
        } else {
            startTimeoutTimer(tracker);
            tracker.announceVerificationStages(this.dataProcessor);
            // Wait post send delay
            recordPostSendDelay(mapping);
        }
    }

    public void stopDispatchingOfPeriodicCommands() {
        if(getParentConnection().getInit() == InitType.CONNECTOR) {
            if(LOG.isLoggable(Level.FINE)) {
                LOG.log(Level.FINE, String.format("Deactivating dispatch of periodic commands on connection %s (route %s)", getParentConnection().getName(), getName()));
            }
            this.periodCommandTasks.forEach(task -> task.cancel(false));
            this.periodCommandTasks.clear();
        }
    }

    private void internalDispatch(IActivityHandler.ActivityInvocation activityInvocation, Instant time, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand) {
        internalDispatch(activityInvocation, time, mapping, encodedCommand, 0);
    }

    private void internalDispatch(IActivityHandler.ActivityInvocation activityInvocation, Instant time, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand, long expectedGeneration) {
        CommandTracker tracker = null;
        try {
            // Notify attempt to dispatch
            reportActivityState(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.PENDING,
                    ActivityOccurrenceState.TRANSMISSION);
            tracker = registerToVerifier(time, activityInvocation, mapping, encodedCommand);
            // If connection is on demand, start connector if connectionUsage = 0, mark connector as connectionUsage +1.
            acquireConnectionUsage(tracker);
            // If no connection at this stage, bye
            if(!getParentConnection().isOpen()) {
                throw new IOException("Connection of route " + getName() + " not open");
            }
            CommandTracker registered = tracker;
            submitWrite(registered, encodedCommand.getFirst(), expectedGeneration,
                    () -> completeActivityDispatch(activityInvocation, time, mapping, registered),
                    error -> failActivityDispatch(activityInvocation, time, registered));
        } catch (IOException | RuntimeException e) {
            failActivityDispatch(activityInvocation, time, tracker);
        }
    }

    private void completeActivityDispatch(IActivityHandler.ActivityInvocation invocation, Instant time,
                                          OutboundMessageMapping mapping, CommandTracker tracker) {
        outboundMessage2lastCommand.put(mapping, tracker);
        lastDispatchedCommand = tracker;
        ActivityOccurrenceState nextStage = ActivityOccurrenceState.VERIFICATION;
        if(mapping.getVerification() != null && !mapping.getVerification().getExecution().isEmpty()) {
            nextStage = ActivityOccurrenceState.EXECUTION;
        }
        if(mapping.getVerification() != null && !mapping.getVerification().getAcceptance().isEmpty()) {
            nextStage = ActivityOccurrenceState.TRANSMISSION;
        }
        reportActivityState(invocation.getActivityId(), invocation.getActivityOccurrenceId(), time,
                ActivityOccurrenceState.TRANSMISSION, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.OK,
                nextStage);
        finaliseVerificationInitialisation(mapping, tracker);
    }

    private void failActivityDispatch(IActivityHandler.ActivityInvocation invocation, Instant time, CommandTracker tracker) {
        try {
            reportActivityState(invocation.getActivityId(), invocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.TRANSMISSION, ActivityOccurrenceReport.RELEASE_REPORT_NAME, ActivityReportState.FATAL,
                    ActivityOccurrenceState.TRANSMISSION);
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot report failed activity dispatch on route " + getName(), e);
        } finally {
            if(tracker != null) {
                finalizeTracker(tracker);
            } else if(isCommandLock()) {
                connectionSequencer.release();
            }
        }
    }

    private void recordPostSendDelay(OutboundMessageMapping mapping) {
        nextDispatchNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, mapping.getPostSentDelay()));
    }

    private void dispatchWhenReady(Runnable task, Runnable rejected) {
        if(shuttingDown) {
            rejected.run();
            return;
        }
        if(writingTracker == null && delayedDispatches.isEmpty() && nextDispatchNanos - System.nanoTime() <= 0) {
            task.run();
            return;
        }
        if(delayedDispatches.size() >= queueCapacity) {
            rejected.run();
            return;
        }
        delayedDispatches.addLast(new PendingDispatch(task, rejected));
        if(writingTracker == null) {
            scheduleDispatchWakeup();
        }
    }

    private void scheduleDispatchWakeup() {
        if(dispatchWakeupScheduled) {
            return;
        }
        dispatchWakeupScheduled = true;
        Runnable wakeup = new Runnable() {
            @Override
            public void run() {
                try {
                    executeOnRoute(RouteConfiguration.this::drainDelayedDispatches);
                } catch (RejectedExecutionException e) {
                    if(!dataProcessor.getTimerService().isShutdown()) {
                        dataProcessor.getTimerService().schedule(this, 10, TimeUnit.MILLISECONDS);
                    } else {
                        LOG.log(Level.WARNING, "Cannot resume delayed commands on route " + getName(), e);
                    }
                }
            }
        };
        long delay = Math.max(0, nextDispatchNanos - System.nanoTime());
        try {
            dataProcessor.getTimerService().schedule(wakeup, delay, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            dispatchWakeupScheduled = false;
            while(!delayedDispatches.isEmpty()) {
                delayedDispatches.removeFirst().rejected().run();
            }
        }
    }

    private void drainDelayedDispatches() {
        dispatchWakeupScheduled = false;
        while(!delayedDispatches.isEmpty()) {
            if(writingTracker != null) {
                return;
            }
            if(nextDispatchNanos - System.nanoTime() > 0) {
                scheduleDispatchWakeup();
                return;
            }
            delayedDispatches.removeFirst().task().run();
        }
    }

    private void rejectQueuedActivity(IActivityHandler.ActivityInvocation invocation, Instant time, boolean ownsLock) {
        try {
            reportActivityState(invocation.getActivityId(), invocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.RELEASE, ActivityOccurrenceReport.RELEASE_REPORT_NAME,
                    ActivityReportState.PENDING, ActivityOccurrenceState.TRANSMISSION);
            reportActivityState(invocation.getActivityId(), invocation.getActivityOccurrenceId(), time,
                    ActivityOccurrenceState.TRANSMISSION, ActivityOccurrenceReport.RELEASE_REPORT_NAME,
                    ActivityReportState.FATAL, ActivityOccurrenceState.TRANSMISSION);
        } finally {
            if(ownsLock) {
                connectionSequencer.release();
            }
        }
    }

    private record PendingDispatch(Runnable task, Runnable rejected) { }

    private void submitWrite(CommandTracker tracker, byte[] command, long expectedGeneration,
                             Runnable success, Consumer<Throwable> failure) throws IOException {
        if(!(dataProcessor instanceof SocketDriver)) {
            if(!writeToConnection(command, tracker, expectedGeneration)) {
                throw new IOException("output stream not available");
            }
            success.run();
            return;
        }
        writingTracker = tracker;
        try {
            Thread.ofVirtual().name("Socket route write " + getName()).start(() -> {
                Throwable error = null;
                try {
                    if(!writeToConnection(command, tracker, expectedGeneration)) {
                        error = new IOException("output stream not available");
                    }
                } catch (IOException | RuntimeException e) {
                    error = e;
                }
                Throwable result = error;
                try {
                    executeControl(() -> completeWrite(tracker, result, success, failure));
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Cannot complete write on route " + getName(), e);
                }
            });
        } catch (RuntimeException e) {
            writingTracker = null;
            throw e;
        }
    }

    private void completeWrite(CommandTracker tracker, Throwable error, Runnable success, Consumer<Throwable> failure) {
        writingTracker = null;
        try {
            if(!tracker.isFinalized()) {
                if(error == null) {
                    success.run();
                } else {
                    failure.accept(error);
                }
            }
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Cannot finalize write on route " + getName(), e);
            if(!tracker.isFinalized()) {
                try {
                    failure.accept(e);
                } catch (RuntimeException failureError) {
                    LOG.log(Level.WARNING, "Cannot report write failure on route " + getName(), failureError);
                } finally {
                    finalizeTracker(tracker);
                }
            }
        } finally {
            while(!delayedVerifications.isEmpty()) {
                try {
                    delayedVerifications.removeFirst().run();
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Cannot process delayed verification on route " + getName(), e);
                }
            }
            if(!delayedDispatches.isEmpty()) {
                scheduleDispatchWakeup();
            }
        }
    }

    private void deferVerification(Runnable task) {
        if(delayedVerifications.size() >= queueCapacity) {
            getParentConnection().recordDroppedPdu();
            LOG.warning("Verification backlog exceeded route capacity on " + getName());
            getParentConnection().closeConnection();
        } else {
            identificationFailures.incrementAndGet();
            delayedVerifications.addLast(task);
        }
    }

    private void acquireConnectionUsage(CommandTracker tracker) throws IOException {
        int usages;
        synchronized (tracker) {
            if(!tracker.claimConnectionUsage()) {
                throw new IOException("Command was finalized before connection acquisition");
            }
            usages = this.connectionUsage.getAndIncrement();
        }
        // On demand and first use? Start it.
        if(usages == 0 && getParentConnection().getInit() == InitType.ON_DEMAND) {
            getParentConnection().openConnection();
            if(!getParentConnection().waitForActive(getParentConnection().getActivationTimeout())) {
                throw new IOException("Connection activation timed out or was cancelled on route " + getName());
            }
        }
        tracker.setSessionGeneration(getParentConnection().getSessionGeneration());
    }

    private void releaseConnectionUsage() {
        int usages = this.connectionUsage.decrementAndGet();
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Connection usage on route %s released, current usages %d", getName(), usages));
        }
        // On demand and last use? Close it.
        if(usages == 0 && getParentConnection().getInit() == InitType.ON_DEMAND) {
            getParentConnection().closeConnection();
        }
    }

    private void deregisterFromVerifier(CommandTracker tracker) {
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Deregistering command tracker for outbound message %s on route %s from verifier", tracker.getMapping().getId(), getName()));
        }
        activeCommandTrackers.remove(tracker);
        if(tracker.getMapping().getVerification() != null) {
            Set<VerificationKey> progressMessagesId = tracker.getProgressMessageKeys();
            // Remove trackers
            for (VerificationKey s : progressMessagesId) {
                List<CommandTracker> trackers = this.progressMessageId2commandTracker.computeIfAbsent(s, a -> new LinkedList<>());
                trackers.remove(tracker);
            }
            // Stop timeout
            stopTimeoutTimer(tracker);
        }
    }

    private void finalizeTracker(CommandTracker tracker) {
        if(!tracker.beginFinalization()) {
            return;
        }
        try {
            deregisterFromVerifier(tracker);
        } finally {
            try {
                if(tracker.takeConnectionUsage()) {
                    releaseConnectionUsage();
                }
            } finally {
                if(tracker.takeCommandLock()) {
                    connectionSequencer.release();
                }
            }
        }
    }

    private void stopTimeoutTimer(CommandTracker tracker) {
        if(tracker != null && tracker.getMapping().getVerification() != null) {
            tracker.cancelTimeoutTimer(dataProcessor, false);
        }
    }

    private boolean writeToConnection(byte[] encodedCommand, CommandTracker tracker, long expectedGeneration) throws IOException {
        long generation = tracker.getSessionGeneration();
        if(expectedGeneration != 0 && generation != expectedGeneration) {
            return false;
        }
        return generation == 0 ? getParentConnection().writeMessage(encodedCommand)
                : getParentConnection().writeMessage(encodedCommand, generation);
    }

    private CommandTracker registerToVerifier(Instant time, IActivityHandler.ActivityInvocation activityInvocation, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand) throws IOException {
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Registering outbound message %s on route %s to verifier", mapping.getId(), getName()));
        }

        CommandTracker tracker = new CommandTracker(time, activityInvocation, mapping, encodedCommand, getName());
        tracker.setSessionGeneration(getParentConnection().getSessionGeneration());
        tracker.setOwnsCommandLock(isCommandLock());
        tracker.validateCorrelation();
        if(activeCommandTrackers.size() >= queueCapacity) {
            throw new IOException("Too many outstanding commands on route " + getName());
        }
        for(CommandTracker existing : activeCommandTrackers) {
            if(tracker.conflictsWith(existing)) {
                throw new IOException("Ambiguous outstanding verification on route " + getName());
            }
        }
        // Register in the tracker list
        activeCommandTrackers.add(tracker);
        try {
            if(mapping.getVerification() != null) {
                // Get the list of messages potentially affecting the verification of this command and register this tracker there
                Set<VerificationKey> progressMessagesId = tracker.getProgressMessageKeys();
                for(VerificationKey s : progressMessagesId) {
                    List<CommandTracker> trackers = this.progressMessageId2commandTracker.computeIfAbsent(s, a -> new LinkedList<>());
                    trackers.add(tracker);
                }
            }
        } catch (RuntimeException e) {
            deregisterFromVerifier(tracker);
            throw e;
        }
        return tracker;
    }

    private void startTimeoutTimer(CommandTracker tracker) {
        Runnable timeoutTask = new Runnable() {
            @Override
            public void run() {
                if(!tracker.isAlive()) {
                    return;
                }
                try {
                    executeOnRoute(() -> timeout(tracker));
                } catch (RejectedExecutionException e) {
                    if(!dataProcessor.getTimerService().isShutdown()) {
                        dataProcessor.getTimerService().schedule(this, 10, TimeUnit.MILLISECONDS);
                    } else {
                        LOG.log(Level.WARNING, "Cannot schedule verification timeout on route " + getName(), e);
                    }
                }
            }
        };
        tracker.registerTimeoutTask(this.dataProcessor.getTimerService().schedule(timeoutTask,
                tracker.getMapping().getVerification().getTimeout(), TimeUnit.SECONDS));
    }

    private void timeout(CommandTracker tracker) {
        if(tracker.getSessionGeneration() != 0 && !getParentConnection().isSessionCurrent(tracker.getSessionGeneration())) {
            return;
        }
        if(writingTracker == tracker) {
            deferVerification(() -> timeout(tracker));
            return;
        }
        if(LOG.isLoggable(Level.FINE)) {
            LOG.log(Level.FINE, String.format("Timeout for outbound message tracker %s on route %s", tracker.getId(), getName()));
        }
        if(tracker.isAlive()) {
            verificationTimeouts.incrementAndGet();
            if(LOG.isLoggable(Level.FINE)) {
                LOG.log(Level.FINE, String.format("Tracker %s on route %s is alive - continuing with timeout processing", tracker.getId(), getName()));
            }
            // Cancel the timeout timer, marked as expired
            tracker.cancelTimeoutTimer(dataProcessor, true);
            finalizeTracker(tracker);
        } else {
            if(LOG.isLoggable(Level.FINE)) {
                LOG.log(Level.FINE, String.format("Tracker %s on route %s is not alive - timeout processing skipped", tracker.getId(), getName()));
            }
        }
    }

    private Pair<byte[], Map<String, Object>> encodeCommand(IActivityHandler.ActivityInvocation activityInvocation, OutboundMessageMapping mapping) throws ReatmetricException {
        return mapping.encodeCommand(activityInvocation, getParentConnection().getAsciiEncoding());
    }

    private OutboundMessageMapping getOutboundMessageFor(IActivityHandler.ActivityInvocation activityInvocation) {
        return activityMappings.get(activityInvocation.getActivityId());
    }

    public void reportActivityState(int activityId, IUniqueId activityOccurrenceId, Instant time, ActivityOccurrenceState state, String releaseReportName, ActivityReportState status, ActivityOccurrenceState nextState) {
        this.dataProcessor.forwardActivityProgress(ActivityProgress.of(activityId, activityOccurrenceId, releaseReportName, time, state, null, status, nextState, null));
    }

    public void dispose() {
        Instant time = Instant.now();
        if(dataProcessor instanceof SocketDriver driver) {
            driver.executeShutdown(this, () -> internalDispose(time));
        } else {
            executeControl(() -> internalDispose(time));
        }
    }

    public void beginShutdown() {
        shuttingDown = true;
        periodCommandTasks.forEach(task -> task.cancel(false));
        periodCommandTasks.clear();
    }

    private void internalDispose(Instant time) {
        while(!delayedDispatches.isEmpty()) {
            try {
                delayedDispatches.removeFirst().rejected().run();
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Cannot reject queued command on route " + getName(), e);
            }
        }
        delayedVerifications.clear();
        List<CommandTracker> trackersToClose = new ArrayList<>(activeCommandTrackers);
        for(CommandTracker ct : trackersToClose) {
            try {
                ct.closeVerification(this.dataProcessor, time);
            } catch (RuntimeException e) {
                LOG.log(Level.WARNING, "Cannot report command shutdown on route " + getName(), e);
            } finally {
                finalizeTracker(ct);
            }
        }
    }

    public LinkedHashMap<String, String> render(RawData rawData) {
        // Only inbound messages supported
        LinkedHashMap<String, String> toReturn = new LinkedHashMap<>();
        if(parentConnection.getProtocol() == ProtocolType.ASCII) {
            // ASCII message - look for name = message id
            for(InboundMessageMapping imm : inboundMessageMappings) {
                if(imm.getMessageDefinition().getId().equals(rawData.getName())) {
                    // Found
                    addAsciiRawFields((AsciiMessageDefinition) imm.getMessageDefinition(), toReturn, rawData);
                    break;
                }
            }
        } else if(parentConnection.getProtocol() == ProtocolType.BINARY) {
            // Archived records retain the secondary ID, so identify the owning definition from the original bytes.
            try {
                BinaryMatch match = identifyBinary(rawData.getContents());
                if(match != null && Objects.equals(match.secondaryId(), rawData.getName())) {
                    addBinaryRawFields(match.definition(), toReturn, rawData);
                } else {
                    LOG.warning("Cannot identify binary message for rendering on route " + getName());
                }
            } catch (ReatmetricException e) {
                LOG.warning("Cannot identify binary message for rendering on route " + getName() + ": " + e.getMessage());
            }
        } else {
            // Not supported
            if(LOG.isLoggable(Level.WARNING)) {
                LOG.warning(String.format("Protocol not supported for rendering raw data %s on route %s (handler=%s): %s", rawData.getName(), rawData.getRoute(), rawData.getHandler(), parentConnection.getProtocol().name()));
            }
        }
        return toReturn;
    }

    private void addBinaryRawFields(BinaryMessageDefinition messageDefinition, LinkedHashMap<String, String> toReturn, RawData rawData) {
        try {
            Map<String, Object> fieldValues = messageDefinition.decode(rawData.getName(), rawData.getContents());
            addValuesToRenderingMap(toReturn, fieldValues);
        } catch (ReatmetricException e) {
            LOG.warning("Cannot decode binary message for rendering purposes: id=" + messageDefinition.getId() + ", secondary id=" + rawData.getName());
        }
    }

    private void addAsciiRawFields(AsciiMessageDefinition messageDefinition, LinkedHashMap<String, String> toReturn, RawData rawData) {
        try {
            Map<String, Object> fieldValues = messageDefinition.decode(rawData.getName(), new String(rawData.getContents(), parentConnection.getAsciiEncoding().getCharset()));
            addValuesToRenderingMap(toReturn, fieldValues);
        } catch (ReatmetricException e) {
            LOG.warning("Cannot decode ASCII message for rendering purposes: id=" + rawData.getName());
        }
    }

    private void addValuesToRenderingMap(LinkedHashMap<String, String> toReturn, Map<String, Object> fieldValues) {
        for(Map.Entry<String, Object> e : fieldValues.entrySet()) {
            toReturn.put(e.getKey(), ValueUtil.toString(e.getValue()));
        }
    }
}
