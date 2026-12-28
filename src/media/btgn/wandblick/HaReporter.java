package media.btgn.wandblick;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.UUID;

/** Reports battery, charging, motion and display to Home Assistant. Used by MotionService on the main thread. */
final class HaReporter {
    private static final String TAG = "Wandblick";
    /** Also without changes, so that Home Assistant can notice when the tablet is gone. */
    private static final long HEARTBEAT_MS = 5 * 60000L;
    private static final long RETRY_MS = 30000;

    /** Empty = not tried yet. */
    static volatile String status = "";

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread = new HandlerThread("home-assistant");
    private final Handler worker;
    private boolean busy;
    private String sent = "";
    private long sentAt;
    private long notBefore;
    private String config = "";
    /** Settings that Home Assistant refused; not tried again until they change. */
    private String refused = "";

    HaReporter(Context c) {
        context = c.getApplicationContext();
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    static String base(Context c) {
        String own = Prefs.normalizeUrl(Prefs.text(c, "ha_url"));
        return HaClient.base(own.isEmpty() ? Prefs.startUrl(c) : own);
    }

    static boolean enabled(Context c) {
        return Prefs.flag(c, "ha_on") && !Prefs.text(c, "ha_token").isEmpty() && !base(c).isEmpty();
    }

    private static String settings(Context c) {
        return base(c) + "\n" + Prefs.text(c, "ha_token") + "\n" + Prefs.text(c, "ha_name");
    }

    /** True if the stored webhook belongs to the current settings and this app version. */
    static boolean registered(Context c) {
        return !Prefs.text(c, "ha_webhook").isEmpty()
                && String.valueOf(settings(c).hashCode()).equals(Prefs.text(c, "ha_registered_for"))
                && Updater.installedName(c).equals(Prefs.text(c, "ha_app_version"));
    }

    void stop() {
        thread.quitSafely();
    }

    /** Send with the next report even if nothing changed. */
    void refresh() {
        sent = "";
        notBefore = 0;
    }

    /** Cheap if nothing changed. @param motion null = the camera is not watching */
    void report(Boolean motion, boolean display) {
        if (busy || !enabled(context)) return;
        final String base = base(context);
        final String token = Prefs.text(context, "ha_token");
        final String name = Prefs.text(context, "ha_name");
        final String wanted = settings(context);
        if (wanted.equals(refused)) {
            status = context.getString(R.string.ha_token_refused);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!wanted.equals(config)) {
            config = wanted;
            notBefore = 0;
            sent = "";
        }
        if (now < notBefore) return;

        final JSONArray sensors;
        try {
            sensors = sensors(motion, display);
        } catch (JSONException e) {
            return;
        }
        final String current = sensors.toString();
        if (current.equals(sent) && now - sentAt < HEARTBEAT_MS) return;

        busy = true;
        worker.post(new Runnable() {
            @Override
            public void run() {
                String error = null;
                boolean tokenRefused = false;
                try {
                    send(base, token, name, wanted, sensors);
                } catch (Exception e) {
                    Log.w(TAG, "Home Assistant: " + e.getClass().getSimpleName());
                    tokenRefused = e instanceof HaClient.TokenException;
                    error = Texts.error(context, e);
                }
                String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
                status = error == null ? context.getString(R.string.ha_connected, base, time)
                        : context.getString(R.string.ha_error, time, error);
                final boolean ok = error == null, stopTrying = tokenRefused;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (ok) {
                            sent = current;
                            sentAt = SystemClock.elapsedRealtime();
                        } else if (stopTrying) {
                            refused = wanted;
                        } else {
                            notBefore = SystemClock.elapsedRealtime() + RETRY_MS;
                        }
                    }
                });
            }
        });
    }

    private void send(String base, String token, String name, String wanted, JSONArray sensors) throws Exception {
        String registeredFor = String.valueOf(wanted.hashCode());
        String webhook = Prefs.text(context, "ha_webhook");
        int result = HaClient.NOT_REGISTERED;
        if (!webhook.isEmpty() && registeredFor.equals(Prefs.text(context, "ha_registered_for"))) {
            result = HaClient.OK;
            if (!registered(context)) {
                result = HaClient.updateRegistration(base, webhook, update(name));
                if (result == HaClient.OK) {
                    Prefs.raw(context).edit().putString("ha_app_version", Updater.installedName(context)).apply();
                }
            }
            if (result == HaClient.OK) result = HaClient.update(base, webhook, plain(sensors));
        }
        if (result == HaClient.OK) return;
        if (result == HaClient.NOT_REGISTERED) {
            webhook = HaClient.register(base, token, device(name));
            Prefs.raw(context).edit().putString("ha_webhook", webhook)
                    .putString("ha_registered_for", registeredFor)
                    .putString("ha_app_version", Updater.installedName(context)).apply();
        }
        for (int i = 0; i < sensors.length(); i++) {
            if (HaClient.registerSensor(base, webhook, sensors.getJSONObject(i)) != HaClient.OK) {
                throw new Problem(Problem.Kind.SENSORS_REFUSED);
            }
        }
    }

    private JSONObject device(String name) throws JSONException {
        String id = Prefs.text(context, "ha_device_id");
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
            Prefs.raw(context).edit().putString("ha_device_id", id).apply();
        }
        return update(name)
                .put("device_id", id)
                .put("app_id", "media.btgn.wandblick")
                .put("app_name", "Wandblick")
                .put("os_name", "Android")
                .put("supports_encryption", false);
    }

    private JSONObject update(String name) throws JSONException {
        return new JSONObject()
                .put("app_data", new JSONObject().put("push_websocket_channel", true))
                .put("app_version", Updater.installedName(context))
                .put("device_name", name.isEmpty() ? "Wandblick" : name)
                .put("manufacturer", Build.MANUFACTURER)
                .put("model", Build.MODEL)
                .put("os_version", Build.VERSION.RELEASE);
    }

    private JSONArray sensors(Boolean motion, boolean display) throws JSONException {
        Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        Object level = JSONObject.NULL, charging = JSONObject.NULL;
        if (battery != null) {
            int value = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            if (value >= 0 && scale > 0) level = value * 100 / scale;
            int state = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            charging = state == BatteryManager.BATTERY_STATUS_CHARGING || state == BatteryManager.BATTERY_STATUS_FULL;
        }
        return new JSONArray()
                .put(sensor("sensor", "battery_level", R.string.sensor_battery, "battery", "mdi:battery", level)
                        .put("unit_of_measurement", "%").put("state_class", "measurement"))
                .put(sensor("binary_sensor", "charging", R.string.sensor_charging, "battery_charging", "mdi:power-plug", charging))
                .put(sensor("binary_sensor", "motion", R.string.sensor_motion, "motion", "mdi:motion-sensor",
                        motion == null ? JSONObject.NULL : motion))
                .put(sensor("binary_sensor", "display", R.string.sensor_display, null, "mdi:tablet", display));
    }

    private JSONObject sensor(String type, String id, int name, String deviceClass, String icon,
                                     Object state) throws JSONException {
        JSONObject sensor = new JSONObject().put("type", type).put("unique_id", id).put("name", context.getString(name))
                .put("icon", icon).put("state", state);
        if (deviceClass != null) sensor.put("device_class", deviceClass);
        return sensor;
    }

    /** Updates may only contain these keys. */
    private static JSONArray plain(JSONArray sensors) throws JSONException {
        JSONArray result = new JSONArray();
        for (int i = 0; i < sensors.length(); i++) {
            result.put(new JSONObject(sensors.getJSONObject(i), new String[]{"type", "unique_id", "icon", "state"}));
        }
        return result;
    }
}
