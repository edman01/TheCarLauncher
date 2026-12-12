package com.thecarlauncher.apps;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Car Launcher FI stores exact package/activity pairs, including launcher aliases. */
public final class ShortcutKeys {
    private ShortcutKeys() {}

    public static String tile(String id) { return "tile_app_" + id; }

    static List<String> decode(String raw) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (String key : raw.split("\\|")) if (!key.isEmpty()) keys.add(key);
        return new ArrayList<>(keys);
    }

    static String encode(List<String> keys) {
        StringBuilder b = new StringBuilder();
        for (String k : keys) b.append(k).append('|');
        return b.toString();
    }

    static String canonical(String key) {
        int slash = key.indexOf('/');
        if (slash > 0 && key.startsWith("/.", slash)) {
            return key.substring(0, slash + 1) + key.substring(0, slash) + key.substring(slash + 1);
        }
        return key;
    }

    // Only the visible list is resolved. A partial boot scan must never replace stored keys.
    static <T> T resolve(String key, Map<String, T> exact, Map<String, T> byPackage) {
        T entry = exact.get(canonical(key));
        if (entry != null) return entry;
        int slash = key.indexOf('/');
        return byPackage.get(slash < 0 ? key : key.substring(0, slash));
    }

    static <T> void toggle(List<String> keys, String key, T app, Map<String,T> exact,
                           Map<String,T> byPackage) {
        boolean removed = false;
        for (int i = keys.size() - 1; i >= 0; i--) {
            String saved = keys.get(i);
            if (saved.equals(key) || resolve(saved, exact, byPackage) == app) {
                keys.remove(i);
                removed = true;
            }
        }
        if (!removed) keys.add(key);
    }
}
