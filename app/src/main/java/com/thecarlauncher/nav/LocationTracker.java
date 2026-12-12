package com.thecarlauncher.nav;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.thecarlauncher.util.Prefs;

import java.util.concurrent.CopyOnWriteArrayList;

/** Single GPS subscription shared by the status bar, dashboard and navigation screen. */
public final class LocationTracker implements LocationListener {
    public interface Listener { void onLocationUpdate(LocationTracker t); }

    private static final long RETRY_MS = 15000;
    private static final String[] HEADINGS = {"N", "NE", "E", "SE", "S", "SW", "W", "NW"};
    private static LocationTracker sInstance;

    private final Context app;
    private final LocationManager lm;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private Object gnssCallback;
    private boolean running;

    private Location last;
    private long lastGpsElapsed, subscribedAt;
    private boolean fix, visible, driving;
    private float speedMps = Float.NaN, bearing;
    private int satsUsed, satsVisible;

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            long now = SystemClock.elapsedRealtime();
            expire(now);
            if (!fix && now - Math.max(subscribedAt, lastGpsElapsed) >= RETRY_MS) subscribe();
            main.postDelayed(this, 1000);
        }
    };

    public static synchronized LocationTracker get(Context c) {
        if (sInstance == null) sInstance = new LocationTracker(c.getApplicationContext());
        return sInstance;
    }

    private LocationTracker(Context c) {
        app = c;
        lm = (LocationManager) c.getSystemService(Context.LOCATION_SERVICE);
        float lat = Prefs.of(c).getFloat(Prefs.LAST_LAT, Float.NaN);
        float lon = Prefs.of(c).getFloat(Prefs.LAST_LON, Float.NaN);
        if (!Float.isNaN(lat)) {
            last = new Location("saved");
            last.setLatitude(lat);
            last.setLongitude(lon);
        }
    }

    public boolean hasPermission() {
        return fine() || app.checkCallingOrSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public boolean fine() {
        return app.checkCallingOrSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public void addListener(Listener l) {
        listeners.addIfAbsent(l);
        l.onLocationUpdate(this);
    }

    public void removeListener(Listener l) { listeners.remove(l); }

    public void setVisible(boolean value) {
        visible = value;
        updateSubscription();
    }

    void setDriving(boolean value) {
        driving = value;
        updateSubscription();
    }

    private void updateSubscription() {
        if ((!visible && !driving) || !hasPermission()) {
            stop();
        } else if (!running) {
            start();
        } else {
            expire(SystemClock.elapsedRealtime());
        }
    }

    public void refresh() {
        boolean wasRunning = running;
        updateSubscription();
        if (wasRunning && running) subscribe();
    }

    private void start() {
        if (lm == null) return;
        running = true;
        subscribe();
        main.postDelayed(watchdog, 1000);
    }

    private void subscribe() {
        subscribedAt = SystemClock.elapsedRealtime();
        // Re-register the same listener on wake. A missing network provider must not
        // cancel GPS or prevent the watchdog from recovering a stalled driver.
        if (fine()) {
            request(LocationManager.GPS_PROVIDER, 500, 0);
            if (Build.VERSION.SDK_INT >= 24 && gnssCallback == null) registerGnss();
        }
        request(LocationManager.NETWORK_PROVIDER, 5000, 10);
    }

    @SuppressWarnings("MissingPermission")
    private void request(String provider, long interval, float distance) {
        try {
            lm.requestLocationUpdates(provider, interval, distance, this, Looper.getMainLooper());
        } catch (RuntimeException unavailable) {
            // A provider can be absent while the head unit wakes from standby.
        }
    }

    @SuppressWarnings("MissingPermission")
    private void registerGnss() {
        GnssStatus.Callback cb = new GnssStatus.Callback() {
            @Override
            public void onSatelliteStatusChanged(GnssStatus status) {
                int used = 0;
                for (int i = 0; i < status.getSatelliteCount(); i++) if (status.usedInFix(i)) used++;
                satsUsed = used;
                satsVisible = status.getSatelliteCount();
            }
        };
        try {
            if (lm.registerGnssStatusCallback(cb, main)) gnssCallback = cb;
        } catch (RuntimeException ignored) {
        }
    }

    private void stop() {
        if (!running) return;
        running = false;
        main.removeCallbacks(watchdog);
        invalidate();
        try {
            lm.removeUpdates(this);
            if (Build.VERSION.SDK_INT >= 24 && gnssCallback != null) {
                lm.unregisterGnssStatusCallback((GnssStatus.Callback) gnssCallback);
            }
        } catch (Exception ignored) {
        }
        gnssCallback = null;
        if (last != null) {
            Prefs.of(app).edit().putFloat(Prefs.LAST_LAT, (float) last.getLatitude())
                    .putFloat(Prefs.LAST_LON, (float) last.getLongitude()).apply();
        }
    }

    private void expire(long now) {
        if (fix && !DriveFix.fresh(now, lastGpsElapsed)) invalidate();
    }

    private void invalidate() {
        boolean notify = fix;
        fix = false;
        speedMps = Float.NaN;
        satsUsed = satsVisible = 0;
        if (notify) notifyListeners();
    }

    @Override
    public void onLocationChanged(Location l) {
        if (!running || l == null) return;
        long now = SystemClock.elapsedRealtime();
        expire(now);
        long stamp = l.getElapsedRealtimeNanos() / 1_000_000L;
        float accuracy = l.hasAccuracy() ? l.getAccuracy() : 0f;
        if (!LocationManager.GPS_PROVIDER.equals(l.getProvider())) {
            // Only a map hint. Network fixes never set speed, street or trip mileage.
            if (!fix && DriveFix.fresh(now, stamp) && stamp > lastGpsElapsed
                    && (last == null || l.getElapsedRealtimeNanos() > last.getElapsedRealtimeNanos())) {
                last = l;
                notifyListeners();
            }
            return;
        }
        if (!DriveFix.accept(now, stamp, lastGpsElapsed, accuracy)) return;
        Location prev = fix ? last : null;
        float distance = prev == null ? 0f : prev.distanceTo(l);
        float reported = l.hasSpeed() ? l.getSpeed() : Float.NaN;
        if (Build.VERSION.SDK_INT >= 26 && l.hasSpeedAccuracy() && l.getSpeedAccuracyMetersPerSecond() > 5f) {
            reported = Float.NaN;
        }
        speedMps = DriveFix.speed(reported, prev == null ? 0 : stamp - lastGpsElapsed, distance,
                prev == null ? accuracy : Math.max(accuracy, prev.getAccuracy()));
        if (speedMps > 1.5f) {
            if (l.hasBearing()) bearing = l.getBearing();
            else if (prev != null && distance > 8) bearing = prev.bearingTo(l);
        }
        last = l;
        lastGpsElapsed = stamp;
        fix = true;
        notifyListeners();
    }

    private void notifyListeners() {
        for (Listener l : listeners) l.onLocationUpdate(this);
    }

    @Override public void onStatusChanged(String p, int s, Bundle b) {}
    @Override public void onProviderEnabled(String p) {
        if (running && LocationManager.GPS_PROVIDER.equals(p)) subscribe();
    }
    @Override public void onProviderDisabled(String p) {
        if (LocationManager.GPS_PROVIDER.equals(p)) invalidate();
    }

    public Location location() { return last; }
    public boolean hasFix() { return fix && DriveFix.fresh(SystemClock.elapsedRealtime(), lastGpsElapsed); }

    public String speedLabel(Context c) {
        return DriveFix.label(hasFix(), speedMps, Prefs.metric(c));
    }
    public float bearing() { return (bearing + 360f) % 360f; }

    public float speedMps() { return hasFix() && !Float.isNaN(speedMps) ? speedMps : 0f; }
    public int satsUsed() { return satsUsed; }
    public int satsVisible() { return satsVisible; }

    /** Speed in the user's chosen unit. */
    public float speed(Context c) {
        float kmh = speedMps() * 3.6f;
        if (kmh < 2f) kmh = 0f; // GPS jitter while parked
        return Prefs.metric(c) ? kmh : kmh * 0.621371f;
    }

    public static String unit(Context c) {
        return Prefs.metric(c) ? "km/h" : "mph";
    }

    public static String heading(float deg) {
        return HEADINGS[(int) Math.floor(((deg + 22.5f) % 360f) / 45f)];
    }
}
