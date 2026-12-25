/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.UserManager
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap

/** One icon of the home screen. */
class LauncherEntry(val component: ComponentName, val user: UserHandle, val name: String, val icon: Bitmap?, val id: String) {
    val packageName: String get() = component.packageName
}

/** All apps that can be opened, also those of a work profile. */
class LauncherModel(context: Context) {
    private val app = context.applicationContext
    private val launcher = app.getSystemService(LauncherApps::class.java)
    private val users = app.getSystemService(UserManager::class.java)
    private val prefs = app.getSharedPreferences("launcher", Context.MODE_PRIVATE)

    /** Slow: loads icons. */
    fun load(): List<LauncherEntry> = users.userProfiles.flatMap { user ->
        launcher.getActivityList(null, user).map {
            LauncherEntry(
                it.componentName, user, it.label.toString(),
                runCatching { it.getBadgedIcon(0).toBitmap(ICON_PX, ICON_PX) }.getOrNull(),
                "${it.componentName.flattenToShortString()}#${users.getSerialNumberForUser(user)}",
            )
        }
    }.filter { it.packageName != app.packageName }.sortedBy { it.name.lowercase() }

    fun open(entry: LauncherEntry) = runCatching { launcher.startMainActivity(entry.component, entry.user, null, null) }.isSuccess

    fun showInfo(entry: LauncherEntry) {
        runCatching { launcher.startAppDetailsActivity(entry.component, entry.user, null, null) }
    }

    fun uninstall(entry: LauncherEntry) {
        val intent = Intent(Intent.ACTION_DELETE, Uri.fromParts("package", entry.packageName, null))
            .putExtra(Intent.EXTRA_USER, entry.user).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { app.startActivity(intent) }
    }

    var favourites: List<String>
        get() = prefs.getString("favourites", "").orEmpty().split('\n').filter(String::isNotEmpty)
        set(value) = prefs.edit { putString("favourites", value.joinToString("\n")) }

    /** Calls back when an app is installed, updated or removed. @return stops it. */
    fun watch(onChange: () -> Unit): () -> Unit {
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(name: String?, user: UserHandle?) = onChange()
            override fun onPackageAdded(name: String?, user: UserHandle?) = onChange()
            override fun onPackageChanged(name: String?, user: UserHandle?) = onChange()
            override fun onPackagesAvailable(names: Array<out String>?, user: UserHandle?, replacing: Boolean) = onChange()
            override fun onPackagesUnavailable(names: Array<out String>?, user: UserHandle?, replacing: Boolean) = onChange()
        }
        launcher.registerCallback(callback, Handler(Looper.getMainLooper()))
        return { launcher.unregisterCallback(callback) }
    }

    private companion object {
        const val ICON_PX = 160
    }
}
