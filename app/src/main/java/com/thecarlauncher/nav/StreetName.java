package com.thecarlauncher.nav;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import com.thecarlauncher.util.Prefs;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Match the newest GPS position locally first. Slow network work never blocks offline matching.
 * Only query while the status bar has listeners. Never restore a street from an earlier drive.
 */
public final class StreetName implements LocationTracker.Listener {
    public interface Listener { void onStreet(String street); }

    public static final String P_GEOCODER = "fi_allow_android_geocoder";
    private static final long LOCAL_MS = 850, GEOCODER_MS = 3500;
    private static StreetName sInstance;
    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private String street = "";
    private Location matched;
    private float matchedBearing;
    private long localAt = -LOCAL_MS, geocoderAt = -GEOCODER_MS;
    private volatile long generation;
    private long newestMatch;
    private boolean localBusy, remoteBusy;
    private final java.util.concurrent.Executor localWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> new Thread(r, "local-street"));

    public static synchronized StreetName get(Context c) {
        if (sInstance == null) sInstance = new StreetName(c.getApplicationContext());
        return sInstance;
    }

    private StreetName(Context c) { app = c; }

    public void addListener(Listener l) {
        boolean first = listeners.isEmpty();
        listeners.addIfAbsent(l);
        if (first) LocationTracker.get(app).addListener(this);
        l.onStreet(street);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
        if (listeners.isEmpty()) {
            LocationTracker.get(app).removeListener(this);
            clear();
        }
    }

    private void publish(String value) {
        if (value.equals(street)) return;
        street = value;
        for (Listener listener : listeners) listener.onStreet(value);
    }

    private void clear() {
        generation++;
        matched = null;
        newestMatch = 0;
        localAt = -LOCAL_MS;
        publish("");
    }

    private static boolean usable(LocationTracker t) {
        Location here = t.location();
        return t.hasFix() && here != null && (!here.hasAccuracy() || here.getAccuracy() <= 30f);
    }

    @Override public void onLocationUpdate(LocationTracker t) {
        if (listeners.isEmpty()) return;
        if (!usable(t)) {
            clear();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        Location here = t.location();
        float bearing = t.bearing();
        boolean moving = t.speedMps() > 1.5f;
        if (matched != null) {
            float d = matched.distanceTo(here);
            boolean turn = DriveFix.turned(matchedBearing, bearing, moving);
            if (d >= 65 || (turn && d >= 5)) clear();
            else if (d < (moving ? 5 : 12) && !turn) return;
        }
        if (localBusy || now - localAt < LOCAL_MS) return;
        localBusy = true;
        localAt = now;
        long token = generation;
        Location point = new Location(here);
        localWorker.execute(() -> {
            String name = null;
            try {
                OfflineMaps maps = OfflineMaps.get(app);
                if (maps.enabled() && maps.available()) {
                    name = maps.streetAt(point.getLatitude(), point.getLongitude(), bearing, moving,
                            com.thecarlauncher.util.Lang.current(app));
                }
            } catch (RuntimeException ignored) {
            }
            final String result = name;
            main.post(() -> {
                localBusy = false;
                if (!relevant(token, point, bearing)) return;
                if (!take(result, point, bearing)) requestAndroidAddress(token, point, bearing);
            });
        });
    }

    private boolean relevant(long token, Location point, float bearing) {
        if (token != generation || listeners.isEmpty()) return false;
        LocationTracker current = LocationTracker.get(app);
        if (!usable(current)) return false;
        return DriveFix.currentStreet(SystemClock.elapsedRealtime() - point.getElapsedRealtimeNanos() / 1_000_000L,
                point.distanceTo(current.location()),
                DriveFix.turned(bearing, current.bearing(), current.speedMps() > 1.5f));
    }

    private boolean take(String name, Location point, float bearing) {
        if (name == null || name.trim().isEmpty()) return false;
        long stamp = point.getElapsedRealtimeNanos();
        if (stamp < newestMatch) return false;
        newestMatch = stamp;
        matched = point;
        matchedBearing = bearing;
        publish(name.trim());
        return true;
    }

    public void settingsChanged() {
        clear();
        if (!listeners.isEmpty()) onLocationUpdate(LocationTracker.get(app));
    }

    private boolean mayUseGeocoder() {
        return Prefs.bool(app, P_GEOCODER, false) && !listeners.isEmpty();
    }

    // Some Android geocoders use network services. Only ask after explicit opt-in.
    private void requestAndroidAddress(long token, Location point, float bearing) {
        long now = SystemClock.elapsedRealtime();
        if (!mayUseGeocoder() || remoteBusy || now - geocoderAt < GEOCODER_MS) return;
        remoteBusy = true;
        geocoderAt = now;
        new Thread(() -> {
            String name = null;
            try {
                if (Geocoder.isPresent() && token == generation && mayUseGeocoder()) {
                    @SuppressWarnings("deprecation")
                    List<Address> addresses = new Geocoder(app, locale())
                            .getFromLocation(point.getLatitude(), point.getLongitude(), 1);
                    if (addresses != null && !addresses.isEmpty()) name = addresses.get(0).getThoroughfare();
                }
            } catch (Exception ignored) {
                // Offline maps continue independently if this device has no address service.
            }
            final String result = name;
            main.post(() -> {
                remoteBusy = false;
                if (mayUseGeocoder() && relevant(token, point, bearing)) take(result, point, bearing);
            });
        }, "android-street").start();
    }

    private Locale locale() {
        return com.thecarlauncher.util.Lang.locale(app);
    }
}
