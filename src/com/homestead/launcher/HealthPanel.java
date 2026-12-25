/*
 * Homestead - a replacement home screen for Fire TV.
 * Copyright (C) 2026 Homestead contributors
 *
 * This program is free software: you can redistribute it and/or modify it under the terms
 * of the GNU General Public License as published by the Free Software Foundation, either
 * version 3 of the License, or (at your option) any later version. It is distributed in
 * the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General
 * Public License for more details. You should have received a copy of the GNU General
 * Public License along with this program. If not, see <https://www.gnu.org/licenses/>.
 */
package com.homestead.launcher;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * TV Health: the TV's current state and what can be done about it.
 *
 * Settings rows need WRITE_SECURE_SETTINGS, a development permission grantable with
 * `pm grant`; once held they are applied in-process. Disabling packages needs
 * CHANGE_COMPONENT_ENABLED_STATE, which a sideloaded app can never hold, so it always goes
 * through the ADB shell (see DebloatPanel). When the ADB link is connected, settings are
 * written through the shell and WRITE_SECURE_SETTINGS is granted at the same time.
 */
public final class HealthPanel {

    private static final String PERM_WSS = "android.permission.WRITE_SECURE_SETTINGS";

    private static final int OK = 0xFFA7D28F;
    private static final int WARN = 0xFFE8C468;
    private static final int BAD = 0xFFE89A8A;

    private HealthPanel() { }

    public static boolean canWriteSettings(Context c) {
        try {
            return c.getPackageManager().checkPermission(PERM_WSS, c.getPackageName())
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    /** True if the page can change anything at all, by either route. */
    private static boolean canApply(Context c) {
        return canWriteSettings(c) || AdbBridge.canRun(c);
    }

    public static View build(final Context c, final SettingsPanel.Host host) {
        AdbBridge.init(c);
        final boolean writable = canApply(c);
        final Panel p = new Panel(c, c.getString(R.string.home_tv_health),
                writable ? c.getString(R.string.hp_sub_rw)
                         : c.getString(R.string.hp_sub_ro));

        // ---------------------------------------------------------- launcher itself
        p.addHeader("Salotto");

        boolean svc = SetupPanel.serviceEnabled(c);
        Panel.Row r1 = p.addRow(c.getString(R.string.cmd_home_redirect), svc ? c.getString(R.string.hp_active) : c.getString(R.string.hp_not_active), null);
        r1.setValueColor(svc ? OK : BAD);

        String ovlType = HomeRedirectService.overlayTypeLabel();
        Panel.Row r2 = p.addRow(c.getString(R.string.hp_instant),
                ovlType == null ? (svc ? c.getString(R.string.up_ready) : c.getString(R.string.hp_waiting)) : ovlType, null);
        r2.setValueColor(ovlType == null ? (svc ? OK : WARN)
                : (HomeRedirectService.overlayIsFree() ? OK : WARN));

        Panel.Row r3 = p.addRow(c.getString(R.string.hp_ordering),
                c.getString(R.string.hp_tracked, UsageTracker.size(c)), null);
        r3.setValueColor(OK);

        Panel.Row r4 = p.addRow(c.getString(R.string.hp_configure), AdbBridge.statusLabel(c), null);
        r4.setValueColor(AdbBridge.isReady(c) ? OK : WARN);

        p.addRow(c.getString(R.string.hp_open_setup), "", new Runnable() {
            public void run() { host.showPanel(SetupPanel.build(c, host)); }
        }).opens();

        if (!svc) {
            p.addNote(Platform.text(c, R.string.hp_no_service));
        }

        // ---------------------------------------------------------- settings-tier fixes
        p.addHeader(c.getString(R.string.hp_speed));

        final List<Panel.Row> settingRows = new ArrayList<Panel.Row>();
        final List<Check> checks = new ArrayList<Check>();

        checks.add(Check.global("window_animation_scale", "0", c.getString(R.string.hp_c_window)));
        checks.add(Check.global("transition_animation_scale", "0", c.getString(R.string.hp_c_transition)));
        // Below 1, the Amazon home menu's Settings and Inputs do nothing on Fire OS 8.
        checks.add(Check.global("animator_duration_scale", "1", c.getString(R.string.hp_c_animator)));
        // The rest up to the screensaver are keys only Fire OS reads.
        final boolean fire = Platform.isFireTv(c);
        if (fire) {
            checks.add(Check.global("com.amazon.tv.settings.featured_item_video_enabled", "0",
                    c.getString(R.string.hp_c_video)));
            checks.add(Check.secure("amz_limit_ad_tracking", "1", c.getString(R.string.hp_c_limit_ads)));
            checks.add(Check.secure("USAGE_METRICS_UPLOAD_ENABLED", "0", c.getString(R.string.hp_c_metrics)));
            // The switches under Settings > Preferences > Privacy Settings, as Fire OS stores them.
            checks.add(Check.secure("settingsApp:deviceUsageData:value", "0", c.getString(R.string.hp_c_device_usage)));
            checks.add(Check.secure("settingsApp:appUsageData:value", "0", c.getString(R.string.hp_c_app_usage)));
            checks.add(Check.secure("advertisingIdApp:interestBasedAds:value", "0", c.getString(R.string.hp_c_interest)));
            checks.add(Check.secure("usage_metrics_marketing_enabled", "0", c.getString(R.string.hp_c_marketing)));
            checks.add(Check.secure("pact_usage_collection_enabled", "0", c.getString(R.string.hp_c_pact)));
            checks.add(Check.secure("limit_ad_tracking", "1", c.getString(R.string.hp_c_limit_platform)));
            checks.add(Check.secure("non_amz_limit_ad_tracking", "1", c.getString(R.string.hp_c_limit_3rd)));
        }
        checks.add(Check.secure("screensaver_components", "com.android.dreams.basic/.Colors",
                c.getString(R.string.ds_saver)));

        for (int i = 0; i < checks.size(); i++) {
            if (i == 3 && fire) p.addHeader(c.getString(R.string.hp_ads_privacy));
            final Check ck = checks.get(i);
            final Panel.Row row = p.addRow(ck.label, "", null);
            settingRows.add(row);
            paint(c, ck, row);
            row.cell.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (!canApply(c)) return;
                    // Before apply: with the permission held it finishes at once and paints
                    // the result, which a later "working..." would cover for good.
                    row.setValue(c.getString(R.string.ds_working));
                    apply(c, new Check[]{ck}, new Runnable() {
                        public void run() { paint(c, ck, row); }
                    });
                }
            });
        }

