package com.thecarlauncher.apps;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ShortcutKeysTest {
    private final Map<String, String> exact = new HashMap<>(), byPackage = new HashMap<>();

    @Test public void allFi326TileIdsAreStable() {
        for (String id : new String[]{"radio","media","apps","appconnect","phone","vehicle","navigation","settings"})
            assertEquals("tile_app_" + id, ShortcutKeys.tile(id));
    }

    @Test public void incompleteScanDoesNotErasePinsOnReboot() {
        String saved = "com.zjinnova.zlink/com.zjinnova.Main|maps/maps.Main|@bluetooth/|";
        List<String> keys = ShortcutKeys.decode(saved);
        assertNull(ShortcutKeys.resolve(keys.get(0), exact, byPackage));
        assertEquals(saved, ShortcutKeys.encode(keys));
        exact.put(keys.get(0), "ZLink");
        assertEquals("ZLink", ShortcutKeys.resolve(keys.get(0), exact, byPackage));
    }

    @Test public void addingFifthAndRemovingLastAreStable() {
        List<String> keys = ShortcutKeys.decode("a/A|b/B|c/C|d/D|");
        ShortcutKeys.toggle(keys, "e/E", "new", exact, byPackage);
        assertEquals("a/A|b/B|c/C|d/D|e/E|", ShortcutKeys.encode(keys));
        for (String key : ShortcutKeys.decode(ShortcutKeys.encode(keys))) {
            ShortcutKeys.toggle(keys, key, key, exact, byPackage);
        }
        assertTrue(ShortcutKeys.decode(ShortcutKeys.encode(keys)).isEmpty());
    }

    @Test public void componentRenameSurvivesAndRemainsRemovable() {
        List<String> keys = ShortcutKeys.decode("maps/maps.Old|player/player.Music|");
        byPackage.put("maps", "Maps");
        assertEquals("Maps", ShortcutKeys.resolve(keys.get(0), exact, byPackage));
        ShortcutKeys.toggle(keys, "maps/maps.New", "Maps", exact, byPackage);
        assertEquals("player/player.Music|", ShortcutKeys.encode(keys));
    }

    @Test public void aliasesAreIndependent() {
        exact.put("phone/phone.Dial", "dial");
        exact.put("phone/phone.Music", "audio");
        byPackage.put("phone", "dial");
        assertEquals("audio", ShortcutKeys.resolve("phone/.Music", exact, byPackage));
        List<String> keys = ShortcutKeys.decode("phone/phone.Dial|phone/phone.Music|");
        ShortcutKeys.toggle(keys, "phone/phone.Dial", "dial", exact, byPackage);
        assertEquals("phone/phone.Music|", ShortcutKeys.encode(keys));
    }
}
