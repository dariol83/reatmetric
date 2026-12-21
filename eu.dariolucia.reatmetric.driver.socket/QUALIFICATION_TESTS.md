# Socket driver qualification record

## 2026-12-21 — RMSOCK-001

Using OpenJDK 25.0.2 and Maven 3.8.6 in offline mode, the UDP lifecycle test
reproduced the explicit local-port failure (`Already bound`) before the fix;
the ephemeral-port case passed. After the fix, `mvn -o -f
eu.dariolucia.reatmetric.driver.socket/pom.xml test` compiled the module and
passed all six tests, including bidirectional datagram exchange on explicit and
ephemeral local ports.

## 2026-12-21 — RMSOCK-002

The idle UDP shutdown tests failed before the fix for both zero and positive
receive timeouts because the reader remained blocked. After the fix, the
offline module test command above passed all nine tests. Coverage includes
close and immediate reopen, configured receive timeouts, expected-close log
suppression, and a reader that exceeds the five-second stop deadline.

## 2026-12-21 — RMSOCK-003

Before the fix, a controlled TCP connect could not be cancelled by shutdown,
and concurrent closes allowed reopening before route reset finished. The
offline module test command above passed all 12 tests after the fix, including
those two reproductions and repeated failed TCP connections using a fixed
local port.

## 2026-12-21 — RMSOCK-004

Before the fix, timeout-split frames were corrupted or lost with each of the
four TCP decoding strategies. The offline module test command above passed all
16 tests after the fix. The new loopback cases pause beyond the socket timeout
at every byte split, then verify both the original and the following frame.

## 2026-12-21 — RMSOCK-005

The four EOF regression cases failed before the fix: delimiter readers stayed
active after EOF, and fixed/length-field readers forwarded truncated PDUs. The
offline module test command above passed all 20 tests after the fix. Loopback
tests close the peer at every prefix of each framing strategy and assert that
the connection becomes inactive without forwarding an incomplete PDU.

## 2026-12-21 — RMSOCK-006

Before the fix, the overlap and empty-delimiter cases failed for both ASCII
and binary framing. The offline module test command above passed all 24 tests
after the fix, including comparisons against independent string searches for
AB, AAB and ABAB and consecutive binary frames.

## 2026-12-21 — RMSOCK-007

The length-field tests reproduced unsigned-shift, narrowing, configuration and
zero-body defects before the fix. The offline module test command above passed
all 30 tests after the fix, covering both byte orders and field widths 1–8,
mask/shift/offset combinations, header inclusion and invalid lengths.

## 2026-12-21 — RMSOCK-008

Before the fix, all four TCP strategies accepted PDUs above 1 MiB, and idle or
continuously arriving partial PDUs could exceed an assembly deadline. The
offline module test command above passed all 38 tests after the fix. Coverage
includes configured size boundaries, early length rejection, UDP discard and
counting, deadline expiry with and without a socket timeout, and reopening a
TCP connection to receive a complete PDU after a deadline violation.

## 2026-12-21 — RMSOCK-009

The identity regression tests reproduced removal of the wrong internal
tracker and collisions between activity occurrences with equal low 32 bits.
The offline module test command above passed all 40 tests after the fix,
including reverse-order acknowledgements and verification cleanup.

## 2026-12-21 — RMSOCK-010

Before the fix, all four on-demand completion paths left two command-lock
permits available. The offline module test command above passed all 44 tests
after the fix, including no-verification, acknowledgement, timeout and failed
write paths, along with a check that a competing command cannot acquire the
lock while the first is active.

## 2026-12-21 — RMSOCK-011

Before the fix, a queued acknowledgement could complete commands from both
the old and the new session, and an old queued command could be transmitted
after reconnection. The full offline module suite passed 46 tests after the
change. Three targeted session tests also passed, covering those interleavings,
a queued timeout and an abrupt loopback TCP disconnect with a pending activity.

## 2026-12-21 — RMSOCK-012

Before the fix, disconnecting an internal command threw a null-pointer
exception, and an injected reporting failure interrupted cleanup of subsequent
trackers. The offline module test command above passed all 49 tests after the
fix, including acceptance-only, execution-only, two-stage and activity-driven
trackers, timer cancellation and connection-usage cleanup.

## 2026-12-21 — RMSOCK-013

Before the fix, missing correlation IDs matched each other, binary IDs were
compared by reference, and duplicate outstanding IDs were accepted. The
offline module test command above passed all 53 tests after the fix, including
missing/null/mismatched IDs, binary values, duplicate admission and ambiguous
acknowledgements.

## 2026-12-21 — RMSOCK-015

Before the fix, a periodic command waiting on a lock delayed an unrelated
verification timeout, and an unchecked encoding failure stopped the shared
timer. The offline module test command above passed all 56 tests after the
fix, including timeout delivery, recovery after an encoding failure and
coalescing periodic ticks while the worker is busy.

