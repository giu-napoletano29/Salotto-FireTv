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

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What the buttons of a TV's remote do. They reach the Fire TV through HDMI-CEC (a Samsung
 * sends many on, but keeps its Home and Guide buttons for itself), and almost no Fire TV app
 * uses the coloured ones or Exit, so here each can open Home, a page of this launcher, or an
 * app.
 *
 * Which buttons a TV passes on, and under which CEC code, differs from one TV and remote to
 * the next, so any button can be added: the page waits for the next one pressed and learns its
 * code. The four coloured buttons and Exit are always listed.
 *
 * A binding applies only to a key that came over HDMI, so the Fire TV's own remote and the
 * apps are untouched. The keys are read from the system log (HomeKeyWatcher), since Android
 * does not give HDMI-CEC keys to an accessibility service. The log only tells us a button was
 * pressed: it is not taken away from the system, so whatever the button already did still
 * happens as well.
 *
 * On Android TV the remote is the TV's own: the codes are Android key codes, the service takes
 * them as they are pressed (HomeRedirectService.onKeyEvent) and a button with a job no longer
 * does what it did. Nothing has a job until the user gives it one.
 */
final class KeyBindings {

    static final String OFF = "off";
    static final String HOME = "home";
    static final String CHANNELS = "channels";
    static final String SETTINGS = "settings";
    static final String APP = "app:";
    /** "channel:<id>": one of the channels of the Canali TV page (ChannelsPanel). */
    static final String CHANNEL = "channel:";

    /**
     * Always listed: the four coloured buttons (CEC F2 red, F3 green, F4 yellow, F1 blue), then
     * Exit, which a Samsung sends as the CEC code "Clear" (0x2C), five presses out of five
     * on a Stick with a Samsung TV.
     */
    static final int[] DEFAULT_CODES = { 0x72, 0x73, 0x74, 0x71, 0x2C };
    /** How many of DEFAULT_CODES are coloured buttons; the rest are listed under "Other buttons". */
    private static final int COLOURED = 4;

    private KeyBindings() { }

    /** The same four on Android TV, as its own key codes. */
    private static final int[] ANDROID_DEFAULT_CODES = { KeyEvent.KEYCODE_PROG_RED,
            KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE };

    static int[] defaults(Context c) {
        return Platform.isFireTv(c) ? DEFAULT_CODES : ANDROID_DEFAULT_CODES;
    }

    /**
     * A button that has to keep doing what it does: Select, the arrows and Exit/Back (CEC
     * 0x0D) on Fire TV; on Android TV also Home, volume, power and Input.
     */
    static boolean reserved(Context c, int code) {
        if (Platform.isFireTv(c)) return code <= 0x08 || code == 0x0D;
        switch (code) {
            case KeyEvent.KEYCODE_UNKNOWN:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_HOME:
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_TV_INPUT:
                return true;
            default:
                return false;
        }
    }

    static boolean isDefault(Context c, int code) {
        for (int d : defaults(c)) if (d == code) return true;
        return false;
    }

    /** Whether any button has a job (Android TV asks for the keys only then). */
    static boolean anyBound(Context c) {
        for (int d : defaults(c)) if (!OFF.equals(actionFor(c, d))) return true;
        for (int code : Prefs.tvCecList(c)) if (!OFF.equals(actionFor(c, code))) return true;
        return false;
    }

    /** Where a coloured button's (or Exit's) choice was kept before buttons were stored by CEC code, or -1. */
    static int legacyKey(int cec) {
        switch (cec) {
            case 0x72: return KeyEvent.KEYCODE_PROG_RED;
            case 0x73: return KeyEvent.KEYCODE_PROG_GREEN;
            case 0x74: return KeyEvent.KEYCODE_PROG_YELLOW;
            case 0x71: return KeyEvent.KEYCODE_PROG_BLUE;
            case 0x2C: return KeyEvent.KEYCODE_CLEAR;
            default: return -1;
        }
    }

