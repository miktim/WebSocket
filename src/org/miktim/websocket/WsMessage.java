/*
 * WsMessage. MIT (c) 2023-2026 miktim@mail.ru
 * Converts data frames of an incoming message into an InputStream.
 */
package org.miktim.websocket;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;

/**
 * WebSocket message.
 *
 * WebSocket messages are input streams of binary data or UTF-8 encoded text.
 *
 * @since 5.0
 *
 */
public class WsMessage extends InputStream {

    boolean isText = false;
    final ArrayDeque<byte[]> payloads = new ArrayDeque<byte[]>(); //
//    long available = 0;
    boolean complete = false; // the final data frame has been received 
    boolean closed = false; // stream is closed

    byte[] payload = new byte[0]; // current payload
    int off = 0; // offset in the current payload

    WsMessage(boolean isText) {
        this.isText = isText;
    }

// Pseudo message. Indicator of the end of a message queue. 
    WsMessage() {
        this.closed = true;
    }

    /**
     * Returns true if the message is UTF-8 encoded text, otherwise it is binary
     * data.
     */
    public boolean isText() {
        return isText;
    }

    /*
    @Override
    public int available() {
        return (int) Math.min(available + payload.length - off, Integer.MAX_VALUE);
    }
     */

    @Override
    public int read() throws IOException {
        do {
            if (off < payload.length) {
                return ((int) payload[off++]) & 0xFF;
            }
        } while (poolPayload());
        return -1; // end of message
    }

    private boolean poolPayload() throws IOException {
        synchronized (payloads) {
            while ((payloads.size()) == 0 && !complete) {
                if (closed) {
                    throw new IOException("Message stream closed");
                }
                try {
                    payloads.wait();
                } catch (InterruptedException e) {
//                    close();
                }
            }

            if (payloads.size() > 0) {
                payload = payloads.poll();
                off = 0;
                return true;
            }
            return false;
        }
    }

    void addPayload(byte[] bytes, boolean finalFrame) {
        synchronized (payloads) {
            if ((!finalFrame && bytes.length == 0) || closed || complete) {
                return;
            }
            payloads.add(bytes);
//            available += bytes.length;
            complete = finalFrame;
            payloads.notifyAll();
        }
    }

    /**
     * Closes the WebSocket message input stream and releases any resources
     * associated with the stream.
     * <br>
     * Once the stream is closed, attempts to read will throw an IOException.
     */
    @Override
    public void close() {
        synchronized (payloads) {
            closed = true;
            payloads.clear();
            off = payload.length;
//            available = 0;
            payloads.notifyAll();
        }
    }

    ByteArrayOutputStream toByteOutStream() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        bos.write(payload, off, payload.length - off);
        while (poolPayload()) {
            bos.write(payload);
        }
        return bos;
    }

    /**
     * Reads the REST of the message input stream as a string.
     *
     * @return WebSocket message as a String.
     * @throws WsError on any exception
     */
    public String asString() {
        try {
//            if (!isText()) {
//                throw new IOException("Is not a text");
//            }
            return toByteOutStream().toString("UTF-8");
        } catch (Throwable th) {
            throw new WsError("asString error", th);
        }
    }

    /**
     * Reads the REST of the message input stream as an array of bytes.
     *
     * @return WebSocket message as an array of bytes.
     * @throws WsError on any exception
     */
    public byte[] asByteArray() {
        try {
            return toByteOutStream().toByteArray();
        } catch (Throwable th) {
            throw new WsError("asByteArray error", th);
        }
    }

}
