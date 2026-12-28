package media.btgn.wandblick;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.admin.DevicePolicyManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

@SuppressWarnings("deprecation")
public class MainActivity extends Activity {
    static final String EXTRA_MENU = "menu";
    private static final String TAG = "Wandblick";
    private static final int REQUEST_FILE = 10;
    private static final int REQUEST_PERMISSIONS = 11;
    private static final int TAPS_FOR_MENU = 5;
    private static final long TAP_WINDOW_MS = 3000;

    /** Set while the activity exists; main thread only. */
    static MainActivity instance;
    static volatile boolean settingsChanged;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private FrameLayout root;
    private WebView web;
    private TextView message;
    private TextView cover;
    private TextView motionValue;
    private TextView updateHint;
    private AlertDialog menu;
    private ValueCallback<Uri[]> fileCallback;
    private ConnectivityManager.NetworkCallback networkCallback;

    private boolean resumed;
    private boolean leaving;
    private boolean covered;
    private boolean swallowTouch;
    private boolean pageFailed;
    private boolean dark;
    private boolean themeRestart;
    private boolean networkLost;
    private boolean idleReloadDone;
    private boolean settingsShownOnce;
    private boolean permissionsAsked;
    private String defaultUserAgent;
    private String loadedStartUrl = "";
    private long lastActivity;
    private long lastReload;
    private int cornerTaps;
    private long firstCornerTap;
    private int backTaps;
    private long firstBackTap;

    // ---- Lifecycle -------------------------------------------------------

