package com.thecarlauncher.screens;

import java.util.Locale;

/** Combine live ZLink broadcasts with the link mode already present at launcher startup. */
final class CarPlayState {
    private String mode = "", lastDisconnected = "", phone = "";
    private boolean linked, propertySeen;

    void vendor(String raw) {
        String value = normal(raw);
        if (value.equals(mode)) return;
        mode = value;
        if ("none".equals(mode) || linkMode()) propertySeen = true;
        if (propertySeen && !mode.startsWith("carplay_")) {
            linked = false;
            lastDisconnected = "";
        }
    }

    private boolean linkMode() {
        return mode.endsWith("_wired") || mode.endsWith("_wireless");
    }

    void signal(String status, String phoneMode) {
        String state = normal(status);
        if ("disconnect".equals(state) || "none".equals(normal(phoneMode))) {
            linked = false;
            lastDisconnected = mode;
            phone = "";
        } else if ("connected".equals(state) || "phone_call_on".equals(state)
                || "main_audio_start".equals(state)) {
            String type = normal(phoneMode);
            if (!type.isEmpty()) phone = type;
            linked = true;
            lastDisconnected = "";
        }
    }

    boolean active() {
        if (linkMode()) return mode.startsWith("carplay_") && !mode.equals(lastDisconnected);
        if ("none".equals(mode) || (propertySeen && mode.isEmpty())) return false;
        return linked && (phone.isEmpty() || phone.startsWith("carplay"));
    }

    int feature(String tile) {
        if (!active()) return 0;
        if ("navigation".equals(tile)) return 1504;
        if ("phone".equals(tile)) return 1505;
        return 0;
    }

    private static String normal(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }
}
