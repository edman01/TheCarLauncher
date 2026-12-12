package com.thecarlauncher.apps;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import com.thecarlauncher.util.Prefs;
import com.thecarlauncher.util.Ui;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.LinkedHashSet;

import com.thecarlauncher.mib.Mib;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Installed launchable apps plus the user's home-screen favourites. */
public final class AppRepository {
    public interface Listener { void onAppsChanged(); }

    public static final class App {
        public final String pkg, cls, label;
        public final Drawable icon;
        /** A screen without a launcher icon (e.g. the unit's Bluetooth music), found by scanning. */
        public boolean hidden;
        /** MENU tile picture traced from the icon in the factory style (null: the app's own icon). */
        public volatile Drawable tile;

        App(String pkg, String cls, String label, Drawable icon) {
            this.pkg = pkg;
            this.cls = cls;
            this.label = label;
            this.icon = icon;
        }

        public String key() { return pkg + "/" + cls; }
        public ComponentName component() { return new ComponentName(pkg, cls); }
    }

    /** Pseudo app: the Bluetooth audio source of the launcher's own media screen. */
    public static final String BT_AUDIO = "@bluetooth";

    private static final String[] DEFAULT_FAVOURITES = {
            "com.google.android.apps.maps", "com.waze", "com.spotify.music",
            "com.google.android.apps.youtube.music", "com.google.android.youtube", "com.android.chrome",
            "com.android.settings"
    };
    private static AppRepository sInstance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private volatile List<App> apps = Collections.emptyList();
    private boolean loading, reloadPending;
    private final Map<String, App> exact = new HashMap<>(), byPackage = new HashMap<>();
    private final Runnable retry = this::reload;
    private int retries;
    private static final long[] RETRY_MS = {1500, 4000, 10000, 30000};

    /** PackageManager on some head units lists only system apps during early boot. */
    public void refreshAfterResume() {
        retries = 0;
        reload();
    }

    private boolean missing(List<String> keys) {
        for (String k : keys) if (ShortcutKeys.resolve(k, exact, byPackage) == null) return true;
        return false;
    }

    private void retryLater() {
        if (retries < RETRY_MS.length) main.postDelayed(retry, RETRY_MS[retries++]);
    }

    public static synchronized AppRepository get(Context c) {
        if (sInstance == null) sInstance = new AppRepository(c.getApplicationContext());
        return sInstance;
    }

    private AppRepository(Context c) {
        app = c;
        reload();
    }

    public void addListener(Listener l) { listeners.addIfAbsent(l); }
    public void removeListener(Listener l) { listeners.remove(l); }

    public List<App> all() { return apps; }

