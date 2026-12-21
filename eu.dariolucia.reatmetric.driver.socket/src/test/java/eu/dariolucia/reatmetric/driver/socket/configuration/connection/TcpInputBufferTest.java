package eu.dariolucia.reatmetric.driver.socket.configuration.connection;

import org.junit.jupiter.api.Test;
import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Checks TCP sessions buffer stream reads and preserve bytes for subsequent frames. */
class TcpInputBufferTest {
    @Test
    void sessionInputReadsChunksAndKeepsFollowingFrame() throws Exception {
        byte[] bytes = "FIRST;SECOND;".getBytes(StandardCharsets.US_ASCII);
        AtomicInteger singleReads = new AtomicInteger();
        AtomicInteger bulkReads = new AtomicInteger();
        InputStream input = new ByteArrayInputStream(bytes) {
            @Override public synchronized int read() { singleReads.incrementAndGet(); return super.read(); }
            @Override public synchronized int read(byte[] b, int off, int len) { bulkReads.incrementAndGet(); return super.read(b, off, len); }
        };
        Socket socket = new Socket() {
            @Override public void connect(SocketAddress address, int timeout) { }
            @Override public InputStream getInputStream() { return input; }
            @Override public OutputStream getOutputStream() { return OutputStream.nullOutputStream(); }
        };
        TcpClientConnectionConfiguration connection = new TcpClientConnectionConfiguration() {
            @Override Socket createSocket() { return socket; }
        };
        connection.setHost("localhost");
        connection.setRemotePort(1);
        connection.setOpen(true);
        Method establish = TcpClientConnectionConfiguration.class.getDeclaredMethod("establishConnection");
        establish.setAccessible(true);
        try {
            establish.invoke(connection);
            Field field = TcpClientConnectionConfiguration.class.getDeclaredField("inputStream");
            field.setAccessible(true);
            InputStream session = (InputStream) field.get(connection);
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            for(int i = 0; i < bytes.length; i++) result.write(session.read());
            assertArrayEquals(bytes, result.toByteArray());
            assertEquals(0, singleReads.get());
            assertEquals(1, bulkReads.get());
        } finally {
            connection.setOpen(false);
            socket.close();
        }
    }
}
