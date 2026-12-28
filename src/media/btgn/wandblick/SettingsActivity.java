package media.btgn.wandblick;

import android.Manifest;
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.preference.EditTextPreference;
import android.preference.ListPreference;
import android.preference.Preference;
import android.preference.PreferenceActivity;
import android.preference.PreferenceFragment;
import android.preference.PreferenceGroup;
import android.provider.Settings;
import android.text.InputType;
import android.view.MenuItem;
import android.widget.Toast;

import java.util.List;

@SuppressWarnings("deprecation") // Framework preferences keep the app free of external libraries.
public class SettingsActivity extends PreferenceActivity {
    private boolean dark;

    @Override
    protected void onCreate(Bundle state) {
        dark = Prefs.isDark(this);
        setTheme(dark ? R.style.SettingsThemeDark : R.style.SettingsTheme);
        super.onCreate(state);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);
    }

    /** On small screens every page is its own activity, so the ones below have to follow as well. */
    @Override
    protected void onResume() {
        super.onResume();
        if (dark != Prefs.isDark(this)) recreate();
    }

    @Override
    public void onBuildHeaders(List<Header> target) {
        loadHeadersFromResource(R.xml.headers, target);
    }

    @Override
    protected boolean isValidFragment(String name) {
        return Page.class.getName().equals(name);
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    public static class Page extends PreferenceFragment
            implements SharedPreferences.OnSharedPreferenceChangeListener, Preference.OnPreferenceChangeListener {
        private String page;

        @Override
        public void onCreate(Bundle state) {
            super.onCreate(state);
            page = getArguments() == null ? "setup" : getArguments().getString("page", "setup");
            switch (page) {
                case "web": addPreferencesFromResource(R.xml.page_web); break;
                case "reload": addPreferencesFromResource(R.xml.page_reload); break;
                case "display": addPreferencesFromResource(R.xml.page_display); break;
                case "motion": addPreferencesFromResource(R.xml.page_motion); break;
                case "kiosk": addPreferencesFromResource(R.xml.page_kiosk); break;
                case "ha": addPreferencesFromResource(R.xml.page_ha); break;
                case "update": addPreferencesFromResource(R.xml.page_update); updateClicks(); break;
                default: addPreferencesFromResource(R.xml.page_setup); setupClicks();
            }
            prepare(getPreferenceScreen());
        }

        @Override
        public void onResume() {
            super.onResume();
            getPreferenceManager().getSharedPreferences().registerOnSharedPreferenceChangeListener(this);
            if ("setup".equals(page)) refreshSetup();
            if ("update".equals(page)) refreshUpdate();
            if ("ha".equals(page)) haRefresh.run();
        }

        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable haRefresh = new Runnable() {
            @Override
            public void run() {
                Context c = getActivity();
                if (c == null) return;
                findPreference("ha_status").setSummary(!Prefs.flag(c, "ha_on") ? getString(R.string.ha_off)
                        : HaReporter.base(c).isEmpty() ? getString(R.string.ha_no_address)
                        : Prefs.text(c, "ha_token").isEmpty() ? getString(R.string.ha_no_token)
                        : HaReporter.status.isEmpty() ? getString(R.string.ha_not_connected)
                        : HaReporter.status + (HaCommands.status.isEmpty() ? "" : "\n" + HaCommands.status));
                handler.postDelayed(this, 1000);
            }
        };

        @Override
        public void onPause() {
            handler.removeCallbacks(haRefresh);
            getPreferenceManager().getSharedPreferences().unregisterOnSharedPreferenceChangeListener(this);
            super.onPause();
        }

        /** Remembers the hint from the XML and shows the current value in front of it. */
        private void prepare(PreferenceGroup group) {
            for (int i = 0; i < group.getPreferenceCount(); i++) {
                Preference item = group.getPreference(i);
                if (item instanceof PreferenceGroup) {
                    prepare((PreferenceGroup) item);
                } else if (item instanceof EditTextPreference || item instanceof ListPreference) {
                    // ListPreference formats its summary with the value, so read the hint only once.
                    CharSequence hint = item.getSummary();
                    item.getExtras().putString("hint", hint == null ? "" : hint.toString());
                    item.setOnPreferenceChangeListener(this);
                    showValue(item);
                }
            }
        }

        private void showValue(Preference item) {
            String value;
            if (item instanceof ListPreference) {
                CharSequence entry = ((ListPreference) item).getEntry();
                value = entry == null ? "" : entry.toString();
            } else {
                EditTextPreference edit = (EditTextPreference) item;
                value = edit.getText() == null ? "" : edit.getText();
                int type = edit.getEditText().getInputType();
                int variation = type & InputType.TYPE_MASK_VARIATION;
                boolean secret = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD
                        || variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
                if (secret && !value.isEmpty()) value = "••••";
                if (value.length() > 80) value = value.substring(0, 80) + "…";
            }
            String hint = item.getExtras().getString("hint", "");
            if (value.isEmpty()) item.setSummary(hint);
            else item.setSummary(hint.isEmpty() ? value : value + "\n" + hint);
        }

        @Override
        public boolean onPreferenceChange(Preference item, Object value) {
            String text = String.valueOf(value).trim();
            String key = item.getKey();
            if (("quiet_from".equals(key) || "quiet_to".equals(key)) && QuietHours.parse(text) < 0) {
                toast(getString(R.string.bad_time));
                return false;
            }
            if (("start_url".equals(key) || "update_url".equals(key) || "ha_url".equals(key)) && !text.isEmpty() && Prefs.host(Prefs.normalizeUrl(text)).isEmpty()) {
                toast(getString(R.string.bad_address));
                return false;
            }
            return true;
        }

        @Override
        public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
            Preference item = key == null ? null : findPreference(key);
            // Ignore values the app stores for itself.
            if (item == null) return;
            if ("update_url".equals(key)) {
                Updater.available = null;
                prefs.edit().remove("update_next").apply();
            } else if (key.startsWith("ha_")) {
                HaReporter.status = getString(R.string.ha_connecting);
                MotionService.sync(getActivity());
            } else if (!"update_auto".equals(key)) {
                MainActivity.settingsChanged = true;
            }
            if (item instanceof EditTextPreference || item instanceof ListPreference) showValue(item);
            Context c = getActivity();
            if (c == null) return;
            if ("theme".equals(key)) {
                getActivity().recreate();
            } else if ("home_app".equals(key)) {
                c.getPackageManager().setComponentEnabledSetting(
                        new ComponentName(c, "media.btgn.wandblick.HomeAlias"),
                        prefs.getBoolean(key, false) ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP);
            } else if ("web_mic".equals(key) && prefs.getBoolean(key, false)) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            } else if (("web_cam".equals(key) || "motion_on".equals(key)) && prefs.getBoolean(key, false)) {
                requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
            }
        }

        private void refreshSetup() {
            Context c = getActivity();
            boolean camera = c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            findPreference("setup_camera").setSummary(camera
                    ? getString(R.string.setup_camera_ok, MotionService.status.isEmpty()
                            ? getString(R.string.camera_inactive) : MotionService.status)
                            + (MotionService.offReport.isEmpty() ? "" : "\n" + MotionService.offReport)
                    : getString(R.string.setup_camera_missing));
            findPreference("setup_admin").setSummary(AdminReceiver.isActive(c)
                    ? getString(R.string.setup_admin_ok)
                    : getString(R.string.setup_admin_missing));
            findPreference("setup_overlay").setSummary(Settings.canDrawOverlays(c)
                    ? getString(R.string.setup_overlay_ok) : getString(R.string.setup_overlay_missing));
            findPreference("setup_battery").setSummary(ignoresBattery(c)
                    ? getString(R.string.setup_battery_ok) : getString(R.string.setup_battery_missing));
            findPreference("setup_about").setSummary(getString(R.string.about_text,
                    Updater.installedName(c), getString(R.string.developer)));
            String crash = Prefs.text(c, "crash_text");
            findPreference("setup_crash").setSummary(crash.isEmpty() ? getString(R.string.crash_none) : crash.split("\n")[0]);
        }

        private static boolean ignoresBattery(Context c) {
            return ((PowerManager) c.getSystemService(POWER_SERVICE)).isIgnoringBatteryOptimizations(c.getPackageName());
        }

        private void refreshUpdate() {
            Context c = getActivity();
            findPreference("update_check").setSummary(getString(R.string.update_installed, Updater.installedName(c)));
            findPreference("update_permission").setSummary(Updater.isSilent(c)
                    ? getString(R.string.update_silent)
                    : Updater.mayInstall(c) ? getString(R.string.update_allowed)
                    : getString(R.string.update_missing));
        }

        private void updateClicks() {
            findPreference("update_permission").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
                @Override
                public boolean onPreferenceClick(Preference item) {
                    open(Build.VERSION.SDK_INT >= 26
                            ? new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES",
                                    Uri.parse("package:" + getActivity().getPackageName()))
                            : new Intent(Settings.ACTION_SECURITY_SETTINGS));
                    return true;
                }
            });
            findPreference("update_check").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
                @Override
                public boolean onPreferenceClick(final Preference item) {
                    item.setSummary(getString(R.string.update_searching));
                    Updater.check(getActivity(), new Updater.Callback() {
                        @Override
                        public void onResult(UpdateInfo update, String error) {
                            if (!isResumed()) return;
                            refreshUpdate();
                            if (error != null) item.setSummary(getString(R.string.update_error, error));
                            else if (update == null) toast(getString(R.string.update_none));
                            else offerUpdate(update);
                        }
                    });
                    return true;
                }
            });
        }

        private void offerUpdate(final UpdateInfo update) {
            new AlertDialog.Builder(getActivity()).setTitle(getString(R.string.update_title, update.versionName))
                    .setMessage(update.notes.isEmpty() ? getString(R.string.update_question) : update.notes)
                    .setNegativeButton(R.string.update_later, null)
                    .setPositiveButton(R.string.update_install, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            toast(getString(R.string.update_loading));
                            Updater.install(getActivity(), update);
                        }
                    }).show();
        }

        private void setupClicks() {
            for (String key : new String[]{"setup_camera", "setup_admin", "setup_overlay", "setup_battery",
                    "setup_appinfo", "setup_crash", "setup_about"}) {
                findPreference(key).setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
                    @Override
                    public boolean onPreferenceClick(Preference item) {
                        onSetupClick(item.getKey());
                        return true;
                    }
                });
            }
        }

        private void onSetupClick(String key) {
            Context c = getActivity();
            Uri self = Uri.parse("package:" + c.getPackageName());
            switch (key) {
                case "setup_camera":
                    if (c.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.CAMERA}, 1);
                    }
                    break;
                case "setup_admin":
                    if (Updater.isSilent(c)) {
                        confirmOwnerRelease();
                    } else if (AdminReceiver.isActive(c)) {
                        AdminReceiver.manager(c).removeActiveAdmin(AdminReceiver.component(c));
                        getView().postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (isResumed()) refreshSetup();
                            }
                        }, 700);
                    } else {
                        open(new Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, AdminReceiver.component(c))
                                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION,
                                        getString(R.string.admin_explanation)));
                    }
                    break;
                case "setup_overlay":
                    open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, self));
                    break;
                case "setup_battery":
                    open(ignoresBattery(c) ? new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                            : new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self));
                    break;
                case "setup_about":
                    open(new Intent(Intent.ACTION_VIEW, Uri.parse(getString(R.string.project_url))));
                    break;
                case "setup_appinfo":
                    open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self));
                    break;
                default:
                    String crash = Prefs.text(c, "crash_text");
                    if (!crash.isEmpty()) {
                        new AlertDialog.Builder(c).setTitle(R.string.pref_setup_crash).setMessage(crash)
                                .setPositiveButton(R.string.close, null).show();
                    }
            }
        }

        /** Without this, a device owner could only be removed by a factory reset. */
        private void confirmOwnerRelease() {
            new AlertDialog.Builder(getActivity()).setTitle(R.string.owner_title)
                    .setMessage(R.string.owner_text)
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.owner_remove, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface dialog, int which) {
                            Context c = getActivity();
                            AdminReceiver.manager(c).clearDeviceOwnerApp(c.getPackageName());
                            refreshSetup();
                        }
                    }).show();
        }

        private void open(Intent intent) {
            try {
                startActivity(intent);
            } catch (ActivityNotFoundException e) {
                toast(getString(R.string.setting_missing));
            }
        }

        @Override
        public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
            if (results.length > 0 && results[0] != PackageManager.PERMISSION_GRANTED) {
                toast(getString(R.string.permission_missing));
            }
            MainActivity.settingsChanged = true;
        }

        private void toast(String text) {
            Toast.makeText(getActivity(), text, Toast.LENGTH_LONG).show();
        }
    }
}
