package media.btgn.wandblick;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Looks for new versions at the configured address and hands them to Android's installer. */
final class Updater {
    private static final String TAG = "Wandblick";
    private static final long CHECK_INTERVAL_MS = 6 * 3600 * 1000L;
    private static final long RETRY_INTERVAL_MS = 3600 * 1000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Newest version found that is not installed yet; main thread only. */
    static UpdateInfo available;
    private static boolean busy;

    interface Callback {
        /** Called on the main thread. Both null: already up to date. */
        void onResult(UpdateInfo update, String error);
    }

    private Updater() {}

    static int installedCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return Integer.MAX_VALUE;
        }
    }

    static String installedName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    static boolean checkDue(Context c) {
        if (busy || !Prefs.flag(c, "update_auto") || Prefs.text(c, "update_url").isEmpty()) return false;
        long wait = Prefs.raw(c).getLong("update_next", 0) - System.currentTimeMillis();
        // A larger value means that the clock was changed.
        return wait <= 0 || wait > CHECK_INTERVAL_MS;
    }

    static void check(Context context, final Callback callback) {
        final Context c = context.getApplicationContext();
        final String address = Prefs.normalizeUrl(Prefs.text(c, "update_url"));
        if (address.isEmpty()) {
            callback.onResult(null, c.getString(R.string.update_no_address));
            return;
        }
        if (busy) {
            callback.onResult(null, c.getString(R.string.update_busy));
            return;
        }
        busy = true;
        new Thread("update-check") {
            @Override
            public void run() {
                UpdateInfo found = null;
                String error = null;
                try {
                    found = UpdateInfo.fetch(address);
                } catch (Exception e) {
                    Log.w(TAG, "Update check failed", e);
                    error = Texts.error(c, e);
                }
                final UpdateInfo update = found != null && found.versionCode > installedCode(c) ? found : null;
                final String message = error;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        Prefs.raw(c).edit().putLong("update_next", System.currentTimeMillis()
                                + (message == null ? CHECK_INTERVAL_MS : RETRY_INTERVAL_MS)).apply();
                        if (message == null) available = update;
                        callback.onResult(update, message);
                    }
                });
            }
        }.start();
    }

    /** True if Android lets this app update itself without a confirmation. */
    static boolean isSilent(Context c) {
        return AdminReceiver.manager(c).isDeviceOwnerApp(c.getPackageName());
    }

    static boolean mayInstall(Context c) {
        if (Build.VERSION.SDK_INT < 26 || isSilent(c)) return true;
        try {
            return (Boolean) PackageManager.class.getMethod("canRequestPackageInstalls").invoke(c.getPackageManager());
        } catch (Exception e) {
            return true;
        }
    }

    static void install(Context context, final UpdateInfo update) {
        final Context c = context.getApplicationContext();
        if (busy) return;
        busy = true;
        new Thread("update-install") {
            @Override
            public void run() {
                String error = null;
                File file = new File(c.getCacheDir(), "update.apk");
                try {
                    update.download(file);
                    commit(c, file);
                } catch (Exception e) {
                    Log.w(TAG, "Update failed", e);
                    error = c.getString(R.string.update_failed, Texts.error(c, e));
                } finally {
                    file.delete();
                }
                final String message = error;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        busy = false;
                        if (message != null) Toast.makeText(c, message, Toast.LENGTH_LONG).show();
                    }
                });
            }
        }.start();
    }

    /** Android itself rejects the file if it is not signed with the key of the installed app. */
    private static void commit(Context c, File file) throws Exception {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) {
            // 2 = USER_ACTION_NOT_REQUIRED; Android still asks where it does not allow this.
            PackageInstaller.SessionParams.class.getMethod("setRequireUserAction", int.class).invoke(params, 2);
        }
        int id = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(id);
        try {
            OutputStream out = session.openWrite("app", 0, file.length());
            InputStream in = new FileInputStream(file);
            try {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                session.fsync(out);
            } finally {
                in.close();
                out.close();
            }
            // Must stay mutable: Android adds the result to this intent.
            PendingIntent result = PendingIntent.getBroadcast(c, id, new Intent(c, Result.class),
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0));
            session.commit(result.getIntentSender());
        } catch (Exception e) {
            session.abandon();
            throw e;
        } finally {
            session.close();
        }
    }

    /** Receives the installer's answer. After a successful update BootReceiver restarts the app. */
    public static class Result extends BroadcastReceiver {
        @Override
        public void onReceive(Context c, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm == null) return;
                try {
                    c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException e) {
                    Log.w(TAG, "Confirmation could not be shown", e);
                }
            } else if (status != PackageInstaller.STATUS_SUCCESS
                    && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                Toast.makeText(c, c.getString(R.string.update_not_installed,
                        intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)), Toast.LENGTH_LONG).show();
            }
        }
    }
}
