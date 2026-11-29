/*
 * WsListener. MIT (c) 2020-2026 miktim@mail.ru
 * Provides reading and processing of WebSocket frames.
 * Class created: 2021-01-29
 */
package org.miktim.websocket;

import java.io.EOFException;
import java.io.IOException;
import java.net.ProtocolException;
import java.net.SocketTimeoutException;
import java.util.Arrays;

class WsListener extends Thread {

    final private WsConnection conn;

    private final byte[] payloadMask = new byte[8]; // mask & temp buffer for payloadLength
    private long payloadLength;
    private boolean pingFrameSent = false;
    private boolean maskedPayload;
    private WsMessage messageStream = null;
    private long messageLength;

    WsListener(WsConnection conn) {
        this.conn = conn;
    }

    static final int OP_FINAL = 0x80;
    static final int OP_CONTINUATION = 0x0;
    static final int OP_TEXT = 0x1;
    static final int OP_BINARY = 0x2;
    static final int OP_TEXT_FINAL = 0x81;
    static final int OP_BINARY_FINAL = 0x82;
    static final int OP_CLOSE = 0x88;
    static final int OP_PING = 0x89;
    static final int OP_PONG = 0x8A;
    static final int OP_EXTENSIONS = 0x70;
    static final int MASKED_DATA = 0x80;
    static final byte[] PING_PAYLOAD = "PingPong".getBytes();
    static final byte[] EMPTY_PAYLOAD = new byte[0];

    @Override
    public void run() {
        setName("WsListener" + getName());
        conn.status.wasClean = false;
        while (!conn.status.wasClean) {
            try {
                int b1 = conn.inStream.read();
                int b2 = conn.inStream.read();
                if ((b1 | b2) == -1) {
                    throw new EOFException("Unexpected EOF");
                }
                if ((b1 & OP_EXTENSIONS) != 0) {
                    conn.close(WsStatus.PROTOCOL_ERROR, "Unautorized extension",
                            new ProtocolException());
                    throw new ProtocolException();
                }
// client MUST mask the data, server - MUST NOT
                maskedPayload = (b2 & MASKED_DATA) != 0;
//                if (Boolean.compare(conn.isClientSide(), maskedPayload) == 0) {
                if (conn.isClientSide() == maskedPayload) {
                    conn.close(WsStatus.PROTOCOL_ERROR, "Mask mismatch",
                            new ProtocolException());
                }

                readHeader(b2);

// check frame op sequence
                switch (b1) {
                    case OP_BINARY:
                    case OP_TEXT:
                    case OP_BINARY_FINAL:
                    case OP_TEXT_FINAL:
                        if (messageStream == null) {
                            messageLength = 0L;
                            messageStream = new WsMessage((b1 & OP_TEXT) > 0);
                            conn.messageQueue.add(messageStream);
                            dataFrame(b1);
                            break;
                        }
                    case OP_CONTINUATION:
                        if (messageStream != null) {
                            dataFrame(b1);
                            break;
                        }
                    case OP_FINAL:
                        if (messageStream != null) {
                            dataFrame(b1);
                            break;
                        }
                    case OP_CLOSE:
                    case OP_PING:
                    case OP_PONG:
                        controlFrame(b1);
                        break;
                    default:
                        throw new ProtocolException("Unexpected opcode");
                }

            } catch (SocketTimeoutException e) {
                if (conn.isOpen() && conn.wsp.pingEnabled && !pingFrameSent) {
                    pingFrameSent = true;
                    try {
                        WsIo.sendControlFrame(conn, OP_PING, PING_PAYLOAD, PING_PAYLOAD.length);
                    } catch (IOException ex) {
                        conn.close(WsStatus.ABNORMAL_CLOSURE, e.getMessage(), e);
                        break; // exit 
                    }
                } else {
                    conn.close(WsStatus.GOING_AWAY, "Timeout", e);
                    break; // exit
                }
            } catch (ProtocolException e) {
                conn.close(WsStatus.PROTOCOL_ERROR, e.getMessage(), e);
                break;
            } catch (IllegalStateException e) { // message queue overflow 
                conn.close(WsStatus.POLICY_VIOLATION, e.getMessage(), e);
                break;
            } catch (Exception e) {
                conn.close(WsStatus.ABNORMAL_CLOSURE, e.getMessage(), e);
                break;
            } catch (Throwable e) {
                conn.close(WsStatus.ABNORMAL_CLOSURE, e.getMessage(), e);
                e.printStackTrace(System.err);
//                WebSocket.stackTrace(e);
                break;
            }
        }
// leave listener  
        conn.cancelCloseTimer();
        if (messageStream != null) {
// close incomplete message            
            messageStream.close(); 
        }
        if (conn.messageQueue.remainingCapacity() > 0) {
// stop waiting for messages
            conn.messageQueue.add(new WsMessage()); 
        }
    }

