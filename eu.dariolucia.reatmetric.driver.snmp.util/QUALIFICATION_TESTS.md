# Qualification test results

- 2026-12-22, RMSNMP-U02: BasicComputerDriverGeneratorTest reproduced an incoming-discard counter labeled as bytes. Synthetic host-resource and interface rows verify raw unit labels and status calibration; both utility JUnit suites passed offline on Java 25. Generated values remain raw: no derived storage-byte or seconds conversion is provided. Live MIB interoperability was not tested.

- 2026-12-22, RMSNMP-U03: SnmpWalkerTest reproduced acceptance of a repeated OID. Controlled GETNEXT tests now cover repeated OIDs, error status, empty and missing responses, end-of-MIB, subtree exit and iteration limits. The walker and generator tests passed offline on Java 25 with SNMP4J 3.13.2. The time limit is checked between synchronous requests, so a request already in progress may exceed it by its configured timeout and retries; live-agent interoperability was not tested.

- 2026-12-22, RMSNMP-U01: BasicComputerDriverGeneratorTest reproduced a missing outgoing-discard mapping and shadowed error mapping. Synthetic IF-MIB rows now produce separate device and model XML definitions, distinct IDs, count units and independent driver samples. The test passed offline with Java 25 and SNMP4J 3.13.2; no live-agent interoperability was tested.

- 2026-12-22, RMSNMP-011 compatibility: BasicComputerDriverGeneratorTest reproduced generation of an empty polling group after the driver began rejecting such groups. Generated files now omit empty groups; the generator and startup validation tests passed offline.
