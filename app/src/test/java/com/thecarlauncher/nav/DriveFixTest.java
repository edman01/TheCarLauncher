package com.thecarlauncher.nav;

import org.junit.Test;
import static org.junit.Assert.*;

public class DriveFixTest {
    @Test public void parkingAlwaysShowsZero() {
        for (int i = 0; i < 120; i++) {
            float v = DriveFix.speed(i % 2 == 0 ? 0f : .45f, 500, 3f, 5f);
            assertEquals("0 km/h", DriveFix.label(true, v, true));
        }
    }

    @Test public void movingThenStoppedHasNoLag() {
        assertEquals("50 km/h", DriveFix.label(true, DriveFix.speed(13.9f, 1000, 14, 4), true));
        assertEquals("0 km/h", DriveFix.label(true, DriveFix.speed(0f, 500, 5, 3), true));
        assertEquals("31 mph", DriveFix.label(true, 13.9f, false));
    }

    @Test public void missingSpeedUsesOnlyTwoAdjacentGpsFixes() {
        assertTrue(Float.isNaN(DriveFix.speed(Float.NaN, 0, 450, 3)));
        assertTrue(Float.isNaN(DriveFix.speed(Float.NaN, 8000, 150, 3)));
        assertEquals(0f, DriveFix.speed(Float.NaN, 1000, 3, 5), 0);
        assertEquals(10f, DriveFix.speed(Float.NaN, 1000, 10, 4), 0);
        assertTrue(Float.isNaN(DriveFix.speed(Float.NaN, 500, 500, 4)));
    }

    @Test public void staleFutureDuplicateAndInaccurateLocationsAreIgnored() {
        assertTrue(DriveFix.accept(5000, 4900, 4500, 4));
        assertFalse(DriveFix.accept(5000, 4200, 4500, 4));
        assertFalse(DriveFix.accept(5000, 4500, 4500, 4));
        assertFalse(DriveFix.accept(5000, 5100, 4500, 4));
        assertFalse(DriveFix.accept(5000, 1400, 0, 4));
        assertFalse(DriveFix.accept(5000, 4800, 4500, 120));
        assertEquals("– km/h", DriveFix.label(DriveFix.fresh(9000, 4900), 24, true));
    }

    @Test public void noOldStreetAfterTurnOrLateResponse() {
        assertFalse(DriveFix.turned(355, 4, true));
        assertFalse(DriveFix.turned(355, 90, false));
        assertTrue(DriveFix.turned(355, 90, true));
        assertFalse(DriveFix.currentStreet(200, 8, true));
        assertFalse(DriveFix.currentStreet(7000, 3, false));
        assertFalse(DriveFix.currentStreet(900, 50, false));
        assertTrue(DriveFix.currentStreet(500, 8, false));
    }
}
