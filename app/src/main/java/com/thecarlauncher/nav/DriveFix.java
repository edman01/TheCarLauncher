package com.thecarlauncher.nav;

/** Pure decisions shared by the speed display and street lookup. Times are monotonic ms. */
final class DriveFix {
    static final long TIMEOUT_MS = 3500;
    private static final float MAX_MPS = 100f;

    private DriveFix() {}

    static boolean fresh(long now, long stamp) {
        return stamp > 0 && stamp <= now && now - stamp < TIMEOUT_MS;
    }

    static boolean accept(long now, long stamp, long previous, float accuracy) {
        return fresh(now, stamp) && stamp > previous && accuracy >= 0 && accuracy <= 50;
    }

    static float speed(float reported, long dt, float metres, float accuracy) {
        if (reported >= 0 && reported <= MAX_MPS) {
            // GPS Doppler speed is less noisy than differences of two parked fixes.
            return reported * 3.6f < 2f ? 0f : reported;
        }
        if (dt < 250 || dt > TIMEOUT_MS || !(metres >= 0)) return Float.NaN;
        if (metres <= Math.max(2f, accuracy)) return 0f;
        float estimate = metres * 1000f / dt;
        return estimate <= MAX_MPS ? estimate : Float.NaN;
    }

    static String label(boolean fresh, float mps, boolean metric) {
        String suffix = metric ? " km/h" : " mph";
        if (!fresh || Float.isNaN(mps)) return "–" + suffix;
        return Math.round(mps * (metric ? 3.6f : 2.2369363f)) + suffix;
    }

    static boolean turned(float oldBearing, float bearing, boolean moving) {
        return moving && Math.abs((bearing - oldBearing + 540f) % 360f - 180f) >= 38f;
    }

    static boolean currentStreet(long age, float distance, boolean turned) {
        return age >= 0 && age <= 6000 && distance <= 45 && !(turned && distance >= 5);
    }
}
