package eu.dariolucia.reatmetric.driver.socket.configuration.protocol;

import eu.dariolucia.reatmetric.api.activity.ActivityOccurrenceState;
import eu.dariolucia.reatmetric.api.activity.ActivityReportState;
import eu.dariolucia.reatmetric.api.common.Pair;
import eu.dariolucia.reatmetric.api.processing.IActivityHandler;
import eu.dariolucia.reatmetric.api.processing.input.ActivityProgress;
import eu.dariolucia.reatmetric.api.value.ValueUtil;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.Future;

public class CommandTracker {

    private static final AtomicLong NEXT_TRACKER_ID = new AtomicLong();
    public static final String ACCEPTANCE_STAGE_NAME = "Acceptance";
    public static final String EXECUTION_STAGE_NAME = "Execution";
    private final Instant time;
    private final IActivityHandler.ActivityInvocation activityInvocation;
    private final OutboundMessageMapping mapping;
    private final Pair<byte[], Map<String, Object>> encodedCommand;
    private final String route;
    private final long id;
    private volatile Future<?> timeoutTask;
    private String currentlyOpenStage = null;
    private boolean finalized;
    private boolean ownsCommandLock;
    private boolean ownsConnectionUsage;
    private volatile long sessionGeneration;

    public CommandTracker(Instant time, IActivityHandler.ActivityInvocation activityInvocation, OutboundMessageMapping mapping, Pair<byte[], Map<String, Object>> encodedCommand, String route) {
        this.time = time;
        this.activityInvocation = activityInvocation;
        this.mapping = mapping;
        this.encodedCommand = encodedCommand;
        this.route = route;
        this.id = NEXT_TRACKER_ID.incrementAndGet();
    }

    public long getId() {
        return id;
    }

    void setSessionGeneration(long sessionGeneration) {
        this.sessionGeneration = sessionGeneration;
    }

    long getSessionGeneration() {
        return sessionGeneration;
    }

    void validateCorrelation() throws IOException {
        VerificationConfiguration verification = mapping.getVerification();
        if(verification == null) {
            return;
        }
        for(StageConfiguration stage : getVerificationStages()) {
            if(stage.getMessageFieldIdName() != null) {
                String field = verification.getFieldIdName();
                Map<String, Object> values = encodedCommand.getSecond();
                if(field == null || values == null || !values.containsKey(field) || values.get(field) == null) {
                    throw new IOException("Missing outbound verification correlation ID");
                }
            }
        }
    }

