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

/**
 * Which kind of TV this is, so one APK serves Fire TV and Android TV / Google TV. Only for
 * what differs by wording or by which set of Amazon screens and packages to expect;
 * anything that can be asked for directly (is this package here, does this screen open)
 * is asked for where it is used.
 */
final class Platform {

    private static Boolean fire;

    private Platform() { }

    /** The string for this TV: away from Fire TV, its "_atv" wording where there is one. */
    static String text(Context c, int id, Object... args) {
        if (!isFireTv(c)) {
            int other = c.getResources().getIdentifier(
                    c.getResources().getResourceEntryName(id) + "_atv", "string", c.getPackageName());
            if (other != 0) id = other;
        }
        return args.length == 0 ? c.getString(id) : c.getString(id, args);
    }

    /** A Fire TV: it says so, or Amazon's launcher is on it (switched on or off). */
    static boolean isFireTv(Context c) {
        if (fire == null) {
            fire = c.getPackageManager().hasSystemFeature("amazon.hardware.fire_tv")
                    || Debloat.stateOf(c, AppModel.AMAZON_LAUNCHER) != Debloat.ABSENT;
        }
        return fire;
    }
}
