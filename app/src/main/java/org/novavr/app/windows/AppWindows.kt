/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.windows

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.novavr.app.input.shizuku.IInputInjector
import org.novavr.app.input.shizuku.ShizukuManager
import org.novavr.app.mirror.MirrorSource

/** An app on an Android display of its own, shown as a window in VR. */
class AppWindow internal constructor(val packageName: String, val title: String, val portrait: Boolean, handler: Handler) {
    val width = if (portrait) 720 else 1280
    val height = if (portrait) 1280 else 720
    val source = MirrorSource(handler).apply { setBufferSize(width, height) }
    /** The controller goes to the app as it is, instead of moving a pointer. */
    var direct = false
    var displayId = -1
        internal set
}

/**
 * Apps open as floating windows. They keep running while something else is shown
 * in VR. Needs Shizuku: only Android's shell user may start other apps on a
 * display of its own. Main thread only.
 */
object AppWindows {
    private const val TAG = "ShineView-Windows"
    const val MAX = 4

    private val scope = MainScope()
    private val thread by lazy { HandlerThread("ShineView-Windows").apply { start() } }
    private val windows = ArrayList<AppWindow>()
    private lateinit var app: Context

    val list: List<AppWindow> get() = windows
    var onChange: () -> Unit = {}

    fun init(context: Context) {
        app = context.applicationContext
        ShizukuManager.init(app)
        ShizukuManager.refresh()
        scope.launch {
            // Displays end together with the service that made them.
            ShizukuManager.injector.collect { if (it == null && windows.any { w -> w.displayId >= 0 }) forget() }
        }
    }

    val available get() = ShizukuManager.status.value.authorized

    /** @return an explanation if it did not work. */
    fun open(packageName: String, title: String, portrait: Boolean, onResult: (AppWindow?, String?) -> Unit) {
        windows.firstOrNull { it.packageName == packageName }?.let { return onResult(it, null) }
        if (windows.size >= MAX) return onResult(null, "$MAX windows are open. Close one first.")
        val component = app.packageManager.getLaunchIntentForPackage(packageName)?.component
            ?: return onResult(null, "$title cannot be opened.")
        val window = AppWindow(packageName, title, portrait, Handler(thread.looper))
        windows += window
        ShizukuManager.acquire(this)
        scope.launch {
            val shell = withTimeoutOrNull(8_000) { ShizukuManager.injector.filterNotNull().first() }
            val error = if (shell == null) {
                "Shizuku did not answer. Open the Shizuku app and start it again."
            } else {
                withContext(Dispatchers.IO) { start(shell, window, component.flattenToString()) }
            }
            if (error != null) {
                Log.w(TAG, "Cannot open $packageName: $error")
                close(window)
                onResult(null, error)
            } else if (window in windows) {
                onResult(window, null)
            }
        }
    }

    private fun start(shell: IInputInjector, window: AppWindow, component: String): String? = try {
        window.displayId = shell.openDisplay(window.source.surface, window.width, window.height, DPI)
        if (window.displayId < 0) "This phone does not allow floating windows." else shell.launch(window.displayId, component)
    } catch (e: Exception) { // the service died, or refused
        e.message ?: "Shizuku stopped."
    }

    /** Runs off the main thread: launching takes a moment. */
    fun reopenInOtherShape(window: AppWindow, onResult: (AppWindow?, String?) -> Unit) {
        close(window)
        open(window.packageName, window.title, !window.portrait, onResult)
    }

    fun close(window: AppWindow) {
        if (!windows.remove(window)) return
        val id = window.displayId
        window.displayId = -1
        if (id >= 0) ShizukuManager.withInjector { it.closeDisplay(id) }
        onChange()
        window.source.release()
        if (windows.isEmpty()) ShizukuManager.release(this)
    }

    /** Closes windows whose app has ended by itself. */
    fun checkApps() {
        val open = windows.filter { it.displayId >= 0 }
        scope.launch {
            for (window in open) {
                val running = withContext(Dispatchers.IO) { ShizukuManager.withInjector { it.hasApp(window.displayId) } } ?: true
                if (!running && window.displayId >= 0) close(window)
            }
        }
    }

    /** An app in a window took the controller: take it back. */
    fun keepFocus() {
        if (windows.any { it.displayId >= 0 }) ShizukuManager.withInjector { it.focusMainDisplay() }
    }

    private fun forget() {
        Log.w(TAG, "Shizuku stopped; the windows are gone")
        val gone = windows.toList()
        windows.clear()
        onChange()
        gone.forEach { it.displayId = -1; it.source.release() }
        ShizukuManager.release(this)
    }

    inline fun send(window: AppWindow, block: (IInputInjector, Int) -> Unit) {
        if (window.displayId >= 0) ShizukuManager.withInjector { block(it, window.displayId) }
    }

    /** 1280 x 720 at this density is a small tablet: readable in the headset. */
    private const val DPI = 240
}
