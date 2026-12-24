/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import org.novavr.app.MainActivity
import org.novavr.app.input.accessibility.VrLauncher
import org.novavr.app.mirror.ScreenMirrorService
import org.novavr.app.mirror.ShareActivity

/** An installed emulator or game. */
class GameApp(val packageName: String, val name: String, val subtitle: String, val icon: Bitmap?)

/** Finds installed emulators and games, and remembers which were played last. */
class GameApps(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("games", Context.MODE_PRIVATE)

    /** Last played first, then emulators, then other games, or [all] apps. Slow: loads icons. */
    fun installed(all: Boolean = false): List<GameApp> {
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != app.packageName && (all || it.packageName in EMULATORS || it.isGame()) }
            .map {
                GameApp(
                    it.packageName,
                    it.loadLabel(pm).toString(),
                    EMULATORS[it.packageName] ?: if (it.isGame()) "Game" else "App",
                    runCatching { it.loadIcon(pm).toBitmap(ICON_PX, ICON_PX) }.getOrNull(),
                )
            }
            .sortedWith(
                compareByDescending<GameApp> { prefs.getLong(it.packageName, 0L) }
                    .thenBy { it.packageName !in EMULATORS }
                    .thenBy { it.name.lowercase() },
            )
    }

    fun played(packageName: String) = prefs.edit { putLong(packageName, System.currentTimeMillis()) }

    /**
     * Opens Android's "which app?" dialog. The chosen app is put right behind
     * it, so that it is the first one offered instead of far down the list.
     * With "Controller shortcuts" on, ShineView answers the dialog itself.
     * @param command typed into the app once it is shown.
     */
    fun choose(activity: Activity, packageName: String?, command: String? = null, onTyped: () -> Unit = {}) {
        val ask = if (ScreenMirrorService.isSupported && ScreenMirrorService.canShowOverlay(activity)) {
            Intent(activity, ShareActivity::class.java)
        } else {
            Intent(activity, MainActivity::class.java).setAction(MainActivity.ACTION_START_GAME)
        }
        ask.putExtra(ShareActivity.EXTRA_PACKAGE, packageName)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        val game = packageName?.let(app.packageManager::getLaunchIntentForPackage)
        if (packageName != null && game != null) {
            VrLauncher.current?.let { launcher ->
                launcher.share(name(packageName)) {
                    if (command != null) {
                        launcher.type(packageName, command + "\n", VrLauncher.FIRST_START_TIMEOUT_MS) { if (it) onTyped() }
                    }
                }
            }
        }
        activity.startActivities(listOfNotNull(game, ask).toTypedArray())
    }

    fun name(packageName: String): String = runCatching {
        val pm = app.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault("the app")

    private fun ApplicationInfo.isGame() = category == ApplicationInfo.CATEGORY_GAME

    companion object {
        private const val ICON_PX = 192
        private const val LEMUROID = "com.swordfish.lemuroid"

        const val TERMUX = "com.termux"

        private val EMULATORS = mapOf(
            TERMUX to "Linux command line",
            LEMUROID to "Retro consoles",
            "gamehub.lite" to "PC games",
            "com.xiaoji.egggame" to "PC games",
            "app.gamenative" to "PC games (Steam)",
            "com.winlator" to "PC games",
            "org.ppsspp.ppsspp" to "PlayStation Portable",
            "org.ppsspp.ppssppgold" to "PlayStation Portable",
            "org.sudachi.sudachi_emu" to "Handheld console",
            "org.citra.citra_emu" to "Nintendo 3DS",
            "io.github.lime3ds.android" to "Nintendo 3DS",
            "org.azahar_emu.azahar" to "Nintendo 3DS",
            "me.magnum.melonds" to "Nintendo DS",
            "org.dolphinemu.dolphinemu" to "GameCube and Wii",
            "com.github.stenzek.duckstation" to "PlayStation",
            "com.retroarch" to "Retro consoles",
            "com.retroarch.aarch64" to "Retro consoles",
            "org.scummvm.scummvm" to "Adventure games",
        )

        /** A screen made for controllers, where the app has a better one than its phone screen. */
        fun controllerScreen(packageName: String?): Intent? = when (packageName) {
            LEMUROID -> Intent(Intent.ACTION_VIEW, Uri.parse("lemuroid://$LEMUROID/open-leanback"))
                .setPackage(LEMUROID).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            else -> null
        }
    }
}
