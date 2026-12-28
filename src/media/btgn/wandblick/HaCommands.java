package media.btgn.wandblick;

import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Receives commands from Home Assistant (action notify.mobile_app_...) and carries them out. Main thread only. */
final class HaCommands {
    private static final String TAG = "Wandblick";
    private static final int MAX_WAIT_S = 60;

    static volatile String status = "";

    private final MotionService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String connectedFor = "";
    private Connection connection;
    private TextToSpeech speech;
    private boolean speechReady;
    private final List<String> waiting = new ArrayList<>();

    HaCommands(MotionService service) {
        this.service = service;
    }

    /** Connects, reconnects or disconnects according to the settings. Cheap if nothing changed. */
    void sync() {
        String base = HaReporter.base(service), token = Prefs.text(service, "ha_token");
        String webhook = Prefs.text(service, "ha_webhook");
        String wanted = HaReporter.enabled(service) && HaReporter.registered(service)
                ? base + "\n" + token + "\n" + webhook : "";
        if (wanted.equals(connectedFor)) return;
        disconnect();
        connectedFor = wanted;
        if (wanted.isEmpty()) return;
        connection = new Connection(base, token, webhook);
        connection.start();
    }

    void stop() {
        disconnect();
        connectedFor = "";
        if (speech != null) speech.shutdown();
        speech = null;
    }

    private void disconnect() {
        if (connection != null) connection.end();
        connection = null;
        status = "";
    }

    private final class Connection extends Thread implements HaSocket.Listener {
        private final String base, token, webhook;
        private volatile boolean ended;
        private volatile HaSocket socket;
        private int wait = 5;

        Connection(String base, String token, String webhook) {
            super("home-assistant-commands");
            this.base = base;
            this.token = token;
            this.webhook = webhook;
        }

        void end() {
            ended = true;
            interrupt();
            HaSocket current = socket;
            if (current != null) current.close();
        }

        @Override
        public void run() {
            while (!ended) {
                HaSocket current = new HaSocket();
                socket = current;
                // end() may have run just before the assignment.
                if (ended) return;
                try {
                    current.run(base, token, webhook, this);
                } catch (Exception e) {
                    if (ended) return;
                    Log.w(TAG, "Home Assistant commands: " + e.getClass().getSimpleName());
                    status = service.getString(R.string.ha_commands_error, Texts.error(service, e));
                    // Repeating a refused token could get the tablet banned.
                    if (e instanceof HaClient.TokenException) return;
                }
                try {
                    Thread.sleep(wait * 1000L);
                } catch (InterruptedException e) {
                    return;
                }
                wait = Math.min(wait * 2, MAX_WAIT_S);
            }
        }

        @Override
        public void onReady() {
            wait = 5;
            if (!ended) status = service.getString(R.string.ha_commands_ready);
        }

        @Override
        public void onNotification(final JSONObject notification) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!ended) execute(notification);
                }
            });
        }
    }

    private void execute(JSONObject notification) {
        String message = notification.optString("message").trim();
        JSONObject data = notification.optJSONObject("data");
        if (data == null) data = new JSONObject();
        String value = data.optString("command").trim();
        MainActivity activity = MainActivity.instance;
        switch (message) {
            case "command_screen_on":
                service.wake();
                break;
            case "command_screen_off":
                service.switchOff();
                break;
            case "command_brightness":
                int percent;
                try {
                    percent = (int) Math.round(Double.parseDouble(value));
                } catch (NumberFormatException e) {
                    toast(service.getString(R.string.command_bad_brightness));
                    break;
                }
                Prefs.raw(service).edit()
                        .putString("brightness", String.valueOf(Math.max(0, Math.min(100, percent)))).apply();
                if (activity != null) activity.applyBrightness();
                break;
            case "command_webview":
                if (activity != null) activity.openPage(value);
                break;
            case "TTS":
                speak(data.optString("tts_text").trim());
                break;
            default:
                if (message.startsWith("command_")) toast(service.getString(R.string.command_unknown, message));
                else if (!message.isEmpty()) toast(message);
        }
    }

    private void toast(String text) {
        Toast.makeText(service, text, Toast.LENGTH_LONG).show();
    }

    private void speak(String text) {
        if (text.isEmpty()) return;
        if (speechReady) {
            say(text);
            return;
        }
        waiting.add(text);
        if (speech != null) return;
        speech = new TextToSpeech(service, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(final int result) {
                // May be called before the constructor has returned.
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (speech == null) return;
                        if (result == TextToSpeech.SUCCESS) {
                            speechReady = true;
                            for (String next : waiting) say(next);
                        } else {
                            toast(service.getString(R.string.no_speech));
                            speech.shutdown();
                            speech = null;
                        }
                        waiting.clear();
                    }
                });
            }
        });
    }

    private void say(String text) {
        int limit = TextToSpeech.getMaxSpeechInputLength();
        speech.speak(text.length() > limit ? text.substring(0, limit) : text, TextToSpeech.QUEUE_ADD, null, "wandblick");
    }
}
