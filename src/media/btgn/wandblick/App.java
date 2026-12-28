package media.btgn.wandblick;

import android.app.ActivityOptions;
import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.provider.Settings;
import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public class App extends Application {
    static final int[] PAGES = {R.xml.page_web, R.xml.page_reload, R.xml.page_display,
            R.xml.page_motion, R.xml.page_kiosk, R.xml.page_ha, R.xml.page_update};

    /** Default update address up to 1.1.0. */
    private static final String OLD_UPDATE_URL = "https://github.com/btgn-media/wandblick/releases/latest/download/";

    @Override
    public void onCreate() {
        super.onCreate();
        // Default values are stored on first start, so an unchanged old address has to be removed to get the new one.
        if (OLD_UPDATE_URL.equals(Prefs.text(this, "update_url"))) {
            Prefs.raw(this).edit().remove("update_url").remove("update_next").commit();
        }
        for (int page : PAGES) PreferenceManager.setDefaultValues(this, page, true);

        final Thread.UncaughtExceptionHandler system = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable error) {
                try {
                    handleCrash(error);
                } catch (Throwable ignored) {
                    // Never block the system handler.
                }
                if (system != null) system.uncaughtException(thread, error);
            }
        });
    }

    private void handleCrash(Throwable error) {
        long now = System.currentTimeMillis();
        long last = Prefs.raw(this).getLong("crash_time", 0);
        String when = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault()).format(new Date(now));
        // commit(): the process is about to die.
        Prefs.raw(this).edit()
                .putLong("crash_time", now)
                .putString("crash_text", when + "\nAndroid " + Build.VERSION.RELEASE + ", "
                        + Build.MANUFACTURER + " " + Build.MODEL + "\n\n" + Log.getStackTraceString(error))
                .commit();
        // Skip the restart if the app crashed less than a minute ago, to avoid a loop.
        if (!Prefs.flag(this, "crash_restart") || now - last < 60000) return;
        if (Build.VERSION.SDK_INT >= 29 && !Settings.canDrawOverlays(this)) return;
        Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        Bundle options = null;
        if (Build.VERSION.SDK_INT >= 34) {
            options = ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
        }
        PendingIntent pending = PendingIntent.getActivity(this, 1, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE, options);
        ((AlarmManager) getSystemService(Context.ALARM_SERVICE)).set(AlarmManager.RTC_WAKEUP, now + 2000, pending);
    }
}