    void readHeader(int b2) throws IOException {
// get frame payload length
        payloadLength = b2 & 0x7F;
        int toRead = 0;
        if (payloadLength == 126L) {
            toRead = 2;
        } else if (payloadLength == 127L) {
            toRead = 8;
        }
        if (toRead > 0) {
            if (WsIo.readFully(conn.inStream, payloadMask, 0, toRead) != toRead) {
                throw new EOFException("Unexpected EOF");
            }
            payloadLength = 0L;
            for (int i = 0; i < toRead; i++) {
                payloadLength <<= 8;
                payloadLength += (payloadMask[i] & 0xFF);
            }
        }
// get payload mask
        maskedPayload = (b2 & MASKED_DATA) != 0;
        if (maskedPayload) {
            toRead = 4;
            if (WsIo.readFully(conn.inStream, payloadMask, 0, toRead) != toRead) {
                throw new EOFException("Unexpected EOF");
            }
        }
    }

    void dataFrame(int opData) throws IOException, IllegalStateException {
        messageLength += payloadLength;
        if (conn.wsp.maxMessageLength != -1 && messageLength > conn.wsp.maxMessageLength) {
            IOException e = new IOException("Message too big");
            conn.close(WsStatus.MESSAGE_TOO_BIG, e.getMessage(), e);
            messageStream.close();
        }
        if (messageStream.closed) {
            skipPayload();
            return;
        }
        boolean finalFrame = (opData & OP_FINAL) != 0;
        messageStream.addPayload(readPayload(), finalFrame);
        if (finalFrame) {
            messageStream = null;
        }
    }

    byte[] readPayload() throws IOException {
// read frame payload
        byte[] framePayload = new byte[(int) payloadLength];
        if (WsIo.readFully(conn.inStream, framePayload, 0, (int) payloadLength)
                != framePayload.length) {
            throw new EOFException("Unexpected EOF");
        }
// unmask frame payload
        if (maskedPayload) {
            WsIo.umaskPayload(payloadMask, framePayload, 0, framePayload.length);
        }
        return framePayload;
    }

    void controlFrame(int b1) throws IOException {
        if (payloadLength > 125L) {
            throw new ProtocolException("Payload too big");
        }

        byte[] framePayload = readPayload();

        switch (b1) {
            case OP_PONG: {
                if (pingFrameSent
                        && Arrays.equals(framePayload, PING_PAYLOAD)) {
                    pingFrameSent = false;
                    return;
                } else {
                    throw new ProtocolException("Unexpected pong");
                }
            }
            case OP_PING:
                if (conn.isOpen()) {
                    WsIo.sendControlFrame(conn, OP_PONG, framePayload, framePayload.length);
                }
                return;
            case OP_CLOSE:  // close handshake
                synchronized (conn) {
                    if (conn.status.code == WsStatus.IS_OPEN) {
                        conn.socket.setSoTimeout(conn.wsp.handshakeSoTimeout);
                        // send approval
                        WsIo.sendControlFrame(conn, OP_CLOSE,
                                framePayload, framePayload.length);
                        // extract status code and reason
                        if (framePayload.length > 1) {
                            conn.status.set(
                                    ((framePayload[0] & 0xFF) << 8)
                                    + (framePayload[1] & 0xFF),
                                    new String(framePayload,
                                            2, framePayload.length - 2, "UTF-8"),
                                    true); //remotely
                        } else {
                            conn.status.code = WsStatus.NO_STATUS;
                        }
                    }
                    conn.status.wasClean = true;
                } // synchronized
                return;
            default:
                throw new ProtocolException("Unsupported opcode");
        }
    }

    void skipPayload() throws IOException {
        while (payloadLength > 0) {
            long n = conn.inStream.skip(payloadLength);
            if (n < 0) {
                throw new EOFException("unexpected EOF");
            }
            payloadLength -= n;
        }
    }

}
