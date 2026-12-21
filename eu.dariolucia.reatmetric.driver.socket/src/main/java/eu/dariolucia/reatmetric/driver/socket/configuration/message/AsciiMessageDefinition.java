/*
 * Copyright (c)  2023 Dario Lucia (https://www.dariolucia.eu)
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

package eu.dariolucia.reatmetric.driver.socket.configuration.message;

import eu.dariolucia.reatmetric.api.common.exceptions.ReatmetricException;
import jakarta.xml.bind.annotation.XmlAccessType;
import jakarta.xml.bind.annotation.XmlAccessorType;
import jakarta.xml.bind.annotation.XmlElement;

import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@XmlAccessorType(XmlAccessType.FIELD)
public class AsciiMessageDefinition extends MessageDefinition<String> {

    private final static Logger LOG = Logger.getLogger(AsciiMessageDefinition.class.getName());

    public static final String VAR_PREFIX = "${{";

    public static final String VAR_POSTFIX = "}}$";

    @XmlElement(name = "template")
    private String template; // This is a template message, something like "asdas asd asd as ${{param1}}$ sad ${{param2}}$" // NOSONAR

    @XmlElement(name = "symbol")
    private List<SymbolTypeFormat> symbols; // Map symbol to type/format for correct formatting

    public String getTemplate() {
        return template;
    }

    public void setTemplate(String template) {
        this.template = template;
    }

    public List<SymbolTypeFormat> getSymbols() {
        return symbols;
    }

    public void setSymbols(List<SymbolTypeFormat> symbols) {
        this.symbols = symbols;
    }

    /* ***************************************************************
     * Internal operations
     * ***************************************************************/

    private transient final List<String> variables = new ArrayList<>();
    private transient final Map<String, SymbolTypeFormat> variable2type = new TreeMap<>();
    private transient Pattern pattern;

    @Override
    public void initialise() {
        try {
            template = template.replace("\\n", "\n").replace("\\r", "\r").replace("\\t", "\t");
            variables.clear();
            variable2type.clear();
            StringBuilder grammar = new StringBuilder();
            int position = 0;
            while (true) {
                int start = template.indexOf(VAR_PREFIX, position);
                if (start < 0) {
                    grammar.append(Pattern.quote(template.substring(position)));
                    break;
                }
                String literal = template.substring(position, start);
                if (!variables.isEmpty() && literal.isEmpty()) {
                    throw new IllegalArgumentException("Adjacent ASCII fields have no delimiter");
                }
                grammar.append(Pattern.quote(literal));
                int end = template.indexOf(VAR_POSTFIX, start + VAR_PREFIX.length());
                if (end < 0) {
                    throw new IllegalArgumentException("Unterminated ASCII field");
                }
                String name = template.substring(start + VAR_PREFIX.length(), end);
                SymbolTypeFormat format = getSymbols().stream().filter(o -> o.getName().equals(name)).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("Cannot find any format configuration for symbol " + name));
                variables.add(name);
                variable2type.put(name, format);
                grammar.append("(.*?)");
                position = end + VAR_POSTFIX.length();
            }
            pattern = Pattern.compile(grammar.toString(), Pattern.DOTALL);
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Error when processing ASCII message definition " + getId() + " \"" + getTemplate() + "\": " + e.getMessage());
            throw e;
        }
    }

    @Override
    public Map<String, Object> decode(String secondaryId, String messageToProcess) throws ReatmetricException {
        try {
            Matcher matcher = pattern.matcher(messageToProcess);
            if (!matcher.matches()) {
                throw new IllegalArgumentException("ASCII message does not match template " + getId());
            }
            Map<String, Object> values = new LinkedHashMap<>();
            for (int i = 0; i < variables.size(); ++i) {
                String name = variables.get(i);
                values.put(name, variable2type.get(name).decode(matcher.group(i + 1)));
            }
            return values;
        } catch (RuntimeException e) {
            throw new ReatmetricException(e.getMessage(), e);
        }
    }

    @Override
    public String identify(String messageToIdentify) {
        return pattern.matcher(messageToIdentify).matches() ? getId() : null;
    }
    @Override
    public String encode(String secondaryId, Map<String, Object> data) throws ReatmetricException {
        String result = template;
        try {
            for(Map.Entry<String, SymbolTypeFormat> e : variable2type.entrySet()) {
                Object value = data.get(e.getKey());
                result = result.replace(VAR_PREFIX + e.getKey() + VAR_POSTFIX, e.getValue().encode(value));
            }
            return result;
        } catch (Exception e) {
            throw new ReatmetricException("Error while encoding ASCII message " + getId(), e);
        }
    }

    @Override
    public String toString() {
        return getId() + ":'" + template + "'";
    }
}

