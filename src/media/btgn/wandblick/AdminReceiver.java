package media.btgn.wandblick;

import android.app.admin.DeviceAdminReceiver;
import android.app.admin.DevicePolicyManager;
import android.content.ComponentName;
import android.content.Context;

/** Device admin with a single policy: locking (= switching off) the display. */
public class AdminReceiver extends DeviceAdminReceiver {
    static ComponentName component(Context c) {
        return new ComponentName(c, AdminReceiver.class);
    }

    static DevicePolicyManager manager(Context c) {
        return (DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    static boolean isActive(Context c) {
        return manager(c).isAdminActive(component(c));
    }
}
