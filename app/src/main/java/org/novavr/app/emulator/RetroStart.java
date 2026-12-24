/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator;

import android.annotation.SuppressLint;
import com.swordfish.libretrodroid.GLRetroShader;
import com.swordfish.libretrodroid.LibretroDroid;
import com.swordfish.libretrodroid.Variable;
import java.util.Collections;

/** In Java, because LibretroDroid hides its shader description from Kotlin. */
@SuppressLint("RestrictedApi")
final class RetroStart {
    private RetroStart() {}

    static void create(String core, String systemDir, String savesDir, Variable[] options, float refreshRate) {
        LibretroDroid.create(
            3, core, systemDir, savesDir, options,
            new GLRetroShader(LibretroDroid.SHADER_SHARP, Collections.emptyMap()),
            refreshRate, true, false, false, false, null, "en");
    }
}