    @Override
    protected void onCreate(Bundle state) {
        dark = Prefs.isDark(this);
        setTheme(dark ? R.style.KioskThemeDark : R.style.KioskTheme);
        super.onCreate(state);
        instance = this;
        boolean restarted = state != null && state.getBoolean("theme_restart");
        if (restarted) {
            permissionsAsked = state.getBoolean("permissions_asked");
            settingsShownOnce = state.getBoolean("settings_shown");
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        buildViews();
        if (Prefs.flag(this, "clear_cache")) web.clearCache(true);
        applySettings();
        String page = restarted ? state.getString("page") : null;
        if (page == null) {
            loadStart();
        } else {
            loadedStartUrl = Prefs.startUrl(this);
            lastReload = SystemClock.elapsedRealtime();
            web.loadUrl(page);
        }
        watchNetwork();
        settingsChanged = false;
        if (!restarted && getIntent().getBooleanExtra(EXTRA_MENU, false)) postMenu();
    }

    /** A new theme only takes effect in a new activity; the page then learns about it as well. */
    private void restartForTheme() {
        themeRestart = true;
        recreate();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (!themeRestart) return;
        state.putBoolean("theme_restart", true);
        state.putBoolean("permissions_asked", permissionsAsked);
        state.putBoolean("settings_shown", settingsShownOnce);
        String page = web.getUrl();
        // After a change in the settings the start page may be a different one.
        if (!settingsChanged && !pageFailed && page != null && page.matches("(?i)https?://.*")) {
            state.putString("page", page);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent.getBooleanExtra(EXTRA_MENU, false)) postMenu();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        leaving = false;
        noteActivity();
        web.onResume();
        if (settingsChanged) {
            if (dark != Prefs.isDark(this)) {
                restartForTheme();
                return;
            }
            settingsChanged = false;
            applySettings();
            if (loadedStartUrl.equals(Prefs.startUrl(this))) web.reload();
            else loadStart();
        }
        if (Prefs.startUrl(this).isEmpty() && !settingsShownOnce) {
            settingsShownOnce = true;
            openSettings();
            return;
        }
        hideBars();
        showUpdateHint();
        MotionService.cameraPaused = false;
        MotionService.sync(this);
        // The dialog belongs to another app and would be blocked while pinned; onResume runs again after it.
        if (!askForPermissions()) updateLockTask();
        handler.removeCallbacks(tick);
        handler.post(tick);
    }

    private boolean has(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Motion detection is on by default but does nothing without the camera permission.
     * The notification, from Android 13 on, is one way to open the menu.
     */
    private boolean askForPermissions() {
        if (permissionsAsked) return false;
        permissionsAsked = true;
        List<String> missing = new ArrayList<>();
        if (Prefs.flag(this, "motion_on") && !has(android.Manifest.permission.CAMERA)) {
            missing.add(android.Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= 33 && MotionService.isNeeded(this)
                && !has(android.Manifest.permission.POST_NOTIFICATIONS) && !Prefs.flag(this, "notification_asked")) {
            missing.add(android.Manifest.permission.POST_NOTIFICATIONS);
            Prefs.raw(this).edit().putBoolean("notification_asked", true).apply();
        }
        if (missing.isEmpty()) return false;
        releaseLockTask();
        requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        if (code == REQUEST_PERMISSIONS && Prefs.flag(this, "motion_on") && !has(android.Manifest.permission.CAMERA)) {
            toast(getString(R.string.camera_denied));
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(tick);
        super.onPause();
    }

    /** Called when the user leaves for another screen, but not when the display goes off. */
    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        leaving = true;
    }

    @Override
    protected void onStop() {
        super.onStop();
        PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
        // Do not watch the camera while another app is in use.
        if (leaving && power.isInteractive()) {
            MotionService.cameraPaused = true;
            if (!HaReporter.enabled(this)) stopService(new Intent(this, MotionService.class));
        }
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        if (Prefs.flag(this, "reload_wake") && !leaving) web.reload();
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        handler.removeCallbacksAndMessages(null);
        if (menu != null) menu.dismiss();
        if (networkCallback != null) {
            ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(networkCallback);
        }
        if (web != null) {
            root.removeView(web);
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) hideBars();
    }

    // ---- Views and settings ----------------------------------------------

    private void buildViews() {
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        web = new WebView(this);
        root.addView(web, fill());

        message = label(18, Gravity.CENTER);
        message.setTextColor(dark ? Color.WHITE : 0xFF111827);
        message.setBackgroundColor(dark ? 0xFF111827 : 0xFFF3F4F6);
        int pad = dp(32);
        message.setPadding(pad, pad, pad, pad);
        message.setVisibility(View.GONE);
        root.addView(message, fill());

        motionValue = label(14, Gravity.START);
        motionValue.setBackgroundColor(0xCC000000);
        motionValue.setPadding(dp(8), dp(4), dp(8), dp(4));
        motionValue.setVisibility(View.GONE);
        root.addView(motionValue, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));

        updateHint = label(16, Gravity.CENTER);
        updateHint.setBackgroundColor(0xFF0F766E);
        updateHint.setPadding(dp(16), dp(12), dp(16), dp(12));
        updateHint.setVisibility(View.GONE);
        updateHint.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                requestMenu();
            }
        });
        root.addView(updateHint, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        cover = label(96, Gravity.CENTER);
        cover.setTextColor(0xFF6B7280);
        cover.setBackgroundColor(Color.BLACK);
        cover.setVisibility(View.GONE);
        root.addView(cover, fill());
        setContentView(root);

        // Full screen windows ignore adjustResize, so make room for the keyboard here.
        root.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
            @Override
            public void onGlobalLayout() {
                Rect visible = new Rect();
                root.getWindowVisibleDisplayFrame(visible);
                int[] position = new int[2];
                root.getLocationOnScreen(position);
                int hidden = position[1] + root.getHeight() - visible.bottom;
                int padding = hidden > root.getHeight() / 5 ? hidden : 0;
                if (root.getPaddingBottom() != padding) root.setPadding(0, 0, 0, padding);
            }
        });
        root.setOnSystemUiVisibilityChangeListener(new View.OnSystemUiVisibilityChangeListener() {
            @Override
            public void onSystemUiVisibilityChange(int visibility) {
                if ((visibility & View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) == 0) handler.postDelayed(barHider, 2000);
            }
        });
        web.setWebViewClient(new PageClient());
        web.setWebChromeClient(new ChromeClient());
        defaultUserAgent = web.getSettings().getUserAgentString();
    }

    private final Runnable barHider = new Runnable() {
        @Override
        public void run() {
            hideBars();
        }
    };

    private static FrameLayout.LayoutParams fill() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private TextView label(int size, int gravity) {
        TextView view = new TextView(this);
        view.setTextColor(Color.WHITE);
        view.setTextSize(size);
        view.setGravity(gravity);
        return view;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void applySettings() {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setMediaPlaybackRequiresUserGesture(!Prefs.flag(this, "autoplay"));
        s.setSupportZoom(Prefs.flag(this, "pinch_zoom"));
        s.setBuiltInZoomControls(Prefs.flag(this, "pinch_zoom"));
        s.setDisplayZoomControls(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        int zoom = Prefs.number(this, "text_zoom", 0, 500);
        s.setTextZoom(zoom < 25 ? 100 : zoom);
        web.setInitialScale(Prefs.number(this, "page_scale", 0, 500));
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);

        String agent = Prefs.text(this, "user_agent");
        if (agent.isEmpty() && Prefs.flag(this, "desktop_mode")) {
            agent = defaultUserAgent.replaceFirst("\\([^)]*\\)", "(X11; Linux x86_64)")
                    .replace("Version/4.0 ", "").replace(" Mobile ", " ");
        }
        s.setUserAgentString(agent.isEmpty() ? null : agent);

        switch (Prefs.text(this, "orientation")) {
            case "land": setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); break;
            case "port": setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT); break;
            default: setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
        if (!Prefs.flag(this, "motion_debug") || !MotionService.motionEnabled(this)) {
            motionValue.setVisibility(View.GONE);
        }
        applyBrightness();
        hideBars();
    }

    void applyBrightness() {
        WindowManager.LayoutParams attrs = getWindow().getAttributes();
        int percent = Prefs.number(this, "brightness", 0, 100);
        if (covered) attrs.screenBrightness = 0f;
        else if (percent == 0) attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
        else attrs.screenBrightness = percent / 100f;
        getWindow().setAttributes(attrs);
    }

    private void hideBars() {
        boolean hide = covered || Prefs.flag(this, "fullscreen");
        root.setSystemUiVisibility(hide
                ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                : View.SYSTEM_UI_FLAG_VISIBLE);
    }

    private void updateLockTask() {
        try {
            if (Prefs.flag(this, "lock_task")) {
                DevicePolicyManager manager = AdminReceiver.manager(this);
                if (manager.isDeviceOwnerApp(getPackageName())) {
                    manager.setLockTaskPackages(AdminReceiver.component(this), new String[]{getPackageName()});
                }
                startLockTask();
            } else {
                releaseLockTask();
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "Lock task failed", e);
        }
    }

    private void releaseLockTask() {
        try {
            stopLockTask();
        } catch (RuntimeException ignored) {
            // Was not locked.
        }
    }

    // ---- Timers and display ----------------------------------------------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            long now = SystemClock.elapsedRealtime();
            long idle = now - lastActivity;
            boolean dialogOpen = menu != null && menu.isShowing();
            // The system may switch at sunset; wait until nobody is disturbed by it.
            if (!covered && !dialogOpen && dark != Prefs.isDark(MainActivity.this)) {
                restartForTheme();
                return;
            }

            int offAfter = Prefs.number(MainActivity.this, "off_seconds", 0, 86400);
            if (Prefs.isQuiet(MainActivity.this)) offAfter = offAfter == 0 ? 30 : Math.min(offAfter, 30);
            if (!covered && !dialogOpen && offAfter > 0 && idle >= offAfter * 1000L) screenOff();

            int home = Prefs.number(MainActivity.this, "reload_idle", 0, 86400);
            if (home > 0 && !idleReloadDone && idle >= home * 1000L) {
                idleReloadDone = true;
                loadStart();
            }
            int interval = Prefs.number(MainActivity.this, "reload_interval", 0, 10080);
            if (interval > 0 && now - lastReload >= interval * 60000L) {
                lastReload = now;
                web.reload();
            }
            if (Updater.checkDue(MainActivity.this)) checkForUpdate();
            if (covered && "clock".equals(Prefs.text(MainActivity.this, "off_mode"))) updateClock();
            handler.postDelayed(this, 1000);
        }
    };

    private void checkForUpdate() {
        Updater.check(this, new Updater.Callback() {
            @Override
            public void onResult(UpdateInfo update, String error) {
                if (instance != MainActivity.this) return;
                if (update != null && Updater.isSilent(MainActivity.this)) Updater.install(MainActivity.this, update);
                else showUpdateHint();
            }
        });
    }

    private void showUpdateHint() {
        UpdateInfo update = Updater.available;
        updateHint.setVisibility(update == null ? View.GONE : View.VISIBLE);
        if (update != null) updateHint.setText(getString(R.string.update_hint, update.versionName));
    }

    private void installUpdate() {
        if (!Updater.mayInstall(this)) {
            toast(getString(R.string.update_allow_first));
            openSettings();
            return;
        }
        // Android's confirmation belongs to another app and would be blocked while pinned.
        releaseLockTask();
        toast(getString(R.string.update_loading));
        Updater.install(this, Updater.available);
    }

    private void noteActivity() {
        lastActivity = SystemClock.elapsedRealtime();
        idleReloadDone = false;
    }

    /** Called by the service, also right after it switched the display on. */
    void onMotion() {
        noteActivity();
        if (covered) uncover();
    }

    boolean isCovered() {
        return covered;
    }

    void showMotionValue(float score, float threshold, boolean motion) {
        motionValue.setVisibility(View.VISIBLE);
        motionValue.setTextColor(motion ? 0xFFFBBF24 : Color.WHITE);
        motionValue.setText(getString(R.string.motion_value, score, threshold));
    }

    /** @param address full address, path on the server of the start page, or empty for the start page */
    void openPage(String address) {
        noteActivity();
        if (address.isEmpty()) {
            loadStart();
            return;
        }
        String url = address.startsWith("/") ? HaClient.base(Prefs.startUrl(this)) + address : Prefs.normalizeUrl(address);
        if (!url.matches("(?i)https?://.*") || !Prefs.hostAllowed(this, url)) {
            toast(getString(R.string.page_blocked));
            return;
        }
        handler.removeCallbacks(retry);
        web.loadUrl(url);
    }

    void screenOff() {
        if ("off".equals(Prefs.text(this, "off_mode")) && AdminReceiver.isActive(this)) {
            // Restart the timer so that switching on does not immediately switch off again.
            noteActivity();
            try {
                AdminReceiver.manager(this).lockNow();
                return;
            } catch (RuntimeException e) {
                Log.w(TAG, "lockNow failed", e);
            }
        }
        covered = true;
        cover.setText("");
        cover.setPadding(0, 0, 0, 0);
        cover.setVisibility(View.VISIBLE);
        applyBrightness();
        hideBars();
    }

    private void uncover() {
        covered = false;
        cover.setVisibility(View.GONE);
        applyBrightness();
        hideBars();
        if (Prefs.flag(this, "reload_wake")) web.reload();
    }

    private void updateClock() {
        String time = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        if (time.contentEquals(cover.getText())) return;
        cover.setText(time);
        // Move the clock every minute to protect the panel.
        int x = random.nextInt(Math.max(1, root.getWidth() / 3));
        int y = random.nextInt(Math.max(1, root.getHeight() / 3));
        boolean left = random.nextBoolean(), top = random.nextBoolean();
        cover.setPadding(left ? x : 0, top ? y : 0, left ? 0 : x, top ? 0 : y);
    }

    // ---- Input -----------------------------------------------------------

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        noteActivity();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            swallowTouch = covered;
            if (covered) uncover();
            else countCornerTap(event);
        }
        // The touch that wakes the display must not press anything on the page.
        return swallowTouch || super.dispatchTouchEvent(event);
    }

    private void countCornerTap(MotionEvent event) {
        String corner = Prefs.text(this, "menu_corner");
        int size = dp(96);
        boolean top = event.getY() < size, bottom = event.getY() > root.getHeight() - size;
        boolean left = event.getX() < size, right = event.getX() > root.getWidth() - size;
        boolean hit = "tl".equals(corner) && top && left || "tr".equals(corner) && top && right
                || "bl".equals(corner) && bottom && left || "br".equals(corner) && bottom && right;
        long now = SystemClock.elapsedRealtime();
        if (!hit) {
            cornerTaps = 0;
            return;
        }
        if (cornerTaps == 0 || now - firstCornerTap > TAP_WINDOW_MS) {
            cornerTaps = 0;
            firstCornerTap = now;
        }
        if (++cornerTaps >= TAPS_FOR_MENU) {
            cornerTaps = 0;
            requestMenu();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        noteActivity();
        int code = event.getKeyCode();
        boolean volume = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE;
        if (volume && Prefs.flag(this, "block_volume")) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (covered) {
            uncover();
            return;
        }
        // Second way into the menu in case the corner is not reachable.
        long now = SystemClock.elapsedRealtime();
        if (backTaps == 0 || now - firstBackTap > TAP_WINDOW_MS) {
            backTaps = 0;
            firstBackTap = now;
        }
        if (++backTaps >= TAPS_FOR_MENU) {
            backTaps = 0;
            requestMenu();
        } else if (!Prefs.flag(this, "block_back") && web.canGoBack()) {
            web.goBack();
        }
    }

    // ---- Menu ------------------------------------------------------------

    private void postMenu() {
        handler.post(new Runnable() {
            @Override
            public void run() {
                requestMenu();
            }
        });
    }

    private void requestMenu() {
        if (isFinishing() || menu != null && menu.isShowing()) return;
        if (covered) uncover();
        final String pin = Prefs.text(this, "pin");
        if (pin.isEmpty()) {
            showMenu();
            return;
        }
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        box.addView(input);
        menu = new AlertDialog.Builder(this).setTitle(R.string.pin_title).setView(box)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        menu = null;
                        if (pin.equals(input.getText().toString().trim())) showMenu();
                        else toast(getString(R.string.pin_wrong));
                    }
                }).create();
        menu.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        menu.show();
        closeMenuLater(menu);
    }

    private void showMenu() {
        final boolean update = Updater.available != null;
        List<String> items = new ArrayList<>();
        if (update) items.add(getString(R.string.menu_update, Updater.available.versionName));
        Collections.addAll(items, getString(R.string.menu_start), getString(R.string.menu_reload),
                getString(R.string.menu_display_off), getString(R.string.menu_settings),
                getString(R.string.menu_clear_cache), getString(R.string.menu_android), getString(R.string.menu_exit));
        menu = new AlertDialog.Builder(this).setTitle("Wandblick")
                .setItems(items.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        menu = null;
                        if (!update) onMenuItem(which);
                        else if (which > 0) onMenuItem(which - 1);
                        else if (Updater.available != null) installUpdate();
                    }
                })
                .setNegativeButton(R.string.close, null).show();
        closeMenuLater(menu);
    }

    /** An open menu stops the display timer, so do not leave it open forever. */
    private void closeMenuLater(final AlertDialog dialog) {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (dialog.isShowing()) dialog.dismiss();
            }
        }, 60000);
    }

    private void onMenuItem(int which) {
        switch (which) {
            case 0: loadStart(); break;
            case 1: web.reload(); break;
            case 2: screenOff(); break;
            case 3: openSettings(); break;
            case 4:
                web.clearCache(true);
                web.reload();
                toast(getString(R.string.cache_cleared));
                break;
            case 5:
                releaseLockTask();
                leaving = true;
                startActivity(new Intent(Settings.ACTION_SETTINGS));
                break;
            default:
                releaseLockTask();
                stopService(new Intent(this, MotionService.class));
                finishAndRemoveTask();
        }
    }

    private void openSettings() {
        leaving = true;
        // Permission pages belong to other apps and would be blocked while pinned.
        releaseLockTask();
        startActivity(new Intent(this, SettingsActivity.class));
    }

    private void toast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    // ---- Page loading ----------------------------------------------------

    private void loadStart() {
        loadedStartUrl = Prefs.startUrl(this);
        lastReload = SystemClock.elapsedRealtime();
        handler.removeCallbacks(retry);
        if (loadedStartUrl.isEmpty()) {
            showMessage(getString(R.string.no_start_address));
            return;
        }
        web.loadUrl(loadedStartUrl);
    }

    private void showMessage(String text) {
        message.setText(text);
        message.setVisibility(View.VISIBLE);
    }

    private final Runnable retry = new Runnable() {
        @Override
        public void run() {
            loadStart();
        }
    };

    private void onPageError(String reason) {
        pageFailed = true;
        int seconds = Prefs.number(this, "retry_seconds", 3, 3600);
        showMessage(getString(R.string.page_error, reason, seconds));
        handler.removeCallbacks(retry);
        handler.postDelayed(retry, seconds * 1000L);
    }

    private void watchNetwork() {
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onLost(Network network) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        networkLost = true;
                    }
                });
            }

            @Override
            public void onAvailable(Network network) {
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!networkLost) return;
                        networkLost = false;
                        if (web == null || !Prefs.flag(MainActivity.this, "reload_network")) return;
                        if (pageFailed) loadStart();
                        else web.reload();
                    }
                });
            }
        };
        // Without the INTERNET capability a local-only WLAN counts as a network, too.
        NetworkRequest request = new NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build();
        ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).registerNetworkCallback(request, networkCallback);
    }

    private class PageClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return block(url);
        }

        // API 24, called instead of the variant above
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return request.isForMainFrame() && block(request.getUrl().toString());
        }

        private boolean block(String url) {
            if (!url.matches("(?i)(https?|about|blob|data|javascript):.*")) return true;
            if (!url.matches("(?i)https?:.*") || Prefs.hostAllowed(MainActivity.this, url)) return false;
            toast(getString(R.string.page_blocked));
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap icon) {
            pageFailed = false;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (pageFailed) return;
            message.setVisibility(View.GONE);
            handler.removeCallbacks(retry);
            String css = Prefs.text(MainActivity.this, "inject_css");
            if (!css.isEmpty()) {
                view.evaluateJavascript("(function(){var s=document.createElement('style');s.textContent="
                        + JSONObject.quote(css) + ";document.head.appendChild(s);})();", null);
            }
            String js = Prefs.text(MainActivity.this, "inject_js");
            if (!js.isEmpty()) view.evaluateJavascript(js, null);
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (request.isForMainFrame()) onPageError(String.valueOf(error.getDescription()));
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
            // Typical while a server or proxy restarts
            if (request.isForMainFrame() && response.getStatusCode() >= 500) {
                onPageError("Serverfehler " + response.getStatusCode());
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler ssl, SslError error) {
            boolean own = Prefs.host(error.getUrl()).equals(Prefs.startHost(MainActivity.this));
            if (own && Prefs.flag(MainActivity.this, "ignore_ssl")) {
                ssl.proceed();
                return;
            }
            ssl.cancel();
            if (own) onPageError(getString(R.string.bad_certificate));
        }

        @Override
        public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler auth, String host, String realm) {
            String user = Prefs.text(MainActivity.this, "auth_user");
            boolean own = host != null
                    && host.toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", "").equals(Prefs.startHost(MainActivity.this));
            if (own && !user.isEmpty() && auth.useHttpAuthUsernamePassword()) {
                auth.proceed(user, Prefs.text(MainActivity.this, "auth_pass"));
            } else {
                auth.cancel();
            }
        }

        // API 26: the page's process crashed or was killed for memory; rebuild instead of crashing.
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            Log.w(TAG, "Renderer gone, rebuilding");
            root.removeView(view);
            view.destroy();
            if (view == web) {
                web = new WebView(MainActivity.this);
                root.addView(web, 0, fill());
                web.setWebViewClient(new PageClient());
                web.setWebChromeClient(new ChromeClient());
                applySettings();
                loadStart();
            }
            return true;
        }
    }

    private class ChromeClient extends WebChromeClient {
        private View customView;
        private CustomViewCallback customCallback;

        @Override
        public void onPermissionRequest(final PermissionRequest request) {
            List<String> granted = new ArrayList<>();
            boolean own = Prefs.host(request.getOrigin().toString()).equals(Prefs.startHost(MainActivity.this));
            for (String resource : request.getResources()) {
                if (own && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource) && Prefs.flag(MainActivity.this, "web_mic")
                        && has(android.Manifest.permission.RECORD_AUDIO)) granted.add(resource);
                if (own && PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource) && Prefs.flag(MainActivity.this, "web_cam")
                        && has(android.Manifest.permission.CAMERA)) granted.add(resource);
            }
            if (granted.isEmpty()) request.deny();
            else request.grant(granted.toArray(new String[0]));
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            try {
                startActivityForResult(params.createIntent(), REQUEST_FILE);
                return true;
            } catch (ActivityNotFoundException e) {
                fileCallback = null;
                return false;
            }
        }

        // Full screen videos
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customCallback = callback;
            root.addView(view, root.indexOfChild(message), fill());
        }

        @Override
        public void onHideCustomView() {
            if (customView == null) return;
            root.removeView(customView);
            customView = null;
            customCallback.onCustomViewHidden();
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        if (request == REQUEST_FILE && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCallback = null;
        }
    }
}