    boolean conflictsWith(CommandTracker other) {
        if(sessionGeneration != other.sessionGeneration || mapping.getVerification() == null
                || other.mapping.getVerification() == null) {
            return false;
        }
        for(StageConfiguration left : getVerificationStages()) {
            for(StageConfiguration right : other.getVerificationStages()) {
                if(!Objects.equals(left.getMessage().getId(), right.getMessage().getId())) {
                    continue;
                }
                String leftSecondary = left.getMessageSecondaryId();
                String rightSecondary = right.getMessageSecondaryId();
                if(leftSecondary != null && rightSecondary != null && !leftSecondary.equals(rightSecondary)) {
                    continue;
                }
                if(left.getMessageFieldIdName() == null || right.getMessageFieldIdName() == null
                        || !left.getMessageFieldIdName().equals(right.getMessageFieldIdName())) {
                    return true;
                }
                Object leftId = encodedCommand.getSecond().get(mapping.getVerification().getFieldIdName());
                Object rightId = other.encodedCommand.getSecond().get(other.mapping.getVerification().getFieldIdName());
                if(leftId == null || rightId == null || Objects.deepEquals(leftId, rightId)) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<StageConfiguration> getVerificationStages() {
        List<StageConfiguration> stages = new ArrayList<>(mapping.getVerification().getAcceptance());
        stages.addAll(mapping.getVerification().getExecution());
        return stages;
    }

    synchronized void setOwnsCommandLock(boolean ownsCommandLock) {
        this.ownsCommandLock = ownsCommandLock;
    }

    synchronized boolean claimConnectionUsage() {
        if(finalized) {
            return false;
        }
        this.ownsConnectionUsage = true;
        return true;
    }

    synchronized boolean beginFinalization() {
        if(finalized) {
            return false;
        }
        finalized = true;
        return true;
    }

    synchronized boolean isFinalized() {
        return finalized;
    }

    synchronized boolean takeConnectionUsage() {
        boolean owned = ownsConnectionUsage;
        ownsConnectionUsage = false;
        return owned;
    }

    synchronized boolean takeCommandLock() {
        boolean owned = ownsCommandLock;
        ownsCommandLock = false;
        return owned;
    }

    public void registerTimeoutTask(Future<?> task) {
        this.timeoutTask = task;
    }

    public Set<String> getProgressMessageIds() {
        Set<String> theMessages = new LinkedHashSet<>();
        for(StageConfiguration sc : this.mapping.getVerification().getAcceptance()) {
            String message = sc.getMessage().getId();
            if(sc.getMessageSecondaryId() != null) {
                message += "_" + sc.getMessageSecondaryId();
            } else {
                message += "_";
            }
            theMessages.add(message);
        }
        for(StageConfiguration sc : this.mapping.getVerification().getExecution()) {
            String message = sc.getMessage().getId();
            if(sc.getMessageSecondaryId() != null) {
                message += "_" + sc.getMessageSecondaryId();
            } else {
                message += "_";
            }
            theMessages.add(message);
        }
        return theMessages;
    }

    public Instant getTime() {
        return time;
    }

    public IActivityHandler.ActivityInvocation getActivityInvocation() {
        return activityInvocation;
    }

    public OutboundMessageMapping getMapping() {
        return mapping;
    }

    public Pair<byte[], Map<String, Object>> getEncodedCommand() {
        return encodedCommand;
    }

    public String getRoute() {
        return route;
    }

    public void cancelTimeoutTimer(IDataProcessor dataProcessor, boolean expired) {
        Instant now = Instant.now();
        if(this.timeoutTask != null) {
            if(!expired) {
                this.timeoutTask.cancel(false);
            }
            this.timeoutTask = null;
            if(expired && activityInvocation != null) {
                // Inform model
                if(this.currentlyOpenStage != null) {
                    if(this.currentlyOpenStage.equals(ACCEPTANCE_STAGE_NAME)) {
                        if(!mapping.getVerification().getExecution().isEmpty()) {
                            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                                    ACCEPTANCE_STAGE_NAME, now, ActivityOccurrenceState.TRANSMISSION, null, ActivityReportState.TIMEOUT, ActivityOccurrenceState.TRANSMISSION, null));
                            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                                    EXECUTION_STAGE_NAME, now, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.TIMEOUT, ActivityOccurrenceState.VERIFICATION, null));
                        } else {
                            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                                    ACCEPTANCE_STAGE_NAME, now, ActivityOccurrenceState.TRANSMISSION, null, ActivityReportState.TIMEOUT, ActivityOccurrenceState.VERIFICATION, null));
                        }
                    } else if(this.currentlyOpenStage.equals(EXECUTION_STAGE_NAME)) {
                        dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                                EXECUTION_STAGE_NAME, now, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.TIMEOUT, ActivityOccurrenceState.VERIFICATION, null));
                    }
                }
            }
        }
    }

    public void unknownVerification(IDataProcessor dataProcessor) {
        if(!isAlive() || activityInvocation == null) {
            return;
        }
        Instant now = Instant.now();
        // Inform model
        if(this.currentlyOpenStage != null) {
            if(this.currentlyOpenStage.equals(ACCEPTANCE_STAGE_NAME)) {
                if(!mapping.getVerification().getExecution().isEmpty()) {
                    dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                            ACCEPTANCE_STAGE_NAME, now, ActivityOccurrenceState.TRANSMISSION, null, ActivityReportState.UNKNOWN, ActivityOccurrenceState.TRANSMISSION, null));
                    dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                            EXECUTION_STAGE_NAME, now, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.UNKNOWN, ActivityOccurrenceState.VERIFICATION, null));
                } else {
                    dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                            ACCEPTANCE_STAGE_NAME, now, ActivityOccurrenceState.TRANSMISSION, null, ActivityReportState.UNKNOWN, ActivityOccurrenceState.VERIFICATION, null));
                }
            } else if(this.currentlyOpenStage.equals(EXECUTION_STAGE_NAME)) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        EXECUTION_STAGE_NAME, now, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.UNKNOWN, ActivityOccurrenceState.VERIFICATION, null));
            }
        }
    }

    public boolean isAlive() {
        return this.timeoutTask != null;
    }

    public void announceVerificationStages(IDataProcessor dataProcessor) {
        Instant now = Instant.now();
        if(!mapping.getVerification().getAcceptance().isEmpty()) {
            if(activityInvocation != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        ACCEPTANCE_STAGE_NAME, now, ActivityOccurrenceState.TRANSMISSION, null, ActivityReportState.PENDING, ActivityOccurrenceState.TRANSMISSION, null));
            }
            this.currentlyOpenStage = ACCEPTANCE_STAGE_NAME;
        }
        if(!mapping.getVerification().getExecution().isEmpty()) {
            if(activityInvocation != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        EXECUTION_STAGE_NAME, now, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.PENDING, ActivityOccurrenceState.EXECUTION, null));
            }
            if(this.currentlyOpenStage == null) {
                this.currentlyOpenStage = EXECUTION_STAGE_NAME;
            }
        }
    }

    public boolean messageReceived(IDataProcessor dataProcessor, Instant time, String messageId, String secondaryId, Map<String, Object> decodedMessage, String route) {
        // Depending on the open stage, iterate
        if(this.currentlyOpenStage != null) {
            if(this.currentlyOpenStage.equals(ACCEPTANCE_STAGE_NAME)) {
                ActivityReportState acceptanceStatus = processStage(mapping.getVerification().getAcceptance(), messageId, secondaryId, decodedMessage, route);
                if(acceptanceStatus == null) {
                    // No match, skip
                    return false;
                }
                switch(acceptanceStatus) {
                    case OK:
                        return processAcceptanceOK(dataProcessor, time, acceptanceStatus);
                    case FAIL:
                    case ERROR:
                    case FATAL:
                        return processAcceptanceFail(dataProcessor, time, acceptanceStatus);
                    default:
                        return processAcceptanceDefault(dataProcessor, time, acceptanceStatus);
                }
            } else if(this.currentlyOpenStage.equals(EXECUTION_STAGE_NAME)) {
                ActivityReportState executionStatus = processStage(mapping.getVerification().getExecution(), messageId, secondaryId, decodedMessage, route);
                if(executionStatus == null) {
                    // No match, skip
                    return false;
                }
                switch(executionStatus) {
                    case OK:
                        return processExecutionOK(dataProcessor, time, executionStatus);
                    case FAIL:
                    case ERROR:
                    case FATAL:
                        return processExecutionFail(dataProcessor, time, executionStatus);
                    default:
                        return processExecutionDefault(dataProcessor, time, executionStatus);
                }
            } else {
                // Stage is unknown, ignore
                return false;
            }
        } else {
            // Opened stage is null, ignore
            return false;
        }
    }

    boolean matchesMessage(String messageId, String secondaryId, Map<String, Object> decodedMessage, String route) {
        if(ACCEPTANCE_STAGE_NAME.equals(currentlyOpenStage)) {
            return processStage(mapping.getVerification().getAcceptance(), messageId, secondaryId, decodedMessage, route) != null;
        }
        if(EXECUTION_STAGE_NAME.equals(currentlyOpenStage)) {
            return processStage(mapping.getVerification().getExecution(), messageId, secondaryId, decodedMessage, route) != null;
        }
        return false;
    }

    private ActivityReportState processStage(List<StageConfiguration> stageConfigurationList, String messageId, String secondaryId, Map<String, Object> decodedMessage, String route) {
        for(StageConfiguration sc : stageConfigurationList) {
            boolean matching = false;
            if(messageId.equals(sc.getMessage().getId())) {
                if(sc.getMessageSecondaryId() == null || Objects.equals(secondaryId, sc.getMessageSecondaryId())) {
                    // If the field for the ID correlation is defined, look for it
                    if(sc.getMessageFieldIdName() != null) {
                        Object commandId = decodedMessage.get(sc.getMessageFieldIdName());
                        Object originalId = this.encodedCommand.getSecond().get(mapping.getVerification().getFieldIdName());
                        if(commandId != null && originalId != null && Objects.deepEquals(commandId, originalId)) {
                            matching = true;
                        }
                    } else {
                        // If not, this message is anyway good
                        matching = true;
                    }
                }
            }
            if(matching) {
                // Good, derive result
                if(sc.getMessageFieldValueName() != null) {
                    Object messageDeliveredValue = decodedMessage.get(sc.getMessageFieldValueName());
                    // Either reference to argument or fixed value
                    if(sc.getReferenceArgument() != null) {
                        Object argumentValue = this.encodedCommand.getSecond().get(sc.getReferenceArgument());
                        if(Objects.equals(messageDeliveredValue, argumentValue)) {
                            return sc.getResult();
                        }
                    } else if(sc.getExpectedFixedValue() != null) {
                        Object expectedValue = ValueUtil.parse(sc.getExpectedFixedValueType(), sc.getExpectedFixedValue());
                        if(Objects.equals(messageDeliveredValue, expectedValue)) {
                            return sc.getResult();
                        }
                    }
                } else {
                    // Derive direct result
                    return sc.getResult();
                }
            }
        }
        return null;
    }

    private boolean processExecutionDefault(IDataProcessor dataProcessor, Instant time, ActivityReportState executionStatus) {
        if(getActivityInvocation() != null) {
            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    EXECUTION_STAGE_NAME, time, ActivityOccurrenceState.EXECUTION, time, executionStatus, ActivityOccurrenceState.EXECUTION, null));
        }
        return false;
    }

    private boolean processExecutionFail(IDataProcessor dataProcessor, Instant time, ActivityReportState executionStatus) {
        if(getActivityInvocation() != null) {
            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    EXECUTION_STAGE_NAME, time, ActivityOccurrenceState.EXECUTION, time, executionStatus, ActivityOccurrenceState.VERIFICATION, null));
        }
        // Stop timer
        cancelTimeoutTimer(dataProcessor, false);
        // You are done
        return true;
    }

    private boolean processExecutionOK(IDataProcessor dataProcessor, Instant time, ActivityReportState executionStatus) {
        if(getActivityInvocation() != null) {
            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    EXECUTION_STAGE_NAME, time, ActivityOccurrenceState.EXECUTION, time, executionStatus, ActivityOccurrenceState.VERIFICATION, null));
        }
        // Stop timer
        cancelTimeoutTimer(dataProcessor, false);
        // You are done
        return true;
    }

    private boolean processAcceptanceDefault(IDataProcessor dataProcessor, Instant time, ActivityReportState acceptanceStatus) {
        if(getActivityInvocation() != null) {
            dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                    ACCEPTANCE_STAGE_NAME, time, ActivityOccurrenceState.TRANSMISSION, time, acceptanceStatus, ActivityOccurrenceState.TRANSMISSION, null));
        }
        return false;
    }

    private boolean processAcceptanceFail(IDataProcessor dataProcessor, Instant time, ActivityReportState acceptanceStatus) {
        if(!mapping.getVerification().getExecution().isEmpty()) {
            if(getActivityInvocation() != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        ACCEPTANCE_STAGE_NAME, time, ActivityOccurrenceState.TRANSMISSION, null, acceptanceStatus, ActivityOccurrenceState.EXECUTION, null));
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        EXECUTION_STAGE_NAME, time, ActivityOccurrenceState.EXECUTION, null, ActivityReportState.UNKNOWN, ActivityOccurrenceState.VERIFICATION, null));
            }
        } else {
            if(getActivityInvocation() != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        ACCEPTANCE_STAGE_NAME, time, ActivityOccurrenceState.TRANSMISSION, time, acceptanceStatus, ActivityOccurrenceState.VERIFICATION, null));
            }
        }
        // Stop timer
        cancelTimeoutTimer(dataProcessor, false);
        // You are done
        return true;
    }

    private boolean processAcceptanceOK(IDataProcessor dataProcessor, Instant time, ActivityReportState acceptanceStatus) {
        if(!mapping.getVerification().getExecution().isEmpty()) {
            if(getActivityInvocation() != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        ACCEPTANCE_STAGE_NAME, time, ActivityOccurrenceState.TRANSMISSION, null, acceptanceStatus, ActivityOccurrenceState.EXECUTION, null));
            }
            this.currentlyOpenStage = EXECUTION_STAGE_NAME;
            return false;
        } else {
            if(getActivityInvocation() != null) {
                dataProcessor.forwardActivityProgress(ActivityProgress.of(activityInvocation.getActivityId(), activityInvocation.getActivityOccurrenceId(),
                        ACCEPTANCE_STAGE_NAME, time, ActivityOccurrenceState.TRANSMISSION, time, acceptanceStatus, ActivityOccurrenceState.VERIFICATION, null));
            }
            // Stop timer
            cancelTimeoutTimer(dataProcessor, false);
            // You are done
            return true;
        }
    }

    public void closeVerification(IDataProcessor dataProcessor, Instant time) {
        cancelTimeoutTimer(dataProcessor, false);
        // Report all open stage as UNKNOWN, close verification
        if(this.currentlyOpenStage != null) {
            if(this.currentlyOpenStage.equals(ACCEPTANCE_STAGE_NAME)) {
                processAcceptanceDefault(dataProcessor, time, ActivityReportState.UNKNOWN);
                if(!mapping.getVerification().getExecution().isEmpty()) {
                    processExecutionDefault(dataProcessor, time, ActivityReportState.UNKNOWN);
                }
            } else if(this.currentlyOpenStage.equals(EXECUTION_STAGE_NAME)) {
                processExecutionDefault(dataProcessor, time, ActivityReportState.UNKNOWN);
            }
        }
    }

    @Override
    public String toString() {
        return "CommandTracker{" +
                "mapping=" + mapping +
                ", route='" + route + '\'' +
                ", id=" + id +
                ", currentlyOpenStage='" + currentlyOpenStage + '\'' +
                '}';
    }
}
