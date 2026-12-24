/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.setup

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The apps the "full" build carries, unmodified. Empty in the normal build. */
class IncludedApps(context: Context) {
    class App(val packageName: String, val name: String, val purpose: String, val source: String)

    private val app = context.applicationContext

    fun list(): List<App> {
        val files = app.assets.list(FOLDER).orEmpty()
        return KNOWN.filter { "${it.packageName}.apk" in files }
    }

    fun isInstalled(app: App) = runCatching { this.app.packageManager.getPackageInfo(app.packageName, 0) }.isSuccess

    /** Hands the app to Android, which asks the user before installing it. */
    suspend fun install(included: App) {
        val pm = app.packageManager
        if (!pm.canRequestPackageInstalls()) {
            Toast.makeText(app, "Allow this once, then tap Install again", Toast.LENGTH_LONG).show()
            app.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        try {
            withContext(Dispatchers.IO) { hand(included) }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Cannot install ${included.packageName}", e)
            Toast.makeText(app, "Could not install ${included.name}. Is there enough storage?", Toast.LENGTH_LONG).show()
        }
    }

    private fun hand(included: App) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(included.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            app.assets.open("$FOLDER/${included.packageName}.apk").use { from ->
                session.openWrite("base.apk", 0, -1).use { to ->
                    from.copyTo(to, 1 shl 16)
                    session.fsync(to)
                }
            }
            val action = "${app.packageName}.INSTALL.$id"
            ContextCompat.registerReceiver(app, Result(included), IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
            // Mutable: Android adds the result and its confirmation screen.
            val result = PendingIntent.getBroadcast(
                app, id, Intent(action).setPackage(app.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or
                    if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0,
            )
            session.commit(result.intentSender)
        }
    }

    private class Result(private val included: App) : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION ->
                    IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                        ?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                else -> {
                    context.unregisterReceiver(this)
                    Log.i(TAG, "${included.packageName}: status $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                        Toast.makeText(context, "Android could not install ${included.name}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "ShineView-Setup"
        const val FOLDER = "apps"
        val KNOWN = listOf(
            App("com.termux", "Termux 0.118.3", "Linux command line, for the Terminal page.", "github.com/termux/termux-app"),
            App("com.swordfish.lemuroid", "Lemuroid 1.17.0", "More emulators, for example PSP and DS.", "github.com/Swordfish90/Lemuroid"),
        )
    }
}