## 2026-12-21 — RMSOCK-016

Before the fix, a blocked route held up another route and the shared worker
accepted an unbounded backlog. Additional reproductions showed that a stalled
TCP write had no deadline and post-send delay blocked route processing. The
offline module test command above passed all 68 tests after the change,
including bounded queues, TCP backpressure, counted UDP drops, write deadline,
same-route and cross-route responsiveness, ordered post-send delay, retrying
verification timeouts when the queue is full, and an acknowledgement received
while a write was in progress.

These are functional tests. Device-specific throughput, latency percentiles,
heap and loss targets have not been established or qualified.

## RMSOCK-017 activity admission and cleanup

The focused JUnit tests reproduced retained verification registrations and a
leaked command lock when reporting failed. The socket-module offline Maven test
run passed 71 tests after the fixes, including bounded activity admission and
the existing command-lock and write-failure regressions. Reporting failures are
logged; delivery of a failure report cannot be guaranteed when its receiver fails.

## RMSOCK-018 computed-field isolation

JUnit reproduced stale missing variables, collisions after name normalization,
and mixed values during concurrent evaluation. The isolated evaluations reject
missing or ambiguous variables and retain no script state between messages.
The socket-module offline Maven test run passed all 74 tests.

## RMSOCK-019 ASCII template validation

JUnit reproduced acceptance of incorrect prefixes, suffixes and adjacent
fields. Identification and decoding now use the same complete template match.
The socket-module offline Maven test run passed all 77 tests.

## RMSOCK-020 inbound mapping isolation

JUnit reproduced modification of wire fields across mappings and injection of
an original value after a computed-field failure. Each mapping now evaluates
its own copy and skips injection if a computation fails.
The socket-module offline Maven test run passed all 79 tests.

## RMSOCK-014 telemetry without verification subscribers

JUnit reproduced an exception for telemetry received before any command
registration. Verification now ignores messages without candidate trackers.
The socket-module offline Maven test run passed all 80 tests.

## RMSOCK-021 activity mapping selection

JUnit reproduced a periodic mapping shadowing an activity and acceptance of
duplicate activity IDs. Route initialization now validates and indexes only
activity-driven mappings, including checked entity-offset arithmetic.
The socket-module offline Maven test run passed all 82 tests.

## RMSOCK-022 locale-independent formatting

JUnit reproduced decimal-comma output under the German default locale.
Explicit, derived and auto-increment formats use the locale-neutral root locale.
The socket-module offline Maven test run passed all 83 tests.

## RMSOCK-023 configuration validation

JUnit reproduced an unchecked failure for missing message definitions and
exercises missing routes, incompatible framing, duplicate routes, invalid
queue capacity and periodic schedules. Validation runs during configuration
loading; worker setup shuts down partially created executors on failure.
The socket-module offline Maven test run passed all 85 tests.

## RMSOCK-024 TCP input buffering

JUnit reproduced one underlying read per byte and checks that buffered bytes
remain available across consecutive frames. Inbound definitions are identified
once in configuration order. Throughput, CPU, allocations and p99 latency have
not been benchmarked against a representative deployment workload.
The socket-module offline Maven test run passed all 86 tests.

## RMSOCK-025 operational metrics

JUnit reproduced the empty diagnostics and verifies counters and bitrate on
simulated traffic. The counters track complete PDUs and payload bytes, not IP
overhead. Metric overhead has not been measured at target device rates.
The socket-module offline Maven test run passed all 88 tests.

## RMSOCK-026 on-demand activation deadline

JUnit reproduced the ignored activation failure and uninterruptible wait.
Activation uses the configured deadline and interruption stops the wait while
preserving the interrupt status.
The socket-module offline Maven test run passed all 90 tests.

## RMSOCK-027 driver disposal

JUnit reproduced disposal returning successfully with a blocked route worker.
Shutdown rejects new admission and reopening, closes transports, finalizes route
state and reports failure if workers do not terminate within the deadline.
The socket-module offline Maven test run passed all 92 tests.

## RMSOCK-028 verification release timing

JUnit reproduced the verification timer starting on registration and checks a
write lasting longer than the verification interval. Registration remains early;
the timer starts after successful transmission and early acknowledgements wait for
write completion. Events are resolved in route queue order.
The socket-module offline Maven test run passed all 94 tests.

## RMSOCK-029 binary verification wildcard

JUnit reproduced failure to match a binary secondary ID against a wildcard
stage. Exact and wildcard lookups now share typed keys and deduplicate trackers.
The socket-module offline Maven test run passed all 96 tests.

## RMSOCK-030 binary definition selection

JUnit reproduced rendering with the wrong schema when definitions share a
secondary ID, and acceptance of ambiguous wire matches. Receive and archived
rendering now identify against all route definitions and reject ambiguity.
The socket-module offline Maven test run passed all 98 tests.
