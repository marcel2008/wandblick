package media.btgn.wandblick;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.List;
import java.util.Locale;

/**
 * Foreground service that keeps watching the camera while the display is off
 * and ends the quiet hours on time.
 */
@SuppressWarnings("deprecation") // Camera1 needs no preview surface and works on every Android version.
public class MotionService extends Service {
    private static final String TAG = "Wandblick";
    private static final String CHANNEL = "kiosk";
    private static final long SCREEN_CHANGE_GRACE_MS = 3000;
    private static final long CAMERA_RETRY_MS = 10000;
    private static final long CAMERA_STALL_MS = 15000;

    private static final long MOTION_HOLD_MS = 30000;

    static volatile String status = "Kamera nicht aktiv";
    /** Set while another app is in use; the service itself may still be needed for Home Assistant. */
    static volatile boolean cameraPaused;
    /** What the camera did while the display was last off; shown in the settings. */
    static volatile String offReport = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final MotionDetector detector = new MotionDetector();
    private HandlerThread cameraThread;
    private Handler cameraHandler;
    private PowerManager power;
    private PowerManager.WakeLock cpuLock;
    private boolean wasQuiet;
    private boolean cameraForeground;
    private HaReporter reporter;
    private HaCommands commands;
    private long motionUntil;

    // Camera thread only
    private Camera camera;
    private SurfaceTexture texture;
    private volatile String openFacing;
    private volatile long lastFrame;

    private volatile boolean screenOff;
    private volatile int offFrames;
    private volatile float offMaxScore;
    private volatile boolean offMotion;

    private volatile boolean cameraWanted;
    private volatile String facing = "front";
    private volatile long frameInterval = 250;
    private volatile boolean debug;
    private volatile long ignoreUntil;

    static boolean isNeeded(Context c) {
        return motionEnabled(c) || Prefs.flag(c, "quiet_on") || HaReporter.enabled(c);
    }

