package eu.dariolucia.reatmetric.driver.snmp.util;

import org.junit.jupiter.api.Test;
import org.snmp4j.PDU;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.smi.Integer32;
import org.snmp4j.smi.Null;
import org.snmp4j.smi.OID;
import org.snmp4j.smi.VariableBinding;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises walk termination, response validation, and bounded progress with controlled responses. */
class SnmpWalkerTest {
    private static final OID ROOT = new OID("1.3.6.1.2.1");

    @Test
    void repeatedOidAboveRootFails() {
        AtomicInteger calls = new AtomicInteger();
        IOException failure = assertThrows(IOException.class, () -> SnmpWalker.walk(ROOT, request -> {
            calls.incrementAndGet();
            return event(request, response(new VariableBinding(new OID("1.3.6.1.2.1.1"), new Integer32(1))));
        }, 10, 10000));
        assertTrue(failure.getMessage().contains("did not advance"));
        assertEquals(2, calls.get());
    }

    @Test
    void rejectsErrorsEmptyResponsesAndTimeouts() {
        PDU error = response(new VariableBinding(new OID("1.3.6.1.2.1.1"), new Integer32(1)));
        error.setErrorStatus(PDU.genErr);
        assertThrows(IOException.class, () -> SnmpWalker.walk(ROOT, r -> event(r, error), 10, 10000));
        assertThrows(IOException.class, () -> SnmpWalker.walk(ROOT, r -> event(r, response()), 10, 10000));
        assertThrows(IOException.class, () -> SnmpWalker.walk(ROOT, r -> null, 10, 10000));
    }

    @Test
    void endsNormallyOutsideSubtreeOrAtEndOfMib() throws Exception {
        SnmpWalker.walk(ROOT, r -> event(r, response(new VariableBinding(new OID("1.3.6.1.3"), new Integer32(1)))), 10, 10000);
        SnmpWalker.walk(ROOT, r -> event(r, response(new VariableBinding(ROOT, Null.endOfMibView))), 10, 10000);
    }

    @Test
    void failsAtIterationLimit() {
        AtomicInteger count = new AtomicInteger();
        assertThrows(IOException.class, () -> SnmpWalker.walk(ROOT, r -> event(r, response(
                new VariableBinding(new OID("1.3.6.1.2.1." + count.incrementAndGet()), new Integer32(1)))), 2, 10000));
        assertEquals(2, count.get());
    }

    private static PDU response(VariableBinding... bindings) {
        PDU response = new PDU();
        response.setType(PDU.RESPONSE);
        for (VariableBinding binding : bindings) response.add(binding);
        return response;
    }

    private static ResponseEvent<?> event(PDU request, PDU response) {
        return new ResponseEvent<>(SnmpWalkerTest.class, null, request, response, null);
    }
}
