package media.btgn.wandblick;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Description of a published version plus the plain download code. No Android classes, so it can be tested. */
public final class UpdateInfo {
    private static final int MAX_JSON = 64 * 1024;
    private static final int MAX_APK = 100 * 1024 * 1024;

    public final int versionCode;
    public final String versionName;
    public final URL apk;
    public final String sha256;
    public final String notes;

    private UpdateInfo(JSONObject json, URL source) throws JSONException, IOException {
        versionCode = json.getInt("versionCode");
        versionName = json.getString("versionName");
        apk = new URL(source, json.getString("file"));
        sha256 = json.getString("sha256").toLowerCase(Locale.ROOT);
        notes = json.optString("notes", "");
    }

    /** Accepts the folder or the full address of version.json. */
    public static String jsonUrl(String address) {
        if (address.endsWith(".json")) return address;
        return address.endsWith("/") ? address + "version.json" : address + "/version.json";
    }

    public static UpdateInfo fetch(String address) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        URL source = new URL(jsonUrl(address));
        copy(source, out, MAX_JSON);
        try {
            return new UpdateInfo(new JSONObject(out.toString("UTF-8")), source);
        } catch (JSONException e) {
            throw new IOException("version.json ist ungültig");
        }
    }

    /** Downloads the APK and deletes it again if the checksum does not match. */
    public void download(File target) throws IOException {
        OutputStream out = new FileOutputStream(target);
        String actual;
        try {
            actual = copy(apk, out, MAX_APK);
        } finally {
            out.close();
        }
        if (!actual.equals(sha256)) {
            target.delete();
            throw new IOException("Prüfsumme der Datei stimmt nicht");
        }
    }

    private static String copy(URL url, OutputStream out, int limit) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(10000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Cache-Control", "no-cache");
        try {
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("Server antwortet mit " + code);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            InputStream in = connection.getInputStream();
            byte[] buffer = new byte[16384];
            int total = 0;
            for (int n; (n = in.read(buffer)) > 0; ) {
                total += n;
                if (total > limit) throw new IOException("Datei ist zu groß");
                digest.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        } finally {
            connection.disconnect();
        }
    }
}
