# Qualification test results

- 2026-12-22, RMSNMP-010: SnmpSessionCommandTest reproduced a FATAL release report when the admission session was invalidated immediately before dispatch. The driver now reports execution UNKNOWN; the combined SNMP driver and utility JUnit suites passed offline on Java 25.

- 2026-12-22, RMSNMP-010: SnmpQueuedCommandShutdownTest reproduced FATAL reports for shutdown-cancelled SETs. Controlled disconnect, disposal, retry and in-flight tests now verify UNKNOWN execution reports and no driver-initiated purge. The activity occurrence remains open for user-directed consolidation. No live-agent interoperability was tested.

- 2026-12-22, RMSNMP-014: The redundant alarm-mode configuration was removed. Controlled group-health tests verify immediate failure and recovery based on the latest result of every group. Live-agent interoperability was not tested.

- 2026-12-22, RMSNMP-025: SnmpPollTransportFailureTest reproduced open sessions after a GET timeout and IOException. Controlled tests now verify session closure, ERROR status and an auto-reconnect-enabled status notification. The SNMP JUnit suite passed offline on Java 25. Core scheduling and real-agent recovery were not exercised.

- 2026-12-22, RMSNMP-026: SnmpSchedulingIsolationTest reproduced missing timer-lateness diagnostics. Scheduled invocations now expose lateness and a count of invocations at least one polling period late; scheduling and group-health tests passed offline on Java 25. Clock adjustments can affect this wall-clock measurement.

- 2026-12-22, RMSNMP-026: SnmpSetOutcomeTest reproduced absent SET request metrics. Controlled SET timeout, response and invalid-request cases pass together with SnmpCommandAdmissionTest on Java 25. The duration values are local observations and do not establish remote execution time or production latency.

- 2026-12-22, RMSNMP-026: SnmpSchedulingIsolationTest reproduced missing coalescing metrics. Two suppressed polls while a request or its mapping is blocked are now counted; scheduling and group-health JUnit tests passed offline on Java 25. Queue delay measures worker wait, not timer deadline lateness.

- 2026-12-22, RMSNMP-026: SnmpGroupHealthTest reproduced absent GET failure and timing diagnostics. Controlled timeouts, transport failures and valid samples now reconcile with debug information; SnmpGroupHealthTest and SnmpPollingBatchTest passed offline on Java 25. Request duration includes SNMP4J retry wait and is not an individual packet RTT.

- 2026-12-22, RMSNMP-026: SnmpTransportMetricsTest reproduced missing traffic counters. Synthetic SNMP4J audit events verify sent/received message-byte totals and nonzero/idle bitrate behavior without network access. The counters cover SNMP messages, not IP wire bytes; no throughput or allocation benchmark was performed.

- 2026-12-22, RMSNMP-026 (partial): SnmpGroupHealthTest reproduced the absence of per-group poll counters. Controlled successful, partial and failed acquisitions now reconcile with debug counters; driver and utility JUnit suites passed offline on Java 25. Network byte/bitrate and detailed timing metrics, load profiling and production benchmarks remain outstanding.

- 2026-12-22, RMSNMP-023: SnmpStartupValidationTest reproduced acceptance of a missing setter. Startup now validates the setter descriptor before connector creation; valid and invalid activity type and argument cases are covered by JUnit. No live-agent interoperability was tested.

- 2026-12-22, RMSNMP-020: GroupDescriptorValidationTest reproduced acceptance of non-parameter and incompatible raw-type paths. Tolerant mode excludes them and strict mode rejects them while retaining the prior mapping snapshot. Driver and utility JUnit suites passed offline on Java 25. No live-agent interoperability was tested.

- 2026-12-22, RMSNMP-020 (partial): GroupConfigurationTest reproduced polling of an unresolved destination. Unresolved OIDs are excluded, mixed groups remain degraded and a group with no resolved OIDs is failed; reinitialization restores fixed mappings. The SNMP JUnit suite passed offline on Java 25. Strict mode and descriptor/raw-type validation remain unimplemented.

