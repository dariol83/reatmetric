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

import java.io.IOException;

/** Tracks a byte sequence while retaining matching suffixes on a mismatch. */
final class DelimiterMatcher {

    private final byte[] sequence;
    private final int[] prefixLengths;
    private int matched;

    DelimiterMatcher(byte[] sequence) throws IOException {
        if(sequence == null || sequence.length == 0) {
            throw new IOException("Delimiter sequence must not be empty");
        }
        this.sequence = sequence;
        this.prefixLengths = new int[sequence.length];
        for(int i = 1, prefix = 0; i < sequence.length; ++i) {
            while(prefix > 0 && sequence[i] != sequence[prefix]) {
                prefix = prefixLengths[prefix - 1];
            }
            if(sequence[i] == sequence[prefix]) {
                ++prefix;
            }
            prefixLengths[i] = prefix;
        }
    }

    boolean accept(byte value) {
        while(matched > 0 && value != sequence[matched]) {
            matched = prefixLengths[matched - 1];
        }
        if(value == sequence[matched]) {
            ++matched;
        }
        return matched == sequence.length;
    }

    int getMatchedLength() {
        return matched;
    }
}
