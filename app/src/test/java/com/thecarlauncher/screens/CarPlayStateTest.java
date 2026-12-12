package com.thecarlauncher.screens;

import org.junit.Test;
import static org.junit.Assert.*;

public class CarPlayStateTest {
    private final CarPlayState state = new CarPlayState();

    @Test public void disconnectedUsesNormalShortcuts() {
        assertEquals(0, state.feature("navigation"));
        assertEquals(0, state.feature("phone"));
    }

    @Test public void onlyPhoneAndNavigationUseIphone() {
        state.signal("CONNECTED", "carplay_wireless");
        assertEquals(1504, state.feature("navigation"));
        assertEquals(1505, state.feature("phone"));
        for (String tile : new String[]{"apps","appconnect","media","settings","radio","vehicle"})
            assertEquals(0, state.feature(tile));
        state.signal("DISCONNECT", null);
        assertFalse(state.active());
    }

    @Test public void coldStartAndStaleVendorProperty() {
        state.vendor("carplay_wired");
        assertTrue(state.active());
        state.signal("DISCONNECT", null);
        state.vendor("carplay_wired");
        assertFalse(state.active());
        state.vendor("none");
        state.vendor("carplay_wireless");
        assertTrue(state.active());
        state.vendor("");
        assertFalse(state.active());
    }

    @Test public void androidAutoIsNotCarplay() {
        state.signal("CONNECTED", "auto_wireless");
        assertFalse(state.active());
        state.vendor("auto_wired");
        state.signal("MAIN_AUDIO_START", null);
        assertFalse(state.active());
        state.vendor("carplay_wireless");
        assertTrue(state.active());
        state.signal("DISCONNECT", null);
        state.signal("CONNECTED", "carplay_wireless");
        assertTrue(state.active());
    }
}
