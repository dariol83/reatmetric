/*
 * Copyright (c)  2024 Dario Lucia (https://www.dariolucia.eu)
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

/*
 * Original work: https://github.com/micmiu/snmp-tutorial/blob/master/snmp4j-1x-demo/src/main/java/com/micmiu/snmp4j/demo1x/SnmpWalk.java
 * Released under Apache License 2.0.
 * Author: Michael
 *
 */
package eu.dariolucia.reatmetric.driver.snmp.util;

import org.snmp4j.CommunityTarget;
import org.snmp4j.PDU;
import org.snmp4j.Snmp;
import org.snmp4j.TransportMapping;
import org.snmp4j.event.ResponseEvent;
import org.snmp4j.mp.SnmpConstants;
import org.snmp4j.smi.*;
import org.snmp4j.transport.DefaultUdpTransportMapping;

import java.io.IOException;

public class SnmpWalker {
    private static final int DEFAULT_MAX_ITERATIONS = 10000;
    private static final long DEFAULT_MAX_DURATION_MS = 300000;

    @FunctionalInterface
    interface NextRequest {
        ResponseEvent<?> send(PDU request) throws IOException;
    }

    public static void snmpWalk(String ip, String community, String targetOid) throws IOException {
        snmpWalk(ip, community, targetOid, DEFAULT_MAX_ITERATIONS, DEFAULT_MAX_DURATION_MS);
    }

    public static void snmpWalk(String ip, String community, String targetOid, int maxIterations, long maxDurationMs) throws IOException {
        Address address = GenericAddress.parse("udp:" + ip + "/161");
        if (address == null || !address.isValid()) {
            throw new IllegalArgumentException("Invalid SNMP address");
        }
        CommunityTarget<Address> target = new CommunityTarget<>();
        target.setCommunity(new OctetString(community));
        target.setAddress(address);
        target.setVersion(SnmpConstants.version2c);
        target.setTimeout(5000);
        target.setRetries(3);
        try (TransportMapping<UdpAddress> transport = new DefaultUdpTransportMapping();
             Snmp snmp = new Snmp(transport)) {
            transport.listen();
            walk(new OID(targetOid), request -> snmp.getNext(request, target), maxIterations, maxDurationMs);
        }
    }

    static void walk(OID root, NextRequest next, int maxIterations, long maxDurationMs) throws IOException {
        if (root == null || !root.isValid() || maxIterations <= 0 || maxDurationMs <= 0) {
            throw new IllegalArgumentException("Valid root and positive walk limits are required");
        }
        long start = System.nanoTime();
        PDU request = new PDU();
        request.add(new VariableBinding(root));
        for (int count = 0; count < maxIterations; ++count) {
            if (java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= maxDurationMs) {
                throw new IOException("SNMP walk time limit exceeded");
            }
            ResponseEvent<?> event = next.send(request);
            if (java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= maxDurationMs) {
                throw new IOException("SNMP walk time limit exceeded");
            }
            if (event == null || event.getError() != null || event.getResponse() == null) {
                throw new IOException("SNMP walk received no valid response", event == null ? null : event.getError());
            }
            PDU response = event.getResponse();
            if (response.getType() != PDU.RESPONSE || response.getErrorStatus() != PDU.noError || response.size() != 1) {
                throw new IOException("Invalid SNMP walk response: status=" + response.getErrorStatus() + ", bindings=" + response.size());
            }
            VariableBinding binding = response.get(0);
            if (binding == null || binding.getOid() == null || binding.getVariable() == null) {
                throw new IOException("Invalid SNMP walk binding");
            }
            if (Null.isExceptionSyntax(binding.getVariable().getSyntax())) {
                if (binding.getVariable().getSyntax() == SMIConstants.EXCEPTION_END_OF_MIB_VIEW) {
                    return;
                }
                throw new IOException("SNMP walk returned an exception value");
            }
            OID oid = binding.getOid();
            if (oid.size() < root.size() || root.leftMostCompare(root.size(), oid) != 0) {
                return;
            }
            if (oid.compareTo(request.get(0).getOid()) <= 0) {
                throw new IOException("SNMP walk did not advance: " + oid);
            }
            System.out.println(oid + " (" + binding.getVariable().getSyntaxString() + ") =  " + binding.getVariable());
            request.setRequestID(new Integer32(0));
            request.set(0, new VariableBinding(oid));
        }
        throw new IOException("SNMP walk iteration limit exceeded");
    }

    public static void main(String[] args) {
        if (args.length != 3 && args.length != 5) {
            System.err.println("Usage: SnmpWalker <host> <community> <starting OID> [max iterations max duration ms]");
            System.exit(1);
        }
        try {
            int iterations = args.length == 5 ? Integer.parseInt(args[3]) : DEFAULT_MAX_ITERATIONS;
            long duration = args.length == 5 ? Long.parseLong(args[4]) : DEFAULT_MAX_DURATION_MS;
            snmpWalk(args[0], args[1], args[2], iterations, duration);
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("SNMP walk failed: " + e.getMessage());
            System.exit(1);
        }
    }
}
