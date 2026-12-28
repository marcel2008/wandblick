import media.btgn.wandblick.HaClient;
import media.btgn.wandblick.HaSocket;
import org.json.*;

/** args: address and token of a Home Assistant test instance. Needs org.json on the class path. */
public class HaTest {
    static void check(String name, boolean ok) {
        System.out.println((ok ? "OK    " : "FAIL  ") + name);
        if (!ok) System.exit(1);
    }

    static JSONObject state(String type, String id, Object value) {
        return new JSONObject().put("type", type).put("unique_id", id).put("icon", "mdi:tablet").put("state", value);
    }

    public static void main(String[] a) throws Exception {
        String base = HaClient.base(a[0] + "/lovelace/0?kiosk");
        check("address reduced to " + base, base.equals(a[0]));
        JSONObject device = new JSONObject().put("device_id", "test-1").put("app_id", "media.btgn.wandblick")
                .put("app_name", "Wandblick").put("app_version", "1").put("device_name", "Wandblick")
                .put("manufacturer", "m").put("model", "m").put("os_name", "Android").put("os_version", "15")
                .put("supports_encryption", false);
        try {
            HaClient.register(base, "wrong", device);
            check("wrong token refused", false);
        } catch (HaClient.TokenException e) {
            check("wrong token refused", true);
        }
        JSONArray states = new JSONArray().put(state("sensor", "battery_level", 25))
                .put(state("binary_sensor", "charging", false)).put(state("binary_sensor", "motion", JSONObject.NULL))
                .put(state("binary_sensor", "display", true));
        check("unknown webhook noticed", HaClient.update(base, "nonsense", states) == HaClient.NOT_REGISTERED);
        String hook = HaClient.register(base, a[1], device);
        check("missing sensors noticed", HaClient.update(base, hook, states) == HaClient.SENSOR_MISSING);
        String[] names = {"Akkustand", "Lädt", "Bewegung", "Display"}, classes = {"battery", "battery_charging", "motion", null};
        for (int i = 0; i < 4; i++) {
            JSONObject sensor = new JSONObject(states.getJSONObject(i).toString()).put("name", names[i]);
            if (classes[i] != null) sensor.put("device_class", classes[i]);
            if (i == 0) sensor.put("unit_of_measurement", "%").put("state_class", "measurement");
            check("sensor " + names[i], HaClient.registerSensor(base, hook, sensor) == HaClient.OK);
        }
        Thread.sleep(2000);
        states.getJSONObject(0).put("state", 81);
        check("update accepted", HaClient.update(base, hook, states) == HaClient.OK);

        // Registered without a channel, as by 1.3.0.
        JSONObject change = new JSONObject().put("app_data", new JSONObject().put("push_websocket_channel", true))
                .put("app_version", "2").put("device_name", "Wandblick").put("manufacturer", "m").put("model", "m")
                .put("os_version", "15");
        check("registration updated", HaClient.updateRegistration(base, hook, change) == HaClient.OK);
        try {
            new HaSocket().run(base, "wrong", hook, null);
        } catch (HaClient.TokenException e) {
            check("socket: wrong token refused", true);
        }
        final java.util.concurrent.BlockingQueue<String> events = new java.util.concurrent.LinkedBlockingQueue<>();
        final HaSocket socket = new HaSocket();
        Thread thread = new Thread(() -> {
            try {
                socket.run(base, a[1], hook, new HaSocket.Listener() {
                    @Override
                    public void onReady() {
                        events.add("ready");
                    }

                    @Override
                    public void onNotification(JSONObject n) {
                        events.add(n.optString("message") + "|" + n.getJSONObject("data").optString("command"));
                    }
                });
            } catch (java.io.IOException e) {
                events.add("closed");
            }
        });
        thread.start();
        check("socket: channel open", "ready".equals(events.poll(10, java.util.concurrent.TimeUnit.SECONDS)));
        String[] values = {"40", new String(new char[70000]).replace("\0", "ä")};
        for (int i = 0; i < 2; i++) {
            // Long enough for a ping of the server.
            if (i == 1) Thread.sleep(65000);
            java.net.HttpURLConnection c = (java.net.HttpURLConnection)
                    new java.net.URL(base + "/api/services/notify/mobile_app_wandblick").openConnection();
            c.setDoOutput(true);
            c.setRequestProperty("Authorization", "Bearer " + a[1]);
            c.setRequestProperty("Content-Type", "application/json");
            c.getOutputStream().write(new JSONObject().put("message", "command_brightness")
                    .put("data", new JSONObject().put("command", values[i])).toString().getBytes("UTF-8"));
            check("notify action answers " + c.getResponseCode(), c.getResponseCode() == 200);
            check("socket: command " + (i + 1) + " received",
                    ("command_brightness|" + values[i]).equals(events.poll(10, java.util.concurrent.TimeUnit.SECONDS)));
        }
        socket.close();
        check("socket: ends when closed", "closed".equals(events.poll(5, java.util.concurrent.TimeUnit.SECONDS)));
    }
}
