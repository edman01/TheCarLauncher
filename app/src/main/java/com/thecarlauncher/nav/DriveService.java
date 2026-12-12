package com.thecarlauncher.nav;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import com.thecarlauncher.LauncherActivity;
import com.thecarlauncher.R;
import com.thecarlauncher.util.Lang;

/** Keep one GPS stream through Maps / ZLink while FI is HOME and the display is on. */
public final class DriveService extends Service {
    private static final String CHANNEL = "drive_gps";
    private static boolean active;
    private boolean listening;

    private final BroadcastReceiver sleep = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { stopSelf(); }
    };

    private static boolean needed(Context c) {
        if (!LocationTracker.get(c).fine() || LauncherActivity.setupOnly(c)) return false;
        PowerManager power = (PowerManager) c.getSystemService(POWER_SERVICE);
        if (power == null || !power.isInteractive()) return false;
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo result = c.getPackageManager().resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return result != null && result.activityInfo != null
                && c.getPackageName().equals(result.activityInfo.packageName);
    }

    /** Called only while the launcher is visible. No background location permission. */
    public static void sync(LauncherActivity a) {
        Intent service = new Intent(a, DriveService.class);
        try {
            if (!needed(a)) {
                if (active) a.stopService(service);
            } else if (!active) {
                if (Build.VERSION.SDK_INT >= 26) a.startForegroundService(service);
                else a.startService(service);
            }
        } catch (RuntimeException unavailable) {
            // Foreground-only tracking still works on restricted firmware.
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        try {
            if (!needed(this)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                nm.createNotificationChannel(new NotificationChannel(CHANNEL, "GPS", NotificationManager.IMPORTANCE_LOW));
                b = new Notification.Builder(this, CHANNEL);
            } else {
                b = new Notification.Builder(this);
            }
            startForeground(23, b.setSmallIcon(R.drawable.ic_gps).setOngoing(true)
                    .setContentTitle(getString(R.string.app_name))
                    .setContentText(Lang.text(this, "GPS je aktivan", "GPS active while the screen is on"))
                    .setShowWhen(false).build());
            if (!listening) {
                IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
                f.addAction(Intent.ACTION_SHUTDOWN);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(sleep, f, Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(sleep, f);
                listening = true;
            }
            active = true;
            LocationTracker.get(this).setDriving(true);
        } catch (RuntimeException unavailable) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        active = false;
        if (listening) unregisterReceiver(sleep);
        LocationTracker.get(this).setDriving(false);
        stopForeground(true);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
