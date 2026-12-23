/*
 * WssClientTest. MIT (c) 2026 miktim@mail.ru
 * Testing a secure WebSocket client.
 */

import static java.lang.String.format;
import java.util.Arrays;
import org.miktim.websocket.WebSocket;
import org.miktim.websocket.WsConnection;
import org.miktim.websocket.WsError;
import org.miktim.websocket.WsMessage;
import org.miktim.websocket.WsParameters;
import org.miktim.websocket.WsStatus;

public class WssClientTest {

    static String serverUri = "wss://echo.websocket.org";

    static void log(Object obj) {
        System.out.println(obj);
    }

    public static void main(String[] args) {

// define client connection event handler
        WsConnection.Handler handler = new WsConnection.Handler() {
            int msgCnt = 0;
            int msgLen = 0;
            byte[] buf;
            void checkResult(boolean isOk) {
                if(isOk) log("Ok");
                else {
                    log("FAILED!");
                }
            }
            byte[] randomBytes(int len) {
                byte[] bytes = new byte[len];
                for(int i = 0; i < len; i++) 
                    bytes[i] = (byte)(Math.random()*255);
                return bytes;
            }
            @Override
            public void onOpen(WsConnection conn, String subProtocol) {
                log(conn.getSSLSessionProtocol());
            }

            @Override
            public void onMessage(WsConnection conn, WsMessage msg) {
                msgCnt++;
                switch (msgCnt) {
                    case 1:
                        log(msg.asString());
                        log("1. Empty message");
                        conn.send("");
                        break;
                    case 2:
                        checkResult(msg.asString().equals(""));
                        log("2. A message multiple of the payload buffer length");
                        msgLen = conn.getParameters().getPayloadBufferLength()*2;
                        buf = randomBytes(msgLen);
                        conn.send(buf);
                        break;
                    case 3:
                        checkResult(Arrays.equals(msg.asByteArray(),buf));
                        log("3. A message NOT multiple of the payload buffer length");
                        msgLen = conn.getParameters().getPayloadBufferLength() + 3;
                        buf = randomBytes(msgLen);
                        conn.send(buf);
                        break;
                    case 4:
                        checkResult(Arrays.equals(msg.asByteArray(),buf));
                        log("4. Closing message stream");
                        msgLen = conn.getParameters().getPayloadBufferLength()*6 + 3;
                        buf = randomBytes(msgLen);
                        conn.send(buf);
                        conn.send(buf);
                        break;
                    case 5:
                        msg.close();
                        break;
                    case 6:
                        checkResult(Arrays.equals(msg.asByteArray(),buf));
                        log("5. Ping");
                        try {
                            Thread.sleep(conn.getParameters().getConnectionSoTimeout()*3);
                        } catch (InterruptedException ignore) {
                        }
                        checkResult(conn.isOpen());
                        conn.send("Completed.");
                        break;
                    default:
                        conn.close(msg.asString());
                }
            }

            @Override
            public void onError(WsConnection conn, Throwable err) {
// Do nothing. Log error in onClose method.      
            }

            @Override
            public void onClose(WsConnection conn, WsStatus status) {
                log(status);
            }
        };
        log(format("WssClientTest %s\r\nTrying to connect to %s",
                WebSocket.VERSION, serverUri));
        WebSocket webSocket = new WebSocket();
        try {
// use the default Java TrustStore for TLS connection 
            WsParameters wsp = (new WsParameters())
                    .setPayloadBufferLength(1024)
                    .setConnectionSoTimeout(1000, true);
            wsp.getSSLParameters().setProtocols(new String[] {"TLSv1.2"});
            webSocket.connect(serverUri, handler, wsp);
        } catch (WsError err) {
            log("Connection creation error: " + err.getCause());
        }
    }
}