    public void reload() {
        main.removeCallbacks(retry);
        if (loading) {
            reloadPending = true;
            return;
        }
        loading = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<App> list;
                try {
                    list = query();
                } catch (RuntimeException unavailable) {
                    main.post(() -> {
                        loading = false;
                        reloadPending = false;
                        retryLater();
                    });
                    return;
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        // Keep the tile pictures already made (no flash of the plain icons).
                        java.util.Map<String, Drawable> made = new java.util.HashMap<>();
                        for (App o : apps) if (o.tile != null) made.put(o.key(), o.tile);
                        for (App n : list) n.tile = made.get(n.key());
                        exact.clear();
                        byPackage.clear();
                        for (App a : list) {
                            exact.put(a.key(), a);
                            if (!a.hidden && !byPackage.containsKey(a.pkg)) byPackage.put(a.pkg, a);
                        }
                        apps = list;
                        loading = false;
                        for (Listener l : listeners) l.onAppsChanged();
                        makeTiles();
                        if (reloadPending) {
                            reloadPending = false;
                            reload();
                        } else if (missing(favouriteKeys()) || missing(folderKeys())) {
                            retryLater();
                        }
                    }
                });
            }
        }, "app-loader").start();
    }

    private boolean tiling;

    /**
     * MENU tile pictures for the favourites, traced from their icons in the factory style
     * (Setup → Display → App icons in the MIB style); made in the background, cached on disk.
     */
    public void makeTiles() {
        if (tiling) return;
        final boolean on = Prefs.bool(app, Prefs.MIB_ICONS, true);
        final List<App> todo = new ArrayList<>();
        for (App a : favourites()) if (on ? a.tile == null : a.tile != null) todo.add(a);
        if (todo.isEmpty()) return;
        if (!on) {
            for (App a : apps) a.tile = null;
            for (Listener l : listeners) l.onAppsChanged();
            return;
        }
        tiling = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                PackageManager pm = app.getPackageManager();
                for (App a : todo) {
                    try {
                        if (BT_AUDIO.equals(a.pkg)) {
                            a.tile = IconStyler.resTile(app, com.thecarlauncher.R.drawable.ui_ic_bt);
                            continue;
                        }
                        android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(a.pkg, 0);
                        boolean system = (ai.flags & (android.content.pm.ApplicationInfo.FLAG_SYSTEM
                                | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
                        long stamp = new java.io.File(ai.sourceDir).lastModified();
                        a.tile = IconStyler.tile(app, a.pkg, a.cls, a.label, a.icon, system, stamp);
                    } catch (Throwable ignored) {
                    }
                }
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        tiling = false;
                        for (Listener l : listeners) l.onAppsChanged();
                        // Do not spin forever if an icon disappeared during the scan.
                        for (App a : favourites()) {
                            if (!todo.contains(a) && a.tile == null) { makeTiles(); break; }
                        }
                    }
                });
            }
        }, "tile-maker").start();
    }

    private List<App> query() {
        PackageManager pm = app.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<App> out = new ArrayList<>();
        for (ResolveInfo ri : pm.queryIntentActivities(i, 0)) {
            if (ri.activityInfo.packageName.equals(app.getPackageName())) continue;
            Drawable icon;
            try {
                icon = ri.loadIcon(pm);
            } catch (Exception e) {
                icon = pm.getDefaultActivityIcon();
            }
            out.add(new App(ri.activityInfo.packageName, ri.activityInfo.name,
                    String.valueOf(ri.loadLabel(pm)), icon));
        }
        addHidden(pm, out);
        // The unit's Bluetooth audio app often has no icon at all: always offer a tile for it.
        out.add(new App(BT_AUDIO, "", "Bluetooth audio", app.getDrawable(com.thecarlauncher.R.drawable.ui_key_bt)));
        final Collator col = Collator.getInstance();
        Collections.sort(out, new Comparator<App>() {
            @Override
            public int compare(App a, App b) {
                return col.compare(a.label, b.label);
            }
        });
        return out;
    }

    /**
     * Head units keep some of their own screens (Bluetooth music, Bluetooth phone) inside system
     * packages without a launcher icon; their factory launcher opens them directly. Find those
     * exported screens by name so they can be listed and opened here too.
     */
    private static final java.util.regex.Pattern HIDDEN = java.util.regex.Pattern.compile(
            "(?i).*((bt|bluetooth|a2dp|blue)[ ._]*(music|audio|player|media|phone|dial|call)"
                    + "|(music|audio|player|media)[ ._]*(bt|bluetooth|a2dp)|蓝牙).*");

    private void addHidden(PackageManager pm, List<App> out) {
        java.util.Set<String> have = new java.util.HashSet<>();
        for (App a : out) have.add(a.key());
        List<android.content.pm.ApplicationInfo> apps;
        try {
            apps = pm.getInstalledApplications(0);
        } catch (Exception e) {
            return;
        }
        for (android.content.pm.ApplicationInfo ai : apps) {
            if (ai.packageName.equals(app.getPackageName())) continue;
            android.content.pm.PackageInfo pi;
            try {
                pi = pm.getPackageInfo(ai.packageName, PackageManager.GET_ACTIVITIES);
            } catch (Throwable t) {
                continue;
            }
            if (pi.activities == null) continue;
            for (android.content.pm.ActivityInfo a : pi.activities) {
                if (!a.exported || !a.enabled || a.permission != null) continue;
                String simple = a.name.substring(a.name.lastIndexOf('.') + 1);
                String label;
                try {
                    label = String.valueOf(a.loadLabel(pm));
                } catch (Exception e) {
                    label = simple;
                }
                boolean match = HIDDEN.matcher(simple + " " + label + " " + a.name).matches();
                // e.g. com.qf.bluetooth/.ui.MusicActivity: Bluetooth package, music screen.
                String lp = ai.packageName.toLowerCase(java.util.Locale.ROOT), ls = simple.toLowerCase(java.util.Locale.ROOT);
                if (!match && (lp.contains("bluetooth") || lp.matches(".*\\bbt\\b.*|.*\\.bt.*"))
                        && (ls.contains("music") || ls.contains("audio") || ls.contains("a2dp") || ls.contains("player"))) match = true;
                if (!match) continue;
                if (have.contains(ai.packageName + "/" + a.name)) continue;
                if (simple.toLowerCase(java.util.Locale.ROOT).contains("setting")) continue;
                // Use a readable name when the label is just the package's or the class name.
                if (label.equals(simple) || label.length() == 0) label = simple.replaceAll("(?i)activity", "")
                        .replaceAll("([a-z])([A-Z])", "$1 $2");
                Drawable icon;
                try {
                    icon = a.loadIcon(pm);
                } catch (Exception e) {
                    icon = pm.getDefaultActivityIcon();
                }
                App h = new App(ai.packageName, a.name, label, icon);
                h.hidden = true;
                out.add(h);
                have.add(h.key());
            }
        }
    }

    /** The unit's Bluetooth music screen, if a hidden one was found. */
    public App bluetoothMusic() {
        // QuickFish firmware packages (com.qf.*) first: that is the unit's own Bluetooth app.
        for (App a : apps) {
            String l = (a.label + " " + a.cls).toLowerCase(java.util.Locale.ROOT);
            if (a.hidden && a.pkg.startsWith("com.qf") && (l.contains("music") || l.contains("audio") || l.contains("a2dp")
                    || l.contains("player"))) return a;
        }
        for (App a : apps) {
            String l = (a.label + " " + a.cls).toLowerCase(java.util.Locale.ROOT);
            if (a.hidden && (l.contains("music") || l.contains("audio") || l.contains("a2dp") || l.contains("player"))) return a;
        }
        return null;
    }

    /**
     * The music screen of a Bluetooth app that has several (e.g. hzbhd's "BT Phone" with its
     * phone/device screen and its A2dpMainActivity), or null.
     */
    public App musicScreenIn(String pkg) {
        if (pkg == null) return null;
        for (App a : apps) {
            if (!a.pkg.equals(pkg)) continue;
            String l = (a.label + " " + a.cls).toLowerCase(java.util.Locale.ROOT);
            if (l.contains("a2dp") || l.contains("music") || l.contains("audio")) return a;
        }
        return null;
    }

    public App find(String key) {
        for (App a : apps) if (a.key().equals(key)) return a;
        return null;
    }

    public App findPackage(String pkg) {
        for (App a : apps) if (a.pkg.equals(pkg) && !a.hidden) return a;
        for (App a : apps) if (a.pkg.equals(pkg)) return a;
        return null;
    }

    public List<String> favouriteKeys() {
        String raw = Prefs.str(app, Prefs.FAVOURITES, null);
        if (raw != null) return ShortcutKeys.decode(raw);
        // First run: seed with popular in-car apps that are actually installed.
        List<String> seeded = new ArrayList<>();
        for (String pkg : DEFAULT_FAVOURITES) {
            App a = findPackage(pkg);
            if (a != null && seeded.size() < 4) seeded.add(a.key());
        }
        return seeded;
    }

    private List<App> visible(List<String> keys) {
        LinkedHashSet<App> out = new LinkedHashSet<>();
        for (String k : keys) {
            App a = ShortcutKeys.resolve(k, exact, byPackage);
            if (a != null) out.add(a);
        }
        return new ArrayList<>(out);
    }

    public List<App> favourites() { return visible(favouriteKeys()); }

    public boolean isFavourite(App a) { return favourites().contains(a); }

    public void toggleFavourite(App a) {
        toggle(Prefs.FAVOURITES, favouriteKeys(), a);
        makeTiles();
    }

    public List<String> folderKeys() {
        return ShortcutKeys.decode(Prefs.str(app, Prefs.FOLDER, ""));
    }

    /** Keep the folder alphabetic even when a package changes its launch activity. */
    public List<App> folder() {
        List<App> out = visible(folderKeys());
        final Collator col = Collator.getInstance();
        Collections.sort(out, (a, b) -> col.compare(a.label, b.label));
        return out;
    }

    public boolean inFolder(App a) { return visible(folderKeys()).contains(a); }

    public void toggleFolder(App a) { toggle(Prefs.FOLDER, folderKeys(), a); }

    private void toggle(String pref, List<String> keys, App a) {
        App live = exact.get(a.key());
        ShortcutKeys.toggle(keys, a.key(), live != null ? live : a, exact, byPackage);
        Prefs.saveShortcut(app, pref, ShortcutKeys.encode(keys));
        for (Listener l : listeners) l.onAppsChanged();
    }

    /** Honour a saved component even before the asynchronous package scan finishes. */
    public static boolean launchShortcut(Context c, String key) {
        if ((BT_AUDIO + "/").equals(key)) {
            App a = get(c).find(key);
            return a != null && launch(c, a);
        }
        ComponentName target = ComponentName.unflattenFromString(key);
        if (target == null) return !key.contains("/") && launchPackage(c, key);
        if (c.getPackageName().equals(target.getPackageName())) return false;
        Intent intent = Intent.makeMainActivity(target).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        return Ui.start(c, intent) || launchPackage(c, target.getPackageName());
    }

    public static boolean launch(Context c, App a) {
        if (BT_AUDIO.equals(a.pkg)) {
            com.thecarlauncher.media.MediaHub.get(c).select(com.thecarlauncher.media.MediaHub.BLUETOOTH);
            return Ui.start(c, new Intent(c, com.thecarlauncher.LauncherActivity.class)
                    .putExtra(com.thecarlauncher.LauncherActivity.EXTRA_SCREEN, "media")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        }
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(a.component())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        boolean ok = Ui.start(c, i);
        if (!ok) Ui.toast(c, "Can't open " + a.label);
        return ok;
    }

    public static boolean launchPackage(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.equals(c.getPackageName())) return false;
        try {
            Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            return i != null && Ui.start(c, i);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static void showInfo(Context c, String pkg) {
        if (!Ui.start(c, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
                && !Ui.start(c, new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS))) {
            Ui.toast(c, Mib.t(c, "Informacije nisu dostupne", "App settings unavailable"));
        }
    }

    public static void uninstall(Context c, String pkg) {
        if (pkg == null || BT_AUDIO.equals(pkg) || c.getPackageName().equals(pkg)) return;
        try {
            int flags = c.getPackageManager().getApplicationInfo(pkg, 0).flags;
            if ((flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    && (flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                Ui.toast(c, Mib.t(c, "Sistemska aplikacija", "System app"));
                showInfo(c, pkg);
                return;
            }
        } catch (PackageManager.NameNotFoundException e) {
            get(c).refreshAfterResume();
            Ui.toast(c, Mib.t(c, "Aplikacija nije dostupna", "App is unavailable"));
            return;
        }
        // Keep Android's confirmation. Some firmware only implements one of these actions.
        Uri uri = Uri.fromParts("package", pkg, null);
        if (!Ui.start(c, new Intent(Intent.ACTION_UNINSTALL_PACKAGE, uri))
                && !Ui.start(c, new Intent(Intent.ACTION_DELETE, uri))) showInfo(c, pkg);
    }

}