- 2026-12-22, RMSNMP-024: SnmpConfigurationStreamTest reproduced JAXB closing a caller-owned input. Both loaders preserve caller ownership on success and parse failure; the main driver and referenced-device file openings use try-with-resources. The stream and startup tests passed offline on Java 25. File-descriptor stress testing was not performed.

- 2026-12-22, RMSNMP-023: SnmpActivityHandlerRouteTest reproduced read-only route advertisement. Open writable and read-only connector doubles now expose only the writable route; that test and SnmpStartupValidationTest passed offline on Java 25. Setter model descriptor and argument validation is not yet implemented.

- 2026-12-22, RMSNMP-022: SnmpSetOutcomeTest reproduced a timeout result timestamp preceding send completion. SET progress now uses the report observation time; SnmpSetOutcomeTest and SnmpSetResponseTest passed offline on Java 25. Remote execution time remains unknown.

- 2026-12-22, RMSNMP-027: SnmpStartupValidationTest reproduced acceptance of V3 at preflight. Unsupported V3 now fails validation with a clear diagnostic; the SNMP JUnit regression suite passed offline on Java 25. Live-agent interoperability was not tested.

- 2026-12-22, RMSNMP-021: SnmpDriverTest reproduced a NullPointerException for a metadata-only record. Missing content and unexpected cached objects now yield an empty rendering or fall back to archived BER; 62 SNMP JUnit tests passed offline on Java 25. Cached and archived PDU rendering remains covered.

- 2026-12-21, RMSNMP-001: Java 25, SNMP4J 3.13.2, offline Maven reactor. The rejected SET regression failed before the fix (execution OK instead of FATAL). After the fix, SnmpSetResponseTest, SnmpDriverTest and GroupConfigurationTest passed. Tests use controlled responses and do not establish agent interoperability.

- 2026-12-21, RMSNMP-002: SnmpDriverDisposalTest reproduced the missing disposal before the change. The disposal test and existing SNMP tests pass after it. In-flight operation quiescence and command cancellation remain subject to RMSNMP-007, 008 and 010.

- 2026-12-21, RMSNMP-003: SnmpPollResponseTest reproduced injection of a genErr response before the fix; it and the existing SNMP tests pass after the change. Controlled responses do not establish live-agent interoperability.

- 2026-12-21, RMSNMP-004: OidEntryExceptionTest reproduced conversion of Null to integer 5 before the fix. All mapping types now reject null and exception syntax; the targeted and existing SNMP tests pass.

- 2026-12-21, RMSNMP-005: SnmpSetEncodingTest reproduced Integer32 overflow before the fix. Boundary, overflow, fractional, non-finite, missing value, malformed OID and string cases pass after the change; the existing SNMP tests also pass.

- 2026-12-21, RMSNMP-006: SnmpTransportSelectionTest reproduced the TCP-to-UDP mapping mismatch before the fix. Mapping-selection and existing SNMP tests pass. No live-agent UDP/TCP interoperability was tested.

- 2026-12-21, RMSNMP-007: SnmpSessionCommandTest reproduced sending a queued command on a replacement session using latches. It and existing SNMP tests pass after binding admission to the original session. Immediate completion on disposal and in-flight uncertainty remain covered by findings 010 and 017.

- 2026-12-22, RMSNMP-008: SnmpPollShutdownTest reproduced disconnect returning during response mapping before the fix. Disconnect and disposal drain active mapping, discard delayed response and close-induced IOException, and wait for an in-flight SET in controlled latch tests. All SNMP module JUnit tests passed offline on Java 25 with SNMP4J 3.13.2. Pending SET cancellation remains under RMSNMP-010; tests do not establish live-agent interoperability.

- 2026-12-22, RMSNMP-009: SnmpTimerIsolationTest reproduced timer termination on both request construction and activity progress exceptions. Both cases now allow another group to run, and a stopped scheduler rejects new activity admission. The SNMP module JUnit tests passed offline on Java 25 with SNMP4J 3.13.2.

