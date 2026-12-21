/*
 * Copyright (c)  2020 Dario Lucia (https://www.dariolucia.eu)
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *          http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package eu.dariolucia.reatmetric.driver.socket.configuration;

import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.TcpClientConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.connection.UdpConnectionConfiguration;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.DatagramDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.FixedLengthDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.decoding.LengthFieldDecoding;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.AsciiMessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.BinaryMessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.message.MessageDefinition;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.OutboundMessageMapping;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.OutboundMessageType;
import eu.dariolucia.reatmetric.driver.socket.configuration.protocol.RouteConfiguration;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Unmarshaller;
import jakarta.xml.bind.annotation.*;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedList;
import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

@XmlRootElement(name = "socket", namespace = "http://dariolucia.eu/reatmetric/driver/socket")
@XmlAccessorType(XmlAccessType.FIELD)
public class SocketConfiguration {

    private static final String HOME_VAR = "$HOME";
    private static final String HOME_DIR = System.getProperty("user.home");

    private static final String PREFIX_VAR = "$PREFIX";
    private static final String PREFIX_DIR = System.getProperty("reatmetric.prefix.dir", "");

    public static SocketConfiguration load(InputStream is) throws IOException {
        try {
            JAXBContext jc = JAXBContext.newInstance(SocketConfiguration.class);
            Unmarshaller u = jc.createUnmarshaller();
            SocketConfiguration sc = (SocketConfiguration) u.unmarshal(is);
            sc.validate();
            if(sc.getMessageDefinitions() != null) {
                for (MessageDefinition<?> md : sc.getMessageDefinitions()) {
                    if(md instanceof BinaryMessageDefinition) {
                        ((BinaryMessageDefinition) md).setLocation(((BinaryMessageDefinition) md).getLocation().replace(HOME_VAR, HOME_DIR));
                        ((BinaryMessageDefinition) md).setLocation(((BinaryMessageDefinition) md).getLocation().replace(PREFIX_VAR, PREFIX_DIR));
                    }
                }
            }
            sc.initialise();
            return sc;
        } catch (JAXBException | ReatmetricException | RuntimeException e) {
            throw new IOException(e);
        }
    }

    private void validate() throws IOException {
        List<String> errors = new ArrayList<>();
        if(name == null || name.isBlank()) errors.add("socket name is required");
        if(messageDefinitions == null || messageDefinitions.isEmpty()) errors.add("message definitions are required");
        if(connections == null || connections.isEmpty()) errors.add("connections are required");
        Set<String> routes = new HashSet<>();
        Set<String> names = new HashSet<>();
        Set<String> messages = new HashSet<>();
        if(messageDefinitions != null) for(MessageDefinition<?> message : messageDefinitions) {
            if(message.getId() == null || message.getId().isBlank() || !messages.add(message.getId())) errors.add("missing or duplicate message ID " + message.getId());
            if(message instanceof BinaryMessageDefinition binary && (binary.getLocation() == null || binary.getLocation().isBlank())) errors.add("binary message " + message.getId() + ": location is required");
        }
        if(connections != null) for(AbstractConnectionConfiguration conn : connections) {
            String where = "connection " + conn.getName();
            if(conn.getName() == null || conn.getName().isBlank() || !names.add(conn.getName())) errors.add(where + ": missing or duplicate name");
            if(conn.getSource() == null || conn.getSource().isBlank() || conn.getHost() == null || conn.getHost().isBlank() || conn.getProtocol() == null || conn.getInit() == null) errors.add(where + ": source, host, protocol and init are required");
            if(conn.getLocalPort() < 0 || conn.getLocalPort() > 65535 || conn.getRemotePort() < 1 || conn.getRemotePort() > 65535) errors.add(where + ": invalid port");
            if(conn.getTimeout() < 0 || conn.getActivationTimeout() <= 0 || conn.getTxBuffer() < 0 || conn.getRxBuffer() < 0 || conn.getMaxPduSize() <= 0 || conn.getPduAssemblyTimeout() <= 0 || conn.getWriteTimeout() <= 0) errors.add(where + ": invalid transport limit or timeout");
            var decoder = conn.getDecodingStrategy();
            if(decoder == null || (conn instanceof TcpClientConnectionConfiguration && decoder instanceof DatagramDecoding) || (conn instanceof UdpConnectionConfiguration && !(decoder instanceof DatagramDecoding))) errors.add(where + ": incompatible or missing decoding strategy");
            if(decoder instanceof FixedLengthDecoding fixed && (fixed.getLength() <= 0 || fixed.getLength() > conn.getMaxPduSize())) errors.add(where + ": invalid fixed frame length");
            if(decoder instanceof LengthFieldDecoding length && (length.getHeaderNbBytesToSkip() < 0 || length.getFieldLength() < 1 || length.getFieldLength() > 8 || length.getFieldRightShift() < 0 || length.getFieldRightShift() > 63)) errors.add(where + ": invalid length field");
            RouteConfiguration route = conn.getRoute();
            if(route == null) { errors.add(where + ": route is required"); continue; }
            if(route.getName() == null || route.getName().isBlank() || !routes.add(route.getName())) errors.add(where + ": missing or duplicate route name " + route.getName());
            if(route.getQueueCapacity() <= 0) errors.add(where + ": route queue capacity must be positive");
            for(OutboundMessageMapping mapping : route.getOutboundMessages()) {
                if(mapping.getType() == null || mapping.getMessageDefinition() == null) errors.add(where + ": outbound mapping requires type and message");
                if(mapping.getType() == OutboundMessageType.PERIODIC && mapping.getPeriod() <= 0) errors.add(where + ": periodic mapping requires a positive period");
                if(mapping.getMaxWaitingTime() < 0 || mapping.getPostSentDelay() < 0) errors.add(where + ": outbound timing must be nonnegative");
                if(mapping.getVerification() != null) {
                    var verification = mapping.getVerification();
                    if(verification.getTimeout() <= 0) errors.add(where + ": verification timeout must be positive");
                    java.util.stream.Stream.concat(verification.getAcceptance().stream(), verification.getExecution().stream())
                            .forEach(stage -> { if(stage.getMessage() == null || stage.getResult() == null) errors.add(where + ": verification stage requires a message and result"); });
                }
            }
            route.getInboundMessages().forEach(mapping -> { if(mapping.getMessageDefinition() == null) errors.add(where + ": inbound mapping requires a message"); });
        }
        if(!errors.isEmpty()) throw new IOException("Invalid socket configuration: " + String.join("; ", errors));
    }

    @XmlAttribute(name = "name", required = true)
    private String name;

    @XmlAttribute(name = "description")
    private String description = "";

    @XmlElementWrapper(name = "connections")
    @XmlElements({
            @XmlElement(name="tcp",type= TcpClientConnectionConfiguration.class),
            @XmlElement(name="udp",type= UdpConnectionConfiguration.class)
    })
    private List<AbstractConnectionConfiguration> connections = new LinkedList<>();

    @XmlElementWrapper(name = "messages")
    @XmlElements({
            @XmlElement(name="ascii",type= AsciiMessageDefinition.class),
            @XmlElement(name="binary",type= BinaryMessageDefinition.class)
    })
    private List<MessageDefinition<?>> messageDefinitions = null;

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public List<AbstractConnectionConfiguration> getConnections() {
        return connections;
    }

    public void setConnections(List<AbstractConnectionConfiguration> connections) {
        this.connections = connections;
    }

    public List<MessageDefinition<?>> getMessageDefinitions() {
        return messageDefinitions;
    }

    public void setMessageDefinitions(List<MessageDefinition<?>> messageDefinitions) {
        this.messageDefinitions = messageDefinitions;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    private void initialise() throws ReatmetricException {
        for(AbstractConnectionConfiguration conn : getConnections()) {
            conn.getRoute().initialise(conn);
        }
        for(MessageDefinition<?> md : getMessageDefinitions()) {
            md.initialise();
        }
    }
}
