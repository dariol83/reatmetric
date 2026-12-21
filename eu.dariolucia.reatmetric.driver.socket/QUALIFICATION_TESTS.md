# Socket driver qualification record

## 2026-12-21 — RMSOCK-001

Using OpenJDK 25.0.2 and Maven 3.8.6 in offline mode, the UDP lifecycle test
reproduced the explicit local-port failure (`Already bound`) before the fix;
the ephemeral-port case passed. After the fix, `mvn -o -f
eu.dariolucia.reatmetric.driver.socket/pom.xml test` compiled the module and
passed all six tests, including bidirectional datagram exchange on explicit and
ephemeral local ports.
