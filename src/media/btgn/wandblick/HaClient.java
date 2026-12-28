package media.btgn.wandblick;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Talks to Home Assistant's built-in mobile_app integration. No Android classes, so it can be tested.
 * https://developers.home-assistant.io/docs/api/native-app-integration/setup
 */
public final class HaClient {
    public static final int OK = 0;
    /** Home Assistant does not know this device (any more). */
    public static final int NOT_REGISTERED = 1;
    /** The device is known, but at least one sensor is not. */
    public static final int SENSOR_MISSING = 2;

    private static final int MAX_ANSWER = 256 * 1024;

    /** Home Assistant refused the token. Repeating this could get the tablet banned. */
    public static final class TokenException extends IOException {
        TokenException() {
            super("Das Zugriffstoken wurde abgelehnt");
        }
    }

    private static final class Answer {
        int code;
        String body;
    }

    private HaClient() {}

    /** Reduces an address to protocol, host and port; empty if it is not usable. */
    public static String base(String address) {
        try {
            URL url = new URL(address);
            if (url.getHost().isEmpty()) return "";
            return url.getProtocol() + "://" + url.getHost() + (url.getPort() < 0 ? "" : ":" + url.getPort());
        } catch (IOException e) {
            return "";
        }
    }

    /** @return the webhook id, which must be kept secret: it is all that is needed to send data */
    public static String register(String base, String token, JSONObject device) throws IOException {
        Answer answer = post(base + "/api/mobile_app/registrations", token, device.toString());
        if (answer.code == 401 || answer.code == 403) throw new TokenException();
        if (answer.code == 404) throw new IOException("Unter dieser Adresse antwortet kein Home Assistant mit „mobile_app“");
        if (answer.code / 100 != 2) throw new IOException("Home Assistant antwortet mit " + answer.code);
        try {
            return new JSONObject(answer.body).getString("webhook_id");
        } catch (JSONException e) {
            throw new IOException("Unerwartete Antwort von Home Assistant");
        }
    }

    /** Tells Home Assistant about a new app version or name; the sensors stay as they are. */
    public static int updateRegistration(String base, String webhook, JSONObject device) throws IOException {
        Answer answer = send(base, webhook, "update_registration", device);
        if (answer.code == 410 || answer.code == 200 && answer.body.trim().isEmpty()) return NOT_REGISTERED;
        if (answer.code / 100 != 2) throw new IOException("Home Assistant antwortet mit " + answer.code);
        return OK;
    }

    public static int registerSensor(String base, String webhook, JSONObject sensor) throws IOException {
        Answer answer = send(base, webhook, "register_sensor", sensor);
        // Unknown webhooks are answered with an empty 200.
        if (answer.code == 410 || answer.body.trim().isEmpty()) return NOT_REGISTERED;
        if (answer.code / 100 != 2) throw new IOException("Home Assistant antwortet mit " + answer.code);
        return OK;
    }

    public static int update(String base, String webhook, JSONArray sensors) throws IOException {
        Answer answer = send(base, webhook, "update_sensor_states", sensors);
        if (answer.code == 410 || answer.code == 200 && answer.body.trim().isEmpty()) return NOT_REGISTERED;
        if (answer.code / 100 != 2) throw new IOException("Home Assistant antwortet mit " + answer.code);
        try {
            JSONObject results = new JSONObject(answer.body);
            for (int i = 0; i < sensors.length(); i++) {
                JSONObject result = results.optJSONObject(sensors.getJSONObject(i).getString("unique_id"));
                if (result == null || !result.optBoolean("success")) return SENSOR_MISSING;
            }
            return OK;
        } catch (JSONException e) {
            throw new IOException("Unerwartete Antwort von Home Assistant");
        }
    }

    private static Answer send(String base, String webhook, String type, Object data) throws IOException {
        try {
            return post(base + "/api/webhook/" + webhook, null,
                    new JSONObject().put("type", type).put("data", data).toString());
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    private static Answer post(String address, String token, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(address).openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        // The token must not travel to another address.
        connection.setInstanceFollowRedirects(false);
        connection.setDoOutput(true);
        connection.setRequestProperty("Content-Type", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        try {
            OutputStream out = connection.getOutputStream();
            out.write(body.getBytes("UTF-8"));
            out.close();
            Answer answer = new Answer();
            answer.code = connection.getResponseCode();
            InputStream in = answer.code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            ByteArrayOutputStream text = new ByteArrayOutputStream();
            if (in != null) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) > 0; ) {
                    text.write(buffer, 0, n);
                    if (text.size() > MAX_ANSWER) throw new IOException("Antwort ist zu groß");
                }
            }
            answer.body = text.toString("UTF-8");
            return answer;
        } finally {
            connection.disconnect();
        }
    }
}
