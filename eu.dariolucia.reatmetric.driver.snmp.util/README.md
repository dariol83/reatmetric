# Generated SNMP model migration

Newly generated definitions label uptime in centiseconds, memory in KBytes,
storage size and usage in allocation units, allocation-unit size in bytes per
allocation unit, and error/discard counters as counts. Interface administrative
and operational status calibrations use their respective IF-MIB enumerations.

Existing generated XML is not changed automatically. Regenerate or update its
units and calibrations, and review displays, limits and downstream consumers
before deployment. The generator retains raw values; it does not calculate
seconds or byte totals. A storage byte total requires multiplying the matching
allocation-unit count and allocation-unit size with overflow checking.