- 2026-12-22, RMSNMP-010: SnmpQueuedCommandShutdownTest reproduced lost queued activities on disconnect and disposal. Controlled tests now verify one terminal report per queued occurrence, no send, and retry after a rejected cancellation report. SnmpDriverDisposalTest verifies retention of a connector whose disposal fails. All SNMP module JUnit tests passed offline. Accepted-versus-rejected delivery remains ambiguous if a processing-model callback throws after accepting a report; reconciliation is required.

- 2026-12-22, RMSNMP-011: SnmpStartupValidationTest reproduced acceptance of a missing device file and zero polling period. Controlled tests cover preflight, rollback after a later device fails, scheduling failure after transport startup, and valid leading-dot OIDs. The SNMP module JUnit tests passed offline on Java 25 with SNMP4J 3.13.2. Duplicate names and version-specific validation remain under RMSNMP-012 and RMSNMP-027.

- 2026-12-22, RMSNMP-012: duplicate device, canonical OID, destination path and resolved ID tests, plus successful and failed mapping reinitialization tests, reproduced the previous overwrites and stale mappings and now pass. All SNMP module JUnit tests passed offline. Route uniqueness across separate drivers is outside this module's visibility.

- 2026-12-22, RMSNMP-013: GroupConfigurationPartialResponseTest reproduced a malformed OID binding aborting the entire poll. Invalid values at each response position now preserve valid siblings; duplicate, missing and unknown counts and partial alarm behavior are covered. All SNMP module JUnit tests passed offline.

- 2026-12-22, RMSNMP-014: SnmpGroupHealthTest reproduced a successful group hiding an unchecked group. It verifies unchecked, failed, empty-sample, recovery and disconnect aggregation with controlled responses; all SNMP module JUnit tests passed offline. Independent stale-deadline detection and optional-group policy remain unqualified and unimplemented.

- 2026-12-22, RMSNMP-015: OidEntryNumericTest reproduced Counter32 signed overflow and acceptance of NaN. Real SNMP4J Integer32, Counter32, Gauge32, TimeTicks, Counter64, OID and incompatible syntax boundary cases now pass, together with all SNMP module JUnit tests. Unsigned Counter64 values above Long.MAX_VALUE remain unsupported by the signed LONG mapping.

- 2026-12-22, RMSNMP-017: SnmpSetOutcomeTest reproduced GET retry inheritance and undifferentiated failures. Controlled tests cover default and configured SET targets, XML defaults, explicit rejection, commit/undo uncertainty, pre-send rejection and transport loss. All SNMP module JUnit tests passed offline; real-agent loss/retry and readback interoperability were not tested.

- 2026-12-22, RMSNMP-018: SnmpSchedulingIsolationTest reproduced a blocked GET delaying another group and SET. Controlled tests now cover blocked GET, blocked mapping, poll coalescing and SET ordering; all SNMP module JUnit tests passed offline. No production latency/throughput benchmark or live-agent concurrent-request interoperability was performed. Initial poll staggering and bounded SET admission remain outstanding.

- 2026-12-22, RMSNMP-019: SnmpCommandAdmissionTest reproduced unlimited admission. Controlled tests cover capacity rejection, expiry while the worker is blocked, pre-transmission recheck after a slow callback, no send for expired commands, metrics and queue cleanup. XML defaults and invalid-limit preflight are covered; all SNMP module JUnit tests passed offline. The default limits have not been qualified against a production workload.

- 2026-12-22, RMSNMP-016: SnmpPollingBatchTest reproduced unbounded GETs, lost values after tooBig and SNMPv1 noSuchName. Controlled tests cover binding and BER PDU size limits, bounded splitting, learned limits, per-poll v1 reprobe, raw response distribution, partial batch failure and XML defaults. Both SNMP module JUnit suites passed offline. No live-agent interoperability or production load benchmark was performed.