        final Panel.Row applyAll = p.addRow(c.getString(R.string.hp_apply_all), "", null);
        applyAll.cell.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!canApply(c)) return;
                applyAll.setValue(c.getString(R.string.ds_working));
                final Check[] all = checks.toArray(new Check[checks.size()]);
                apply(c, all, new Runnable() {
                    public void run() {
                        int good = 0;
                        for (int i = 0; i < all.length; i++) {
                            paint(c, all[i], settingRows.get(i));
                            if (all[i].isGood(all[i].read(c))) good++;
                        }
                        applyAll.setValue(c.getString(R.string.hp_n_set, good, all.length));
                        applyAll.setValueColor(good == all.length ? OK : WARN);
                    }
                });
            }
        });

        if (!writable) {
            applyAll.cell.setEnabled(false);
            applyAll.setValue(c.getString(R.string.ds_needs_setup));
            p.addNote(c.getString(R.string.hp_readonly));
        } else if (!canWriteSettings(c)) {
            p.addNote(c.getString(R.string.hp_via_adb));
        }

        // ---------------------------------------------------------- packages
        p.addHeader(c.getString(R.string.hp_packages));

        // The counts are over Debloat's list, which is Fire OS's own packages.
        int stillOn = 0;
        if (fire) {
            // Every package still on falls into one reason, so the user can tell "done" from
            // "not done yet". Only the last one is work left.
            java.util.Set<String> refused = Prefs.refusedByFireOs(c);
            int off = 0, fireOs = 0, locked = 0, choice = 0;
            for (int i = 0; i < Debloat.CATALOGUE.length; i++) {
                Debloat.Entry e = Debloat.CATALOGUE[i];
                int st = Debloat.stateOf(c, e.pkg);
                if (st == Debloat.DISABLED) off++;
                else if (st != Debloat.ENABLED) continue;
                else if (refused.contains(e.pkg)) fireOs++;
                else if (Debloat.isProtected(c, e.pkg)) locked++;
                else if (e.caution) choice++;
                else stillOn++;
            }
            p.addRow(c.getString(R.string.hp_switched_off), String.valueOf(off), null).setValueColor(OK);
            Panel.Row left = p.addRow(c.getString(R.string.hp_still_on), String.valueOf(stillOn), null);
            left.setValueColor(stillOn == 0 ? OK : WARN);
            p.addRow(c.getString(R.string.hp_protected), String.valueOf(fireOs), null);
            p.addRow(c.getString(R.string.hp_kept_safety), String.valueOf(locked), null);
            p.addRow(c.getString(R.string.hp_left_choice), String.valueOf(choice), null);
        }

        p.addRow(c.getString(R.string.hp_open_debloat), "", new Runnable() {
            public void run() { host.showPanel(DebloatPanel.build(c, host)); }
        }).opens();

        p.addRow(c.getString(R.string.cmd_title), "", new Runnable() {
            public void run() { host.showPanel(CommandsPanel.build(c, host)); }
        }).opens();

        if (fire) {
            p.addSectionHelp((stillOn == 0
                    ? c.getString(R.string.hp_all_off)
                    : c.getString(R.string.hp_some_on, stillOn))
                    + c.getString(R.string.hp_telemetry_note));
        }

        // ---------------------------------------------------------- resources
        p.addHeader(c.getString(R.string.hp_resources));
        long[] mem = memory(c);
        p.addRow(c.getString(R.string.hp_free_mem), c.getString(R.string.ui_x_of_y, mb(mem[0]), mb(mem[1])), null);
        long[] disk = storage();
        p.addRow(c.getString(R.string.hp_free_storage), c.getString(R.string.ui_x_of_y, mb(disk[0]), mb(disk[1])), null);

        int disabledTotal = -1;
        try {
            // Disabled apps are listed either way; count the ones flagged as disabled.
            List<android.content.pm.ApplicationInfo> apps = c.getPackageManager()
                    .getInstalledApplications(PackageManager.MATCH_DISABLED_COMPONENTS);
            disabledTotal = 0;
            for (int i = 0; i < apps.size(); i++) if (!apps.get(i).enabled) disabledTotal++;
        } catch (Throwable t) { disabledTotal = -1; }
        p.addRow(c.getString(R.string.hp_disabled_pkgs),
                disabledTotal >= 0 ? String.valueOf(disabledTotal) : "?", null);
        p.addRow(c.getString(R.string.hp_tiles_shown), c.getString(R.string.ui_x_of_y,
                String.valueOf(AppModel.visibleItems(c).size()),
                String.valueOf(AppModel.allItems().size())), null);

        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    // ---------------------------------------------------------------- applying

    /**
     * Writes the settings in-process if WRITE_SECURE_SETTINGS is held, otherwise through
     * the ADB link (which also grants it). Calls back on the main thread.
     */
    private static void apply(final Context c, final Check[] checks, final Runnable after) {
        // Only what is not already fine, so a screensaver the user picked is left alone.
        if (canWriteSettings(c)) {
            for (int i = 0; i < checks.length; i++) {
                if (!checks[i].isGood(checks[i].read(c))) checks[i].applyDirect(c);
            }
            after.run();
            return;
        }
        if (!AdbBridge.canRun(c)) { after.run(); return; }
        List<String> cmds = new ArrayList<String>();
        for (int i = 0; i < checks.length; i++) {
            if (!checks[i].isGood(checks[i].read(c))) cmds.add(checks[i].command());
        }
        cmds.add("pm grant " + c.getPackageName() + " " + PERM_WSS);
        AdbBridge.run(cmds.toArray(new String[cmds.size()]), new AdbBridge.Callback() {
            public void onDone(boolean ok, String out) { after.run(); }
        });
    }

    private static void paint(Context c, Check ck, Panel.Row row) {
        String cur = ck.read(c);
        row.setValue(describe(c, ck, cur));
        row.setValueColor(ck.isGood(cur) ? OK : WARN);
    }

    private static String describe(Context c, Check ck, String cur) {
        cur = ck.effective(cur);
        if (cur == null || cur.isEmpty()) return c.getString(R.string.hp_unset);
        // What is set, not the target: a picked screensaver is fine but is not the target.
        if (ck.isGood(cur)) return ck.abbreviate(cur);
        return ck.abbreviate(cur) + " -> " + ck.shortWant();
    }

    // ---------------------------------------------------------------- detection

    private static long[] memory(Context c) {
        try {
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            return new long[]{mi.availMem, mi.totalMem};
        } catch (Throwable t) { return new long[]{0, 0}; }
    }

    private static long[] storage() {
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            long b = fs.getBlockSizeLong();
            return new long[]{fs.getAvailableBlocksLong() * b, fs.getBlockCountLong() * b};
        } catch (Throwable t) { return new long[]{0, 0}; }
    }

    private static String mb(long bytes) {
        if (bytes <= 0) return "?";
        long m = bytes / (1024L * 1024L);
        if (m >= 1024) return String.format(java.util.Locale.US, "%.1f GB", m / 1024f);
        return m + " MB";
    }

    // ---------------------------------------------------------------- a setting to check

    private static class Check {
        final boolean global;
        final String key, want, label;

        private Check(boolean g, String k, String w, String l) {
            global = g; key = k; want = w; label = l;
        }
        static Check global(String k, String w, String l) { return new Check(true, k, w, l); }
        static Check secure(String k, String w, String l) { return new Check(false, k, w, l); }

        String read(Context c) {
            try {
                return global
                        ? Settings.Global.getString(c.getContentResolver(), key)
                        : Settings.Secure.getString(c.getContentResolver(), key);
            } catch (Throwable t) { return null; }
        }

        /** The value the TV goes by: an unset animation scale is Android's default, 1. */
        String effective(String cur) {
            return cur == null && key.endsWith("_scale") ? "1" : cur;
        }

        boolean isGood(String cur) {
            cur = effective(cur);
            if (cur == null) return false;
            if (want.equals(cur)) return true;
            // Any screensaver the user picked is fine but Amazon's, which shows ads. None
            // picked (empty) leaves the TV's default, so it still counts as not fine.
            if ("screensaver_components".equals(key)) {
                return !cur.isEmpty() && !cur.contains("com.amazon.ftv.screensaver")
                        && !cur.contains("com.amazon.screensaver");
            }
            // Animation scales come back as "0.0" against a wanted "0".
            try { return Float.parseFloat(cur) == Float.parseFloat(want); }
            catch (Throwable t) { return false; }
        }

        void applyDirect(Context c) {
            try {
                if (global) Settings.Global.putString(c.getContentResolver(), key, want);
                else Settings.Secure.putString(c.getContentResolver(), key, want);
            } catch (Throwable t) { /* not granted; the ADB route handles it */ }
        }

        String command() {
            return "settings put " + (global ? "global " : "secure ") + key + " '" + want + "'";
        }

        /** A component name is far too wide for the right-hand column. */
        String shortWant() { return abbreviate(want); }

        String abbreviate(String v) {
            if (v == null) return "unset";
            if (key.endsWith("_scale")) {
                try {
                    float f = Float.parseFloat(v);
                    if (f == 0f) return "off";
                    return (f == (int) f ? String.valueOf((int) f) : String.valueOf(f)) + "x";
                } catch (Throwable ignored) { }
            }
            // Every other numeric row here is a switch.
            if ("0".equals(v)) return "off";
            if ("1".equals(v)) return "on";
            int slash = v.indexOf('/');
            if (slash > 0) {
                String pkg = v.substring(0, slash);
                int dot = pkg.lastIndexOf('.');
                return (dot > 0 ? pkg.substring(dot + 1) : pkg);
            }
            return v.length() > 18 ? v.substring(0, 17) + "…" : v;
        }
    }
}
