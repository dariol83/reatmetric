/*
 * Copyright (c) 2026 Dario Lucia (https://www.dariolucia.eu)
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
 */

package eu.dariolucia.reatmetric.driver.socket.configuration.decoding;

import eu.dariolucia.reatmetric.driver.socket.configuration.connection.AbstractConnectionConfiguration;

final class PduSizeLimit {

    private PduSizeLimit() {
        throw new AssertionError("Utility class");
    }

    static void check(AbstractConnectionConfiguration configuration, long size) throws PduLimitException {
        if(configuration != null && size > configuration.getMaxPduSize()) {
            throw new PduLimitException("PDU exceeds the configured maximum of " + configuration.getMaxPduSize() + " bytes");
        }
    }
}
