/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.launcher

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import org.novavr.app.MainActivity
import org.novavr.app.theater.TheaterActivity
import org.novavr.app.ui.theme.NovaVRTheme

/** The phone's home screen, if the user chooses ShineView as home app. */
class HomeActivity : ComponentActivity() {
    /** Counts Home presses while already home: they clear the search. */
    private var homePresses by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        super.onCreate(savedInstanceState)
        val apps = LauncherModel(this)
        setContent {
            NovaVRTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LauncherScreen(
                        model = apps,
                        homePresses = homePresses,
                        onEnterVr = { startActivity(TheaterActivity.intent(this)) },
                        onSettings = { startActivity(Intent(this, MainActivity::class.java)) },
                    )
                }
            }
        }
        if (savedInstanceState == null) backToVr(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!backToVr(intent)) homePresses++
    }

    /**
     * With the phone in the headset, a controller's Home button must not end VR.
     * A second press within [LEAVE_MS] does leave.
     */
    private fun backToVr(intent: Intent): Boolean {
        if (!intent.hasCategory(Intent.CATEGORY_HOME)) return false
        val now = SystemClock.uptimeMillis()
        val fromVr = TheaterActivity.inFront || now - TheaterActivity.leftAt < JUST_LEFT_MS
        if (!fromVr || now - returnedAt < LEAVE_MS) return false
        returnedAt = now
        startActivity(TheaterActivity.intent(this))
        return true
    }

    companion object {
        private const val JUST_LEFT_MS = 700L
        private const val LEAVE_MS = 3_000L
        private var returnedAt = 0L

        fun intent(context: Context) = Intent(context, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        fun isHomeApp(context: Context): Boolean {
            // Android hides other home apps from the lookup below, so ask for the role where it exists.
            if (Build.VERSION.SDK_INT >= 29) {
                return context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME)
            }
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            return context.packageManager.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == context.packageName
        }

        /** Android's own question, or its settings page. */
        fun chooseIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= 29 && !isHomeApp(context)) {
                val roles = context.getSystemService(RoleManager::class.java)
                if (roles.isRoleAvailable(RoleManager.ROLE_HOME)) return roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
            }
            return Intent(Settings.ACTION_HOME_SETTINGS)
        }
    }
}
