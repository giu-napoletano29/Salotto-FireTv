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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android TV: CH+ and CH- in TCL's TV app. In the EU its firmware gives those buttons to the
 * source switch and the app cannot be changed, so while it is in front Salotto takes them and
 * opens the next or previous channel itself.
 *
 * The channels come from Android's TV database (needs READ_TV_LISTINGS). Which one is on is not
 * something Android tells another app: it is taken from the TV app's "onTune" log line, read
 * once when the app comes up and again on a press, only the lines since the last read. Nothing
 * follows the log in between.
 */
final class ChannelKeys {

    static final String TV_APP = "com.tcl.tv";

    private static final String TAG = "Homestead";
    private static final String PERM = "android.permission.READ_TV_LISTINGS";
    private static final String TUNE = "onTune: channelUri=content://android.media.tv/";
    /** Presses this close to one of ours trust what we opened, without reading the log. */
    private static final long TRUST_MS = 4000L;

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

    // Main thread only.
    private static ExecutorService worker;
    private static boolean front;
    private static int held;

    // Worker only.
    private static long current = NONE;
    private static boolean away;
    private static long readFrom;
    private static long steppedAt;

    private ChannelKeys() { }

    /** Main thread: TCL's TV app came to the front, or another screen took its place. */
    static void onFront(Context context, boolean tvApp) {
        if (front == tvApp) return;
        front = tvApp;
        HomeRedirectService.updateKeyFilter();
        if (!front) return;
        final Context c = context.getApplicationContext();
        run(new Runnable() {
            public void run() {
                channels = load(c);
                if (channels.isEmpty()) return;
                sync(c);
                new Handler(Looper.getMainLooper()).post(new Runnable() {
                    public void run() { HomeRedirectService.updateKeyFilter(); }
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
        final int dir = code == KeyEvent.KEYCODE_CHANNEL_UP ? 1 : -1;
        run(new Runnable() {
            public void run() { step(c, dir); }
        });
        return true;
    }

    private static void run(Runnable r) {
        if (worker == null) worker = Executors.newSingleThreadExecutor();
        worker.execute(r);
    }

    /** Worker. One thread, so quick presses step one after another. */
    private static void step(Context c, int dir) {
        if (SystemClock.elapsedRealtime() - steppedAt > TRUST_MS) sync(c);
        // Back from another source: first return to the channel that was on.
        long target = next(channels, current, away ? 0 : dir);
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
        Log.i(TAG, "channel keys: " + (dir > 0 ? "up" : "down") + " from " + current + " to " + target);
        current = target;
        away = false;
        steppedAt = SystemClock.elapsedRealtime();
        store(c).edit().putLong("last", current).apply();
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
        try {
            // No selection: Android refuses one from an app that is not part of the system.
            q = c.getContentResolver().query(TvContract.Channels.CONTENT_URI,
                    new String[]{ "_id", "input_id", "display_number", "browsable" },
                    null, null, null);
            while (q != null && q.moveToNext()) {
                rows++;
                String input = q.getString(1);
                // Apps keep rows of their own here (home screen recommendations): not channels.
                if (!AppModel.isHardwareInputId(input)) continue;
                out.add(new Channel(q.getLong(0), input, q.getString(2), q.getInt(3) != 0));
            }
        } catch (Throwable t) {
            Log.w(TAG, "channel keys: the channel list could not be read: " + t);
        } finally {
            if (q != null) q.close();
        }
        Log.i(TAG, "channel keys: " + out.size() + " tuner channels, " + rows + " rows");
        return out;
    }

    /** Worker: what the TV app has tuned since the last look. */
    private static void sync(Context c) {
        if (current == NONE) current = store(c).getLong("last", NONE);
        long began = System.currentTimeMillis();
        List<String> cmd = new ArrayList<String>();
        Collections.addAll(cmd, "logcat", "-d", "-b", "main", "-b", "system", "-v", "brief");
        if (readFrom > 0) {
            cmd.add("-t");
            cmd.add(String.format(Locale.US, "%d.%03d", readFrom / 1000, readFrom % 1000));
        }
        Seen seen = new Seen();
        java.lang.Process p = null;
        try {
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String s;
            while ((s = r.readLine()) != null) seen.add(s);
            readFrom = began - 1000L;
        } catch (Throwable t) {
            Log.w(TAG, "channel keys: the log could not be read: " + t);
        } finally {
            if (p != null) p.destroy();
        }
        away = seen.last == AWAY || (seen.last == NONE && away);
        if (seen.channel >= 0) {
            current = seen.channel;
            store(c).edit().putLong("last", current).apply();
        }
        // The line's tag is worth knowing: a reader could then ask logcat for that tag alone.
        Log.i(TAG, "channel keys: log read in " + (System.currentTimeMillis() - began) + "ms, "
                + (seen.last == NONE ? "no new tune, channel " + current
                        : (seen.last == AWAY ? "on another input" : "tuned " + seen.last)
                                + " (" + tagOf(seen.line) + ")"));
    }

    // ---------------------------------------------------------------- no Android below here

    /** What a stretch of log says: the last thing tuned, and the last channel before or at it. */
    static final class Seen {
        long last = NONE;
        long channel = NONE;
        String line;

        void add(String s) {
            long t = tuned(s);
            if (t == NONE) return;
            last = t;
            if (t >= 0) channel = t;
            line = s;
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

    /** "I/SomeTag ( 123): text" gives "SomeTag". */
    static String tagOf(String line) {
        int a = line.indexOf('/'), b = line.indexOf('(', a + 1);
        return a != 1 || b < 0 ? "?" : line.substring(a + 1, b).trim();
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
