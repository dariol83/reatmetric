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

package eu.dariolucia.reatmetric.driver.socket.configuration.connection;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

final class TimedSocketWrite {

    @FunctionalInterface
    interface Operation {
        void run() throws IOException;
    }

    private TimedSocketWrite() {
        throw new AssertionError("Utility class");
    }

    static void run(String name, int timeout, AutoCloseable socket, Operation operation) throws IOException {
        FutureTask<Void> write = new FutureTask<>(() -> {
            operation.run();
            return null;
        });
        Thread.ofVirtual().name("Socket write " + name).start(write);
        try {
            write.get(timeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            SocketTimeoutException failure = new SocketTimeoutException("Socket write deadline exceeded");
            cancel(write, socket, failure);
            throw failure;
        } catch (InterruptedException e) {
            InterruptedIOException failure = new InterruptedIOException("Socket write interrupted");
            failure.initCause(e);
            cancel(write, socket, failure);
            Thread.currentThread().interrupt();
            throw failure;
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if(cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("Socket write failed", cause);
        }
    }

    private static void cancel(FutureTask<?> write, AutoCloseable socket, IOException failure) {
        write.cancel(true);
        try {
            socket.close();
        } catch (Exception e) {
            failure.addSuppressed(e);
        }
    }
}
