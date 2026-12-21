# Qualification test results

- 2026-12-21, RMSNMP-001: Java 25, SNMP4J 3.13.2, offline Maven reactor. The rejected SET regression failed before the fix (execution OK instead of FATAL). After the fix, SnmpSetResponseTest, SnmpDriverTest and GroupConfigurationTest passed. Tests use controlled responses and do not establish agent interoperability.

- 2026-12-21, RMSNMP-002: SnmpDriverDisposalTest reproduced the missing disposal before the change. The disposal test and existing SNMP tests pass after it. In-flight operation quiescence and command cancellation remain subject to RMSNMP-007, 008 and 010.
