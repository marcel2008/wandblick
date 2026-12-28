package media.btgn.wandblick;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.security.SecureRandom;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * Minimal WebSocket client for the notification channel of Home Assistant's mobile_app integration.
 * No Android classes, so it can be tested.
 */
public final class HaSocket implements Closeable {
    public interface Listener {
        void onReady();

        /** @param notification the content of the notify action: message, title, data */
        void onNotification(JSONObject notification);
    }

    /** Home Assistant pings about once a minute, so longer silence means that the connection is dead. */
    private static final int SILENCE_MS = 150000;
    private static final int MAX_MESSAGE = 1024 * 1024;
    private static final String BASE64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

    private final SecureRandom random = new SecureRandom();
    private volatile Socket socket;
    private volatile boolean closed;
    private DataInputStream in;
    private OutputStream out;

    /** Blocks until the connection ends, which is always reported as an exception. */
    public void run(String base, String token, String webhook, Listener listener) throws IOException {
        try {
            connect(new URL(base));
            expect("auth_required");
            send(new JSONObject().put("type", "auth").put("access_token", token));
            JSONObject answer = new JSONObject(read());
            if ("auth_invalid".equals(answer.optString("type"))) throw new HaClient.TokenException();
            if (!"auth_ok".equals(answer.optString("type"))) throw new IOException("Anmeldung fehlgeschlagen");
            send(new JSONObject().put("id", 1).put("type", "mobile_app/push_notification_channel")
                    .put("webhook_id", webhook));
            answer = new JSONObject(read());
            if (!answer.optBoolean("success")) throw new IOException("Befehle wurden abgelehnt");
            listener.onReady();
            while (true) {
                JSONObject event = new JSONObject(read()).optJSONObject("event");
                if (event != null) listener.onNotification(event);
            }
        } catch (JSONException e) {
            throw new IOException("Unerwartete Antwort von Home Assistant");
        } finally {
            close();
        }
    }

    @Override
    public void close() {
        closed = true;
        Socket current = socket;
        if (current == null) return;
        try {
            current.close();
        } catch (IOException ignored) {
            // Already gone.
        }
    }

    private void expect(String type) throws IOException, JSONException {
        if (!type.equals(new JSONObject(read()).optString("type"))) throw new IOException("Unerwartete Antwort");
    }

    private void connect(URL url) throws IOException {
        boolean secure = "https".equals(url.getProtocol());
        int port = url.getPort() < 0 ? url.getDefaultPort() : url.getPort();
        Socket plain = new Socket();
        socket = plain;
        if (closed) throw new IOException("Beendet");
        String host = url.getHost();
        // URL keeps the brackets of an IPv6 address.
        String name = host.startsWith("[") ? host.substring(1, host.length() - 1) : host;
        plain.connect(new InetSocketAddress(name, port), 10000);
        plain.setSoTimeout(SILENCE_MS);
        if (secure) {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(plain, name, port, true);
            socket = ssl;
            ssl.startHandshake();
            // Unlike HttpsURLConnection, a plain SSLSocket does not compare the name in the certificate.
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(name, ssl.getSession())) {
                throw new IOException("Das Zertifikat gehört nicht zu " + name);
            }
        }
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        out = socket.getOutputStream();
        String request = "GET /api/websocket HTTP/1.1\r\nHost: " + host + ":" + port
                + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "
                + key() + "\r\n\r\n";
        out.write(request.getBytes("US-ASCII"));
        out.flush();
        String status = line();
        if (!status.contains(" 101 ")) throw new IOException("Keine WebSocket-Verbindung möglich (" + status + ")");
        while (!line().isEmpty()) {
            // Skip the headers.
        }
    }

    /** 16 random bytes in Base64: 22 characters, the last one carries only two bits. */
    private String key() {
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < 21; i++) key.append(BASE64.charAt(random.nextInt(64)));
        return key.append("AQgw".charAt(random.nextInt(4))).append("==").toString();
    }

    private String line() throws IOException {
        StringBuilder text = new StringBuilder();
        for (int c; (c = in.readUnsignedByte()) != '\n'; ) {
            if (text.length() > 8192) throw new IOException("Unerwartete Antwort");
            if (c != '\r') text.append((char) c);
        }
        return text.toString();
    }

    /** Next text message; answers pings on the way. */
    private String read() throws IOException {
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int first = in.readUnsignedByte(), opcode = first & 0x0f;
            int second = in.readUnsignedByte();
            long length = second & 0x7f;
            if (length == 126) length = in.readUnsignedShort();
            else if (length == 127) length = in.readLong();
            if ((second & 0x80) != 0 || length < 0 || message.size() + length > MAX_MESSAGE) {
                throw new IOException("Ungültige Nachricht");
            }
            byte[] data = new byte[(int) length];
            in.readFully(data);
            if (opcode == 8) throw new IOException("Verbindung wurde beendet");
            if (opcode == 9) write(10, data);
            if (opcode > 2) continue;
            message.write(data, 0, data.length);
            if ((first & 0x80) != 0) return message.toString("UTF-8");
        }
    }

    private void send(JSONObject message) throws IOException {
        write(1, message.toString().getBytes("UTF-8"));
    }

    private void write(int opcode, byte[] data) throws IOException {
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x80 | opcode);
        if (data.length < 126) {
            frame.write(0x80 | data.length);
        } else if (data.length < 65536) {
            frame.write(0x80 | 126);
            frame.write(data.length >> 8);
            frame.write(data.length);
        } else {
            throw new IOException("Nachricht ist zu groß");
        }
        byte[] mask = new byte[4];
        random.nextBytes(mask);
        frame.write(mask, 0, 4);
        for (int i = 0; i < data.length; i++) frame.write(data[i] ^ mask[i % 4]);
        out.write(frame.toByteArray());
        out.flush();
    }
}