    static boolean motionEnabled(Context c) {
        return Prefs.flag(c, "motion_on")
                && c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    static void sync(Context c) {
        Intent intent = new Intent(c, MotionService.class);
        if (!isNeeded(c)) {
            c.stopService(intent);
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Context.class.getMethod("startForegroundService", Intent.class).invoke(c, intent);
            } else {
                c.startService(intent);
            }
        } catch (Exception e) {
            Log.w(TAG, "Service start failed", e);
        }
    }

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            // The display itself lights the room, so ignore the change it causes.
            ignoreUntil = SystemClock.elapsedRealtime() + SCREEN_CHANGE_GRACE_MS;
            detector.reset();
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                offFrames = 0;
                offMaxScore = 0;
                offMotion = false;
                screenOff = true;
            } else if (screenOff) {
                screenOff = false;
                offReport = String.format(Locale.GERMANY,
                        "Bei ausgeschaltetem Display: %d Bilder geprüft, höchster Wert %.1f %% (Auslöser ab %.1f %%), %s",
                        offFrames, offMaxScore, detector.getThreshold(),
                        offMotion ? "Bewegung erkannt" : "keine Bewegung erkannt");
            }
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            boolean quiet = Prefs.isQuiet(MotionService.this);
            if (wasQuiet && !quiet && Prefs.flag(MotionService.this, "quiet_wake")) wake();
            wasQuiet = quiet;
            if (!cameraForeground && motionEnabled(MotionService.this) && power.isInteractive()) enterForeground();
            updateCamera(quiet);
            cameraHandler.post(stallCheck);
            report();
            commands.sync();
            main.postDelayed(this, 5000);
        }
    };

    private void report() {
        MainActivity activity = MainActivity.instance;
        boolean display = power.isInteractive() && (activity == null || !activity.isCovered());
        reporter.report(cameraWanted ? SystemClock.elapsedRealtime() < motionUntil : null, display);
    }

    /** Some devices stop delivering frames when the display goes off, without reporting an error. */
    private final Runnable stallCheck = new Runnable() {
        @Override
        public void run() {
            if (camera == null || SystemClock.elapsedRealtime() - lastFrame < CAMERA_STALL_MS) return;
            Log.w(TAG, "Camera delivers no frames, reopening");
            closeCamera();
            cameraSync.run();
        }
    };

    private final Runnable cameraSync = new Runnable() {
        @Override
        public void run() {
            cameraHandler.removeCallbacks(this);
            if (camera != null && (!cameraWanted || !facing.equals(openFacing))) closeCamera();
            if (camera == null && cameraWanted && !openCamera()) {
                cameraHandler.postDelayed(this, CAMERA_RETRY_MS);
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        power = (PowerManager) getSystemService(POWER_SERVICE);
        cpuLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wandblick:motion");
        cpuLock.acquire();
        reporter = new HaReporter(this);
        commands = new HaCommands(this);
        cameraThread = new HandlerThread("camera");
        cameraThread.start();
        cameraHandler = new Handler(cameraThread.getLooper());
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, filter);
        wasQuiet = Prefs.isQuiet(this);
        enterForeground();
    }

    /**
     * From Android 14 on, the camera type is only allowed with the camera permission and while the app is visible,
     * e.g. not when Android restarts the service in the background. The tick then tries again later.
     */
    private void enterForeground() {
        Notification notification = buildNotification();
        cameraForeground = false;
        try {
            if (Build.VERSION.SDK_INT < 34) {
                startForeground(1, notification);
                cameraForeground = true;
                return;
            }
            if (motionEnabled(this)) {
                try {
                    startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA);
                    cameraForeground = true;
                    return;
                } catch (SecurityException e) {
                    Log.w(TAG, "Camera service not allowed yet", e);
                }
            }
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } catch (RuntimeException e) {
            Log.w(TAG, "Foreground service not allowed", e);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        enterForeground();
        detector.setLevel(Prefs.number(this, "motion_level", 1, 5));
        facing = Prefs.text(this, "motion_camera");
        frameInterval = 1000 / Prefs.number(this, "motion_fps", 1, 10);
        debug = Prefs.flag(this, "motion_debug");
        reporter.refresh();
        main.removeCallbacks(tick);
        tick.run();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(screenReceiver);
        cameraWanted = false;
        cameraHandler.removeCallbacksAndMessages(null);
        cameraHandler.post(new Runnable() {
            @Override
            public void run() {
                closeCamera();
            }
        });
        cameraThread.quitSafely();
        reporter.stop();
        commands.stop();
        if (cpuLock.isHeld()) cpuLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void updateCamera(boolean quiet) {
        boolean wanted = motionEnabled(this) && !quiet && !cameraPaused;
        if (wanted == cameraWanted && facing.equals(openFacing)) return;
        cameraWanted = wanted;
        cameraHandler.post(cameraSync);
    }

    private boolean openCamera() {
        try {
            int id = findCamera(facing);
            if (id < 0) {
                status = "Keine Kamera gefunden";
                return false;
            }
            camera = Camera.open(id);
            Camera.Parameters params = camera.getParameters();
            Camera.Size best = null;
            for (Camera.Size size : params.getSupportedPreviewSizes()) {
                if (size.width < 160 || size.height < 120) continue;
                if (best == null || size.width * size.height < best.width * best.height) best = size;
            }
            if (best != null) params.setPreviewSize(best.width, best.height);
            params.setPreviewFormat(ImageFormat.NV21);
            int[] range = slowestRange(params.getSupportedPreviewFpsRange());
            if (range != null) params.setPreviewFpsRange(range[0], range[1]);
            camera.setParameters(params);

            final Camera.Size size = camera.getParameters().getPreviewSize();
            int bytes = size.width * size.height * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            texture = new SurfaceTexture(10);
            camera.setPreviewTexture(texture);
            camera.addCallbackBuffer(new byte[bytes]);
            camera.addCallbackBuffer(new byte[bytes]);
            camera.setPreviewCallbackWithBuffer(new Camera.PreviewCallback() {
                @Override
                public void onPreviewFrame(byte[] data, Camera source) {
                    if (data == null) return;
                    handleFrame(data, size.width, size.height);
                    source.addCallbackBuffer(data);
                }
            });
            camera.setErrorCallback(new Camera.ErrorCallback() {
                @Override
                public void onError(int error, Camera source) {
                    Log.w(TAG, "Camera error " + error);
                    closeCamera();
                    status = "Kamera wurde unterbrochen, neuer Versuch folgt";
                    cameraHandler.postDelayed(cameraSync, CAMERA_RETRY_MS);
                }
            });
            detector.reset();
            lastFrame = SystemClock.elapsedRealtime();
            camera.startPreview();
            openFacing = facing;
            status = "Kamera aktiv (" + size.width + " × " + size.height + ")";
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Camera not available", e);
            closeCamera();
            status = "Kamera nicht verfügbar: " + e.getMessage();
            return false;
        }
    }

    private void closeCamera() {
        if (camera != null) {
            try {
                camera.setPreviewCallbackWithBuffer(null);
                camera.stopPreview();
            } catch (RuntimeException ignored) {
                // Already dead.
            }
            camera.release();
            camera = null;
        }
        if (texture != null) {
            texture.release();
            texture = null;
        }
        openFacing = null;
        status = "Kamera nicht aktiv";
    }

    private static int findCamera(String facing) {
        int wanted = "back".equals(facing) ? Camera.CameraInfo.CAMERA_FACING_BACK : Camera.CameraInfo.CAMERA_FACING_FRONT;
        int count = Camera.getNumberOfCameras();
        Camera.CameraInfo info = new Camera.CameraInfo();
        for (int i = 0; i < count; i++) {
            Camera.getCameraInfo(i, info);
            if (info.facing == wanted) return i;
        }
        return count > 0 ? 0 : -1;
    }

    private static int[] slowestRange(List<int[]> ranges) {
        int[] best = null;
        if (ranges == null) return null;
        for (int[] range : ranges) {
            if (best == null || range[1] < best[1] || (range[1] == best[1] && range[0] < best[0])) best = range;
        }
        return best;
    }

    private void handleFrame(byte[] data, int width, int height) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastFrame < frameInterval) return;
        lastFrame = now;
        final boolean motion = detector.process(data, width, height) && now >= ignoreUntil;
        final float score = detector.getScore();
        if (screenOff && now >= ignoreUntil) {
            offFrames++;
            offMaxScore = Math.max(offMaxScore, score);
            offMotion |= motion;
        }
        if (!motion && !debug) return;
        final float threshold = detector.getThreshold();
        main.post(new Runnable() {
            @Override
            public void run() {
                MainActivity activity = MainActivity.instance;
                if (activity != null && debug) activity.showMotionValue(score, threshold, motion);
                if (!motion || Prefs.isQuiet(MotionService.this)) return;
                motionUntil = SystemClock.elapsedRealtime() + MOTION_HOLD_MS;
                report();
                if (!power.isInteractive()) wake();
                else if (activity != null) activity.onMotion();
            }
        });
    }

    @SuppressWarnings("WakelockTimeout")
    void wake() {
        PowerManager.WakeLock screenLock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK
                | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "wandblick:wake");
        screenLock.acquire(3000);
        MainActivity activity = MainActivity.instance;
        if (activity != null) {
            activity.onMotion();
            return;
        }
        try {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (RuntimeException e) {
            Log.w(TAG, "Activity start failed", e);
        }
    }

    void switchOff() {
        if (!power.isInteractive()) return;
        MainActivity activity = MainActivity.instance;
        if (activity != null) activity.screenOff();
        else if (AdminReceiver.isActive(this)) AdminReceiver.manager(this).lockNow();
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class).putExtra(MainActivity.EXTRA_MENU, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = new Notification.Builder(this);
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                NotificationManager.class.getMethod("createNotificationChannel", NotificationChannel.class)
                        .invoke(manager, new NotificationChannel(CHANNEL, "Kiosk-Betrieb", 2));
                Notification.Builder.class.getMethod("setChannelId", String.class).invoke(builder, CHANNEL);
            } catch (Exception e) {
                Log.w(TAG, "Notification channel failed", e);
            }
        }
        return builder.setSmallIcon(R.drawable.ic_note)
                .setContentTitle("Wandblick läuft")
                .setContentText("Antippen für das Menü")
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }
}
