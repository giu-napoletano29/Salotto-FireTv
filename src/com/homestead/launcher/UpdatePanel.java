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
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.TextView;
import android.widget.Toast;

/**
 * The "an update is available" panel. Shows the new version and its notes, and offers to
 * install it, defer it, or skip that version for good. Install work is handed to
 * UpdateInstaller; this panel only reflects its progress in a status row.
 */
public final class UpdatePanel {

    private static final int OK = 0xFFA7D28F;
    private static final int AMBER = 0xFFE8C468;
    private static final int BAD = 0xFFE89A8A;
    private static final int MUTE = 0xFF8FA3B8;

    private UpdatePanel() { }

    public static View build(final Context c, final SettingsPanel.Host host,
                             final UpdateChecker.Update u) {
        String installed = UpdateChecker.installedVersionName(c);
        final Panel p = new Panel(c, c.getString(R.string.up_title),
                "Salotto " + installed + "  →  " + u.versionName);

        String notes = u.notes != null ? u.notes.trim() : "";
        if (notes.length() == 0) notes = c.getString(R.string.up_see_page);
        if (notes.length() > 1200) notes = notes.substring(0, 1200) + "…";

        // Install first so it is in view with focus; the release notes follow it.
        p.addHeader(c.getString(R.string.up_install_header));
        final Panel.Row status = p.addStatus(c.getString(R.string.ui_status));
        status.setValue(c.getString(R.string.up_ready));
        status.cell.setFocusable(false);
        status.setValueColor(MUTE);
        final TextView message = p.addNote("");
        message.setVisibility(View.GONE);

        final boolean[] running = { false };
        // While the system installer is open. A successful install replaces the app and ends
        // this process, so getting the window back afterwards means nothing was installed.
        final boolean[] inInstaller = { false };
        final boolean[] leftWindow = { false };
        p.root.getViewTreeObserver().addOnWindowFocusChangeListener(
                new ViewTreeObserver.OnWindowFocusChangeListener() {
            public void onWindowFocusChanged(boolean hasFocus) {
                if (!inInstaller[0]) return;
                if (!hasFocus) { leftWindow[0] = true; return; }
                if (!leftWindow[0]) return;
                inInstaller[0] = false;
                running[0] = false;
                status.setValue(c.getString(R.string.up_not_installed));
                status.setValueColor(AMBER);
                show(message, c.getString(R.string.up_closed));
            }
        });

        final Panel.Row install = p.addRow(c.getString(R.string.up_install_now), "", new Runnable() {
            public void run() {
                if (running[0]) return;
                running[0] = true;
                message.setVisibility(View.GONE);
                status.setValue(c.getString(R.string.up_starting));
                status.setValueColor(AMBER);
                UpdateInstaller.downloadAndInstall(c, u, new UpdateInstaller.Progress() {
                    public void onProgress(int pct) {
                        status.setValue(pct < 0 ? c.getString(R.string.up_downloading) : c.getString(R.string.up_downloading_pct, pct));
                        status.setValueColor(AMBER);
                    }
                    public void onStatus(String s) {
                        status.setValue(s + "…");
                        status.setValueColor(AMBER);
                    }
                    public void onInstallerOpened() {
                        inInstaller[0] = true;
                        leftWindow[0] = false;
                        status.setValue(c.getString(R.string.up_in_installer));
                        status.setValueColor(AMBER);
                    }
                    public void onNotAllowed() {
                        running[0] = false;
                        status.setValue(c.getString(R.string.up_needs_permission));
                        status.setValueColor(AMBER);
                        show(message, Platform.text(c, R.string.up_permission_help));
                    }
                    public void onDone(boolean ok, String text) {
                        running[0] = false;
                        inInstaller[0] = false;
                        status.setValue(ok ? c.getString(R.string.st_done) : c.getString(R.string.up_failed));
                        status.setValueColor(ok ? OK : BAD);
                        show(message, text);
                    }
                });
            }
        });

        p.addRow(c.getString(R.string.ui_later), "", new Runnable() {
            public void run() { host.closePanel(); }
        });

        p.addRow(c.getString(R.string.up_skip), "", new Runnable() {
            public void run() {
                Prefs.setSkippedVersion(c, u.versionName);
                host.closePanel();
            }
        });

        p.addSectionHelp(c.getString(R.string.up_help));

        p.addHeader(c.getString(R.string.up_whats_new));
        p.addText(notes);

        final View first = install.cell;
        p.root.post(new Runnable() { public void run() { first.requestFocus(); } });
        return p.root;
    }

    private static void show(TextView note, String text) {
        note.setText(text);
        note.setVisibility(View.VISIBLE);
    }

    /**
     * The manual "Check for updates" action from Settings. Runs a forced check, then either
     * opens the update panel or updates the row's value in place.
     */
    static void checkNow(final Context c, final SettingsPanel.Host host, final Panel.Row row) {
        row.setValue(c.getString(R.string.update_checking));
        row.setValueColor(AMBER);
        UpdateChecker.check(c, true, new UpdateChecker.Callback() {
            public void onResult(UpdateChecker.Update u, String error) {
                if (u != null) {
                    row.setValue(c.getString(R.string.update_available, u.versionName));
                    row.setValueColor(AMBER);
                    host.showPanel(build(c, host, u));
                } else if (error != null) {
                    boolean none = UpdateChecker.NO_RELEASE.equals(error);
                    row.setValue(c.getString(none ? R.string.update_none_yet
                            : R.string.update_unavailable));
                    row.setValueColor(MUTE);
                    if (!none) Toast.makeText(c, error, Toast.LENGTH_LONG).show();
                } else {
                    row.setValue(c.getString(R.string.update_up_to_date));
                    row.setValueColor(OK);
                }
            }
        });
    }
}