    /** Android TV: a key code's name, in words where there are some. */
    private static String androidName(Context c, int code) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            return c.getString(R.string.keys_number, code - KeyEvent.KEYCODE_0);
        }
        switch (code) {
            case KeyEvent.KEYCODE_PROG_RED: return c.getString(R.string.keys_red);
            case KeyEvent.KEYCODE_PROG_GREEN: return c.getString(R.string.keys_green);
            case KeyEvent.KEYCODE_PROG_YELLOW: return c.getString(R.string.keys_yellow);
            case KeyEvent.KEYCODE_PROG_BLUE: return c.getString(R.string.keys_blue);
            case KeyEvent.KEYCODE_MENU: return c.getString(R.string.kn_menu);
            case KeyEvent.KEYCODE_CHANNEL_UP: return c.getString(R.string.kn_ch_up);
            case KeyEvent.KEYCODE_CHANNEL_DOWN: return c.getString(R.string.kn_ch_down);
            case KeyEvent.KEYCODE_LAST_CHANNEL: return c.getString(R.string.kn_prev_ch);
            case KeyEvent.KEYCODE_INFO: return c.getString(R.string.kn_info);
            case KeyEvent.KEYCODE_GUIDE: return c.getString(R.string.kn_guide);
            case KeyEvent.KEYCODE_CAPTIONS: return c.getString(R.string.kn_subtitles);
            case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: return c.getString(R.string.kn_play);
            case KeyEvent.KEYCODE_MEDIA_PAUSE: return c.getString(R.string.kn_pause);
            case KeyEvent.KEYCODE_MEDIA_STOP: return c.getString(R.string.kn_stop);
            case KeyEvent.KEYCODE_MEDIA_REWIND: return c.getString(R.string.kn_rewind);
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD: return c.getString(R.string.kn_ffwd);
            case KeyEvent.KEYCODE_MEDIA_RECORD: return c.getString(R.string.kn_record);
            case KeyEvent.KEYCODE_MEDIA_NEXT: return c.getString(R.string.kn_next);
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS: return c.getString(R.string.kn_previous);
            default:
                return KeyEvent.keyCodeToString(code).replace("KEYCODE_", "").replace('_', ' ');
        }
    }

    /** The CEC "user control" names, for the buttons a remote is likely to have. */
    static String nameOf(Context c, int cec) {
        if (!Platform.isFireTv(c)) return androidName(c, cec);
        if (cec >= 0x20 && cec <= 0x29) return c.getString(R.string.keys_number, cec - 0x20);
        switch (cec) {
            case 0x72: return c.getString(R.string.keys_red);
            case 0x73: return c.getString(R.string.keys_green);
            case 0x74: return c.getString(R.string.keys_yellow);
            case 0x71: return c.getString(R.string.keys_blue);
            case 0x75: return c.getString(R.string.kn_f5);
            case 0x76: return c.getString(R.string.kn_data);
            case 0x2C: return c.getString(R.string.kn_exit);
            case 0x09: return c.getString(R.string.kn_menu);
            case 0x0A: return c.getString(R.string.kn_setup);
            case 0x0B: return c.getString(R.string.kn_contents);
            case 0x0C: return c.getString(R.string.kn_favourites);
            case 0x10: return c.getString(R.string.kn_media_top);
            case 0x11: return c.getString(R.string.kn_media_menu);
            case 0x2A: return c.getString(R.string.kn_dot);
            case 0x2B: return c.getString(R.string.kn_enter);
            case 0x2F: return c.getString(R.string.kn_next_fav);
            case 0x30: return c.getString(R.string.kn_ch_up);
            case 0x31: return c.getString(R.string.kn_ch_down);
            case 0x32: return c.getString(R.string.kn_prev_ch);
            case 0x33: return c.getString(R.string.kn_sound);
            case 0x34: return c.getString(R.string.kn_source);
            case 0x35: return c.getString(R.string.kn_info);
            case 0x36: return c.getString(R.string.kn_help);
            case 0x37: return c.getString(R.string.kn_page_up);
            case 0x38: return c.getString(R.string.kn_page_down);
            case 0x40: return c.getString(R.string.kn_power);
            case 0x41: return c.getString(R.string.kn_vol_up);
            case 0x42: return c.getString(R.string.kn_vol_down);
            case 0x43: return c.getString(R.string.kn_mute);
            case 0x44: return c.getString(R.string.kn_play);
            case 0x45: return c.getString(R.string.kn_stop);
            case 0x46: return c.getString(R.string.kn_pause);
            case 0x47: return c.getString(R.string.kn_record);
            case 0x48: return c.getString(R.string.kn_rewind);
            case 0x49: return c.getString(R.string.kn_ffwd);
            case 0x4A: return c.getString(R.string.kn_eject);
            case 0x4B: return c.getString(R.string.kn_next);
            case 0x4C: return c.getString(R.string.kn_previous);
            case 0x50: return c.getString(R.string.kn_angle);
            case 0x51: return c.getString(R.string.kn_subtitles);
            case 0x52: return c.getString(R.string.kn_vod);
            case 0x53: return c.getString(R.string.kn_guide);
            case 0x54: return c.getString(R.string.kn_timer);
            case 0x55: return c.getString(R.string.kn_init);
            case 0x56: return c.getString(R.string.kn_bcast);
            case 0x57: return c.getString(R.string.kn_sound_pres);
            default: return c.getString(R.string.keys_button_hex,
                    Integer.toHexString(cec).toUpperCase(java.util.Locale.US));
        }
    }

    /** What a button is bound to; Red is Home until changed. */
    static String actionFor(Context c, int cec) {
        return Prefs.tvCec(c, cec);
    }

    static String label(Context c, String action) {
        if (action == null || OFF.equals(action)) return c.getString(R.string.keys_off);
        if (HOME.equals(action)) return "Home";
        if (CHANNELS.equals(action)) return "Canali TV";
        if (SETTINGS.equals(action)) return c.getString(R.string.keys_settings);
        if (action.startsWith(CHANNEL)) {
            String id = action.substring(CHANNEL.length());
            List<String[]> all = ChannelsPanel.searchable(c);
            for (int i = 0; i < all.size(); i++) if (all.get(i)[0].equals(id)) return all.get(i)[1];
            // Its app is gone or switched off: nothing will open until it is back.
            return c.getString(R.string.keys_channel_gone);
        }
        if (action.startsWith(APP)) {
            String pkg = action.substring(APP.length());
            try {
                PackageManager pm = c.getPackageManager();
                return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            } catch (Throwable t) {
                return pkg;
            }
        }
        return c.getString(R.string.keys_off);
    }

    /** Do what a button is bound to. {@code svc} is for the Home action; it may be null. */
    static void run(Context c, AccessibilityService svc, String action) {
        if (action == null || OFF.equals(action)) return;
        if (HOME.equals(action)) {
            if (svc != null) svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            return;
        }
        if (CHANNELS.equals(action) || SETTINGS.equals(action)) {
            Intent i = new Intent(c, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_NO_ANIMATION);
            i.putExtra(MainActivity.EXTRA_OPEN, action);
            try { c.startActivity(i); } catch (Throwable ignored) { }
            return;
        }
        if (action.startsWith(CHANNEL)) {
            // Only a channel whose app is installed and on is found, so nothing else is tried.
            ChannelsPanel.openById(c, action.substring(CHANNEL.length()));
            return;
        }
        if (action.startsWith(APP)) {
            try {
                Intent f = c.getPackageManager().getLaunchIntentForPackage(action.substring(APP.length()));
                if (f != null) {
                    f.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    c.startActivity(f);
                }
            } catch (Throwable ignored) { }
        }
    }

    // ---------------------------------------------------------------- learning a button

    /** Wants the next button pressed on the TV's remote instead of the binding doing its job. */
    interface Learner {
        void onKey(int cec);
    }

    private static Learner learner;     // main thread

    static void setLearner(Learner l) {
        learner = l;
        HomeRedirectService.updateKeyFilter();
    }

    static Learner learner() { return learner; }

    // ---------------------------------------------------------------- the settings pages

    static View build(final Context c, final SettingsPanel.Host host) {
        final Panel p = new Panel(c, c.getString(R.string.sys_tv_remote), null, Panel.SHEET);
        // Android TV sees the buttons through the accessibility service, so it has to be on.
        if (!Platform.isFireTv(c) && !SetupPanel.serviceEnabled(c)) {
            p.addNote(c.getString(R.string.keys_need_service));
        }
        p.addHeader(c.getString(R.string.keys_header_coloured));
        int[] always = defaults(c);
        for (int i = 0; i < always.length; i++) {
            if (i == COLOURED) p.addHeader(c.getString(R.string.keys_header_other));
            addButton(c, host, p, always[i]);
        }
        List<Integer> learned = new ArrayList<Integer>(Prefs.tvCecList(c));
        Collections.sort(learned);
        if (always.length == COLOURED && !learned.isEmpty()) {
            p.addHeader(c.getString(R.string.keys_header_other));
        }
        for (int i = 0; i < learned.size(); i++) addButton(c, host, p, learned.get(i));
        p.addRow(c.getString(R.string.keys_add), "", new Runnable() {
            public void run() { host.showPanel(buildLearn(c, host)); }
        }).opens().setHelp(c.getString(R.string.keys_add_help));
        p.addNote(Platform.text(c, R.string.keys_note));
        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    private static void addButton(final Context c, final SettingsPanel.Host host, Panel p,
            final int cec) {
        p.addRow(nameOf(c, cec), label(c, actionFor(c, cec)), new Runnable() {
            public void run() { host.showPanel(buildChoose(c, host, cec)); }
        }).opens().setHelp(Platform.text(c, R.string.keys_row_help));
    }

    /**
     * Waits for a button on the TV's remote, then offers what it should do. What it is waiting
     * for, and what went wrong, is written in the page below the title, not in a row.
     */
    private static View buildLearn(final Context c, final SettingsPanel.Host host) {
        final Panel p = new Panel(c, c.getString(R.string.keys_learn_title), null, Panel.SHEET);
        p.addText(c.getString(R.string.keys_learn_press));
        final TextView status = p.addText(c.getString(R.string.keys_learn_waiting));
        p.addText(Platform.text(c, R.string.keys_learn_note));
        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        final KeyBindings.Learner learn = new KeyBindings.Learner() {
            public void onKey(int cec) {
                if (reserved(c, cec)) {
                    status.setText(c.getString(R.string.keys_learn_reserved, nameOf(c, cec)));
                    return;
                }
                if (!isDefault(c, cec)) Prefs.addTvCec(c, cec);
                // The list is built again so that it shows the new button, with its choices on top.
                host.closePanel();
                host.closePanel();
                host.showPanel(build(c, host));
                host.showPanel(buildChoose(c, host, cec));
            }
        };
        p.root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) { setLearner(learn); }
            public void onViewDetachedFromWindow(View v) {
                if (learner == learn) setLearner(null);
            }
        });
        return p.root;
    }

    private static View buildChoose(final Context c, final SettingsPanel.Host host, final int cec) {
        final Panel p = new Panel(c, c.getString(R.string.keys_button_title, nameOf(c, cec)), null, Panel.SHEET);
        String cur = actionFor(c, cec);
        addChoice(c, host, p, cec, cur, OFF, c.getString(R.string.keys_off));
        addChoice(c, host, p, cec, cur, HOME, "Home");
        addChoice(c, host, p, cec, cur, CHANNELS, "Canali TV");
        addChoice(c, host, p, cec, cur, SETTINGS, c.getString(R.string.keys_settings));
        p.addRow(c.getString(R.string.keys_channel), cur.startsWith(CHANNEL) ? label(c, cur) : "",
                new Runnable() {
            public void run() { host.showPanel(buildChannels(c, host, cec)); }
        }).opens();
        p.addRow(c.getString(R.string.keys_app), cur.startsWith(APP) ? label(c, cur) : "",
                new Runnable() {
            public void run() { host.showPanel(buildApps(c, host, cec)); }
        }).opens();
        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    private static void addChoice(final Context c, final SettingsPanel.Host host, Panel p,
            final int cec, String cur, final String action, String title) {
        p.addRow(title, action.equals(cur) ? c.getString(R.string.keys_in_use) : "", new Runnable() {
            public void run() {
                set(c, cec, action);
                host.closePanel();
                host.closePanel();
                host.showPanel(build(c, host));
            }
        });
    }

    private static View buildApps(final Context c, final SettingsPanel.Host host, final int cec) {
        final Panel p = new Panel(c, c.getString(R.string.keys_app_title, nameOf(c, cec)), null, Panel.SHEET);
        List<AppModel.Item> all = AppModel.allItems();
        String cur = actionFor(c, cec);
        for (int i = 0; i < all.size(); i++) {
            final AppModel.Item it = all.get(i);
            if (it.type != AppModel.TYPE_APP || it.pkg == null) continue;
            final String action = APP + it.pkg;
            p.addRow(it.label, action.equals(cur) ? c.getString(R.string.keys_in_use) : "", new Runnable() {
                public void run() {
                    set(c, cec, action);
                    host.closePanel();
                    host.closePanel();
                    host.closePanel();
                    host.showPanel(build(c, host));
                }
            });
        }
        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    /**
     * The channels of the Canali TV page, under the name of their tab. Only those whose app is
     * installed and on are listed (ChannelsPanel.searchable), so a button is never bound to a
     * channel that cannot open.
     */
    private static View buildChannels(final Context c, final SettingsPanel.Host host, final int cec) {
        final Panel p = new Panel(c, c.getString(R.string.keys_channel_title, nameOf(c, cec)),
                null, Panel.SHEET);
        List<String[]> all = ChannelsPanel.searchable(c);
        String cur = actionFor(c, cec);
        String group = null;
        for (int i = 0; i < all.size(); i++) {
            String[] ch = all.get(i);
            if (!ch[2].equals(group)) {
                group = ch[2];
                p.addHeader(group);
            }
            final String action = CHANNEL + ch[0];
            p.addRow(ch[1], action.equals(cur) ? c.getString(R.string.keys_in_use) : "", new Runnable() {
                public void run() {
                    set(c, cec, action);
                    host.closePanel();
                    host.closePanel();
                    host.closePanel();
                    host.showPanel(build(c, host));
                }
            });
        }
        p.addRow(c.getString(R.string.home_back), "", new Runnable() {
            public void run() { host.closePanel(); }
        });
        return p.root;
    }

    /** Off on a button that was added takes it off the list again; the always-listed stay. */
    private static void set(Context c, int cec, String action) {
        Prefs.setTvCec(c, cec, action);
        if (OFF.equals(action) && !isDefault(c, cec)) Prefs.removeTvCec(c, cec);
        HomeRedirectService.updateKeyFilter();
    }
}
