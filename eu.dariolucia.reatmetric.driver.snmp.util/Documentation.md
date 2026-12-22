# SNMP utility notes

The computer driver generator maps IF-MIB `ifOutDiscards` to `.1.3.6.1.2.1.2.2.1.19` and `ifOutErrors` to `.1.3.6.1.2.1.2.2.1.20`. Both are counters measured in `count`.

Previously generated configurations may map `.20` to `Out_Discards` and omit `Out_Errors`. Review and migrate device and processing-model XML together: add a distinct `.19` discard mapping and ensure `.20` is identified as errors. Generated IDs may shift when entries are added. Preserve existing IDs and archived meaning where possible; historical values recorded under the old discard label were error counts and should not be reinterpreted as discard counts without an archive migration plan.

The generator omits polling groups for which the agent exposes no matching entries, so the resulting device configuration passes the driver's nonempty-group validation.
