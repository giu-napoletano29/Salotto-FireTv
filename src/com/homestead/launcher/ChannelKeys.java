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

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.media.tv.TvContract;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.KeyEvent;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android TV: CH+ and CH- in TCL's TV app. In the EU its firmware gives those buttons to the
 * source switch and the app cannot be changed, so while it is in front Salotto takes them and
 * opens the next or previous channel itself.
 *
 * The channels come from Android's TV database (needs READ_TV_LISTINGS). Which one is on is not
 * something Android tells another app: it is taken from the "onTune" line that TCL's tuner logs
 * on every change, whether made here, with the digits, from the channel list or the guide. The
 * log holds only seconds of lines on that TV, so it is followed, not read on a press: by tag
 * alone, and only while the TV app is in front. Without the log (READ_LOGS) the buttons are still
 * taken, so they do not switch source, but they say what is missing instead of stepping from a
 * channel that may no longer be on.
 */
final class ChannelKeys {

    static final String TV_APP = "com.tcl.tv";

    private static final String TAG = "Homestead";
    private static final String PERM = "android.permission.READ_TV_LISTINGS";
    private static final String TUNE = "onTune: channelUri=content://android.media.tv/";
    /** The tag TCL's tuner logs its tunes under. */
    private static final String TUNE_TAG = "com.tcl.tvinput.TvInputSession";
    /** How long a channel we asked for may take to show up in the log. */
    private static final long ECHO_MS = 5000L;
    /** Android's "log" group, which READ_LOGS puts a process in. */
    private static final String LOG_GID = "1007";

    static final long NONE = -1L;
    /** The last thing tuned was an HDMI or other input, not a channel. */
    static final long AWAY = -2L;

    static final class Channel {
        final long id;
        final String input;
        final int major, minor;
        final boolean browsable;

        Channel(long id, String input, String number, boolean browsable) {
            this.id = id;
            this.input = input;
            this.browsable = browsable;
            int[] n = parseNumber(number);
            this.major = n[0];
            this.minor = n[1];
        }
    }

    private static volatile List<Channel> channels = Collections.<Channel>emptyList();

    /** One thread: presses and log lines are handled one after another. */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    // Main thread only.
    private static boolean front;
    private static int held;
    private static Follower follower;

    // Worker only.
    private static final Now NOW = new Now();

    private ChannelKeys() { }

