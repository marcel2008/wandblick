package media.btgn.wandblick;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.preference.PreferenceManager;

import java.util.Calendar;
import java.util.Locale;

/** Typed access to the settings. Default values live in res/xml/page_*.xml. */
final class Prefs {
    private Prefs() {}

    static SharedPreferences raw(Context c) {
        return PreferenceManager.getDefaultSharedPreferences(c);
    }

    static boolean flag(Context c, String key) {
        return raw(c).getBoolean(key, false);
    }

    static String text(Context c, String key) {
        String value = raw(c).getString(key, "");
        return value == null ? "" : value.trim();
    }

    static int number(Context c, String key, int min, int max) {
        long value;
        try {
            value = Long.parseLong(text(c, key));
        } catch (NumberFormatException e) {
            value = min;
        }
        return (int) Math.max(min, Math.min(max, value));
    }

    static String startUrl(Context c) {
        return normalizeUrl(text(c, "start_url"));
    }

    static String normalizeUrl(String url) {
        String value = url.trim();
        if (value.isEmpty() || value.matches("(?i)https?://.*")) return value;
        return "http://" + value;
    }

    static String startHost(Context c) {
        return host(startUrl(c));
    }

    static String host(String url) {
        String host = url == null ? null : Uri.parse(url).getHost();
        return host == null ? "" : host.toLowerCase(Locale.ROOT);
    }

    static boolean hostAllowed(Context c, String url) {
        String list = text(c, "allowed_hosts");
        if (list.isEmpty()) return true;
        String host = host(url);
        if (host.equals(startHost(c))) return true;
        for (String entry : list.toLowerCase(Locale.ROOT).split("[,;\\s]+")) {
            if (entry.isEmpty()) continue;
            String allowed = entry.contains("://") ? host(entry) : entry;
            if (host.equals(allowed) || host.endsWith("." + allowed)) return true;
        }
        return false;
    }

    /** The WebView tells websites light or dark according to the theme of its activity. */
    static boolean isDark(Context c) {
        String theme = text(c, "theme");
        if ("dark".equals(theme)) return true;
        if ("light".equals(theme)) return false;
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static boolean isQuiet(Context c) {
        if (!flag(c, "quiet_on")) return false;
        Calendar now = Calendar.getInstance();
        return QuietHours.contains(
                QuietHours.parse(text(c, "quiet_from")),
                QuietHours.parse(text(c, "quiet_to")),
                now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE));
    }
}