    /** Main thread: TCL's TV app came to the front, or another screen took its place. */
    static void onFront(Context context, boolean tvApp) {
        if (front == tvApp) return;
        front = tvApp;
        HomeRedirectService.updateKeyFilter();
        if (!front) {
            if (follower != null) follower.end();
            follower = null;
            return;
        }
        final Context c = context.getApplicationContext();
        WORKER.execute(new Runnable() {
            public void run() {
                channels = load(c);
                if (channels.isEmpty()) return;
                final int blind = blind(c);
                if (blind != 0) Log.w(TAG, "channel keys: " + c.getString(blind));
                if (NOW.channel == NONE) NOW.channel = store(c).getLong("last", NONE);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() {
                        if (!front) return;
                        HomeRedirectService.updateKeyFilter();
                        if (blind == 0 && (follower == null || !follower.isAlive())) {
                            follower = new Follower(c);
                            follower.start();
                        }
                    }
                });
            }
        });
    }

    /** True while the two buttons are to be taken. */
    static boolean wanted() {
        return front && !channels.isEmpty();
    }

    /**
     * Main thread, from the service's key filter. @param covered something of ours is on top of
     * the TV app. @return true when the press is ours, false to leave the button as the TV has it.
     */
    static boolean onKey(Context context, KeyEvent e, boolean covered) {
        final int code = e.getKeyCode();
        if (code != KeyEvent.KEYCODE_CHANNEL_UP && code != KeyEvent.KEYCODE_CHANNEL_DOWN) {
            return false;
        }
        // Whoever took the press takes its repeats and its release.
        if (e.getAction() == KeyEvent.ACTION_UP) {
            boolean mine = held == code;
            if (mine) held = 0;
            return mine;
        }
        if (e.getRepeatCount() > 0) return held == code;
        if (covered || !wanted()) return false;
        held = code;
        final Context c = context.getApplicationContext();
        int blind = blind(c);
        if (blind != 0) {
            Toast.makeText(context, blind, Toast.LENGTH_LONG).show();
            return true;
        }
        final int dir = code == KeyEvent.KEYCODE_CHANNEL_UP ? 1 : -1;
        WORKER.execute(new Runnable() {
            public void run() { step(c, dir); }
        });
        return true;
    }

    /**
     * Why the channel that is on cannot be followed, as a message, or 0 when it can. A grant
     * reaches a process only when it starts, so a granted permission is not enough.
     */
    private static int blind(Context c) {
        if (!HomeKeyWatcher.permitted(c)) return R.string.ch_need_logs;
        return inLogGroup() ? 0 : R.string.ch_need_restart;
    }

    /** True when this process may read the whole log (group "log"), or if that cannot be told. */
    private static boolean inLogGroup() {
        try {
            BufferedReader r = new BufferedReader(new FileReader("/proc/self/status"));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    if (line.startsWith("Groups:")) return hasGroup(line, LOG_GID);
                }
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            Log.w(TAG, "channel keys: the process groups could not be read: " + t);
        }
        return true;
    }

    /** Worker, so quick presses step one after another. */
    private static void step(Context c, int dir) {
        // Back from another source: first return to the channel that was on.
        long target = next(channels, NOW.channel, NOW.away ? 0 : dir);
        if (target == NONE) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(TvContract.buildChannelUri(target), TvContract.Channels.CONTENT_ITEM_TYPE);
            i.setPackage(TV_APP);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Throwable t) {
            Log.w(TAG, "channel keys: channel " + target + " could not be opened: " + t);
            return;
        }
        Log.i(TAG, "channel keys: " + (dir > 0 ? "up" : "down") + " from " + NOW.channel + " to " + target);
        NOW.asked(target, SystemClock.elapsedRealtime());
        store(c).edit().putLong("last", target).apply();
    }

    /** Worker: the log says something was tuned. */
    private static void heard(Context c, long tune) {
        if (!NOW.heard(tune, SystemClock.elapsedRealtime())) return;
        if (tune == AWAY) {
            Log.i(TAG, "channel keys: on another input");
            return;
        }
        Log.i(TAG, "channel keys: now on " + tune);
        store(c).edit().putLong("last", tune).apply();
    }

    /**
     * Reads the tuner's log lines as they come, starting with those still in the buffer, so a
     * change made just before the TV app came back is not missed.
     */
    private static final class Follower extends Thread {
        private final Context c;
        private volatile boolean ended;
        private volatile java.lang.Process proc;

        Follower(Context c) {
            super("channel-keys-log");
            this.c = c;
        }

        @Override
        public void run() {
            try {
                // -s with one tag: logcat drops every other line without formatting it.
                proc = new ProcessBuilder("logcat", "-b", "main", "-v", "brief", "-s",
                        TUNE_TAG + ":I").redirectErrorStream(true).start();
                if (ended) return;
                BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                String line;
                while (!ended && (line = r.readLine()) != null) {
                    final long tune = tuned(line);
                    if (tune == NONE) continue;
                    WORKER.execute(new Runnable() {
                        public void run() { heard(c, tune); }
                    });
                }
                if (!ended) Log.w(TAG, "channel keys: the log reader stopped by itself");
            } catch (Throwable t) {
                if (!ended) Log.w(TAG, "channel keys: the log could not be followed: " + t);
            } finally {
                java.lang.Process p = proc;
                if (p != null) p.destroy();
            }
        }

        void end() {
            ended = true;
            java.lang.Process p = proc;
            if (p != null) p.destroy();
        }
    }

    private static SharedPreferences store(Context c) {
        return c.getSharedPreferences("channel_keys", Context.MODE_PRIVATE);
    }

    /** Worker: the tuner's channels, empty without the permission or when the TV gives none. */
    private static List<Channel> load(Context c) {
        List<Channel> out = new ArrayList<Channel>();
        if (c.checkPermission(PERM, android.os.Process.myPid(), android.os.Process.myUid())
                != PackageManager.PERMISSION_GRANTED) {
            Log.i(TAG, "channel keys: off, READ_TV_LISTINGS is not granted");
            return out;
        }
        Cursor q = null;
        int rows = 0;
        List<String> skipped = new ArrayList<String>();
        try {
            // No selection: Android refuses one from an app that is not part of the system.
            q = c.getContentResolver().query(TvContract.Channels.CONTENT_URI,
                    new String[]{ "_id", "input_id", "display_number", "browsable" },
                    null, null, null);
            while (q != null && q.moveToNext()) {
                rows++;
                String input = q.getString(1);
                // Apps keep rows of their own here (home screen recommendations): not channels.
                if (!AppModel.isHardwareInputId(input)) {
                    skipped.add(String.valueOf(input));
                    continue;
                }
                out.add(new Channel(q.getLong(0), input, q.getString(2), q.getInt(3) != 0));
            }
        } catch (Throwable t) {
            Log.w(TAG, "channel keys: the channel list could not be read: " + t);
        } finally {
            if (q != null) q.close();
        }
        Log.i(TAG, "channel keys: " + out.size() + " tuner channels, " + rows + " rows"
                + (skipped.isEmpty() ? "" : ", left out as not the tuner's: " + skipped));
        return out;
    }

    // ---------------------------------------------------------------- no Android below here

    /**
     * Which channel is on. What we ask for counts at once, so that a second press steps on from
     * it; the log then repeats our own requests, late, and those must not take us back.
     */
    static final class Now {
        long channel = NONE;
        boolean away;
        private final List<Long> asked = new ArrayList<Long>();
        private long askedAt;
        private long echoed = NONE;

        void asked(long target, long at) {
            channel = target;
            away = false;
            asked.add(target);
            askedAt = at;
        }

        /** @return true when this changed what is on. */
        boolean heard(long tune, long at) {
            if (at - askedAt > ECHO_MS) {
                asked.clear();
                echoed = NONE;
            }
            int i = asked.indexOf(tune);
            if (i >= 0) {
                // Ours arriving; anything asked before it was overtaken.
                asked.subList(0, i + 1).clear();
                echoed = tune;
                return false;
            }
            if (tune == echoed && !asked.isEmpty()) return false;   // logged twice
            asked.clear();
            echoed = NONE;
            if (tune == AWAY) {
                boolean changed = !away;
                away = true;
                return changed;
            }
            boolean changed = tune != channel || away;
            channel = tune;
            away = false;
            return changed;
        }
    }

    /** The channel id of an "onTune" log line, {@link #AWAY} for another input, else NONE. */
    static long tuned(String line) {
        int p = line.indexOf(TUNE);
        if (p < 0) return NONE;
        p += TUNE.length();
        if (line.startsWith("passthrough/", p)) return AWAY;
        if (!line.startsWith("channel/", p)) return NONE;
        p += "channel/".length();
        int e = p;
        while (e < line.length() && Character.isDigit(line.charAt(e))) e++;
        if (e == p || e - p > 18) return NONE;
        return Long.parseLong(line.substring(p, e));
    }

    /** Whether a "Groups:" line of /proc/pid/status lists this group. */
    static boolean hasGroup(String groupsLine, String gid) {
        for (String part : groupsLine.split("\\s+")) if (part.equals(gid)) return true;
        return false;
    }

    /** "50", "5-1" or "5.1" as its two parts; no number sorts last. */
    static int[] parseNumber(String s) {
        int[] n = { Integer.MAX_VALUE, 0 };
        if (s == null) return n;
        int part = 0, value = 0, digits = 0;
        for (int i = 0; i <= s.length(); i++) {
            char ch = i < s.length() ? s.charAt(i) : ' ';
            if (ch >= '0' && ch <= '9' && digits < 9) {
                value = value * 10 + (ch - '0');
                digits++;
            } else if (digits > 0) {
                n[part++] = value;
                value = 0;
                digits = 0;
                if (part == 2) break;
            }
        }
        return n;
    }

    /**
     * The channel {@code dir} steps from {@code current} in number order, round the ends, on the
     * same tuner; 0 steps is the channel itself. Hidden channels are passed over when the TV
     * marks which are shown. An unknown current channel gives the first one. NONE when empty.
     */
    static long next(List<Channel> all, long current, int dir) {
        Channel now = null;
        for (Channel ch : all) if (ch.id == current) now = ch;
        boolean marked = false;
        for (Channel ch : all) if (ch.browsable) marked = true;
        List<Channel> line = new ArrayList<Channel>();
        for (Channel ch : all) {
            if (now != null && !ch.input.equals(now.input)) continue;
            if (marked && !ch.browsable && ch != now) continue;
            line.add(ch);
        }
        if (line.isEmpty()) return NONE;
        Collections.sort(line, new Comparator<Channel>() {
            public int compare(Channel a, Channel b) {
                if (a.major != b.major) return a.major < b.major ? -1 : 1;
                if (a.minor != b.minor) return a.minor < b.minor ? -1 : 1;
                return a.id < b.id ? -1 : a.id > b.id ? 1 : 0;
            }
        });
        if (now == null) return line.get(0).id;
        int n = line.size();
        return line.get(((line.indexOf(now) + dir) % n + n) % n).id;
    }
}
