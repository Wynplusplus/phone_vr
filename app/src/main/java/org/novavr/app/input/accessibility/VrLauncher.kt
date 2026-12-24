/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.input.accessibility

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import org.novavr.app.R
import org.novavr.app.mirror.MirrorState
import org.novavr.app.mirror.MirrorStatus
import org.novavr.app.theater.TheaterActivity

/**
 * Lets the player open apps without taking the phone out of the headset. It
 * works only for a few seconds after the player picked an app in ShineView:
 *
 *  - [share] answers Android's sharing dialog for that one app. It only touches
 *    the dialog that names ShineView, only while "A single app" is selected, and
 *    only picks the chosen app.
 *  - [type] enters a text in that one app, such as a command in Termux.
 *
 * Meanwhile a plain picture for both eyes covers the phone's flat screens.
 * Main thread only.
 */
class VrLauncher(private val service: NovaAccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var cover: Cover? = null
    private var tick: Runnable? = null

    /** Answers the dialog that is about to open, choosing the app called [label]. */
    fun share(label: String, onShared: () -> Unit = {}) {
        cover("Opening $label…", "Home and + = back to this menu")
        val started = SystemClock.uptimeMillis()
        var confirmedAt = 0L
        var pickedAt = 0L
        var pickerTicks = 0
        repeatUntilDone {
            val now = SystemClock.uptimeMillis()
            val state = MirrorStatus.state.value
            if (state is MirrorState.Active && state.vrVisible) {
                Log.i(TAG, "shared after ${now - started} ms")
                uncover()
                onShared()
                return@repeatUntilDone true
            }
            if (now - started > SHARE_TIMEOUT_MS) {
                // Leave the dialog open: the player can still answer it by hand.
                Log.w(TAG, "gave up; confirmed=${confirmedAt != 0L} picked=${pickedAt != 0L}")
                uncover()
                return@repeatUntilDone true
            }
            for (root in systemWindows()) {
                val list = root.byId("android:id/resolver_list")
                if (list != null) {
                    if (confirmedAt == 0L || now - pickedAt < RETRY_MS) continue
                    pickerTicks++
                    val app = root.recentApp(label) ?: if (pickerTicks > RECENTS_TICKS) list.listedApp(label) else null
                    if (app != null) {
                        if (app.performAction(AccessibilityNodeInfo.ACTION_CLICK)) pickedAt = now
                    } else if (pickerTicks > RECENTS_TICKS) {
                        list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    }
                } else if (now - confirmedAt > RETRY_MS && root.isOurDialogForOneApp()) {
                    if (root.byId("android:id/button1")?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) {
                        confirmedAt = now
                    }
                }
            }
            false
        }
    }

    /**
     * Types [text] once a text field or terminal of [packageName] has the focus.
     * @param onDone false if no such field appeared in time.
     */
    fun type(packageName: String?, text: String, timeoutMs: Long = TYPE_TIMEOUT_MS, onDone: (Boolean) -> Unit = {}) {
        if (!canType) return onDone(false)
        val started = SystemClock.uptimeMillis()
        repeatUntilDone {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@repeatUntilDone true
            val method = service.inputMethod
            val target = method?.currentInputEditorInfo?.packageName
            val connection = method?.currentInputConnection
            val right = if (packageName != null) target == packageName else target != null && target != service.packageName
            when {
                method?.currentInputStarted == true && connection != null && right -> {
                    connection.commitText(text, 1, null)
                    onDone(true)
                    true
                }
                SystemClock.uptimeMillis() - started > timeoutMs -> {
                    Log.w(TAG, "nothing to type into")
                    onDone(false)
                    true
                }
                else -> false
            }
        }
    }

    /**
     * Opens [packageName], enters [command] there and comes straight back to the menu.
     * @param onBlocked the app does not take text, e.g. because it asks something first.
     */
    fun runIn(packageName: String, command: String, title: String, onBlocked: () -> Unit) {
        val app = service.packageManager.getLaunchIntentForPackage(packageName) ?: return
        cover(title, "")
        service.startActivity(app)
        // Let the app come to the front first; its previous field may still be reported.
        handler.postDelayed({
            type(packageName, command + "\n") { typed ->
                if (!typed) return@type onBlocked()
                handler.postDelayed({
                    service.startActivity(TheaterActivity.intent(service).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    handler.postDelayed(::uncover, SETTLE_MS)
                }, SETTLE_MS)
            }
        }, SETTLE_MS)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        uncover()
    }

    private fun repeatUntilDone(step: () -> Boolean) {
        tick?.let(handler::removeCallbacks)
        tick = object : Runnable {
            override fun run() {
                val done = runCatching(step).onFailure { Log.w(TAG, "step failed", it) }.getOrDefault(false)
                if (!done && tick === this) handler.postDelayed(this, TICK_MS)
            }
        }.also { handler.post(it) }
    }

    // Android's sharing dialog ---------------------------------------------------

    private fun systemWindows(): List<AccessibilityNodeInfo> =
        service.windows.mapNotNull { it.root }.filter { it.packageName == SYSTEM_UI }

    private fun AccessibilityNodeInfo.byId(id: String) = findAccessibilityNodeInfosByViewId(id).firstOrNull()

    private fun AccessibilityNodeInfo.isOurDialogForOneApp(): Boolean {
        val title = byId("$SYSTEM_UI:id/screen_share_dialog_title")?.text ?: return false
        if (service.getString(R.string.app_name) !in title) return false
        val mode = byId("$SYSTEM_UI:id/screen_share_mode_spinner") ?: return false
        val selected = mode.texts().firstOrNull() ?: return false
        val whole = systemText("screen_share_permission_dialog_option_entire_screen")
        val single = systemText("screen_share_permission_dialog_option_single_app")
        return if (single != null) selected == single else whole != null && selected != whole
    }

    private fun systemText(name: String): String? = runCatching {
        val resources = service.createPackageContext(SYSTEM_UI, 0).resources
        @android.annotation.SuppressLint("DiscouragedApi")
        val id = resources.getIdentifier(name, "string", SYSTEM_UI)
        if (id != 0) resources.getString(id) else null
    }.getOrNull()

    private fun AccessibilityNodeInfo.texts(): List<String> =
        listOfNotNull(text?.toString()) + children().flatMap { it.texts() }

    private fun AccessibilityNodeInfo.children() = (0 until childCount).mapNotNull(::getChild)

    private fun AccessibilityNodeInfo.recentApp(label: String): AccessibilityNodeInfo? =
        byId("$SYSTEM_UI:id/media_projection_recent_tasks_recycler")?.children()
            ?.firstOrNull { it.contentDescription?.toString() == label && it.isClickable }

    private fun AccessibilityNodeInfo.listedApp(label: String): AccessibilityNodeInfo? {
        var node = findAccessibilityNodeInfosByViewId("android:id/text1").firstOrNull { it.text?.toString() == label }
        while (node != null && !node.isClickable) node = node.parent
        return node
    }

    // Cover ----------------------------------------------------------------------

    private fun cover(title: String, hint: String) {
        uncover()
        val view = Cover(service, title, hint)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE,
        ).apply {
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            }
        }
        runCatching { service.getSystemService(WindowManager::class.java).addView(view, params) }
            .onSuccess { cover = view }.onFailure { Log.w(TAG, "no cover", it) }
    }

    private fun uncover() {
        cover?.let { runCatching { service.getSystemService(WindowManager::class.java).removeViewImmediate(it) } }
        cover = null
    }

    /** The same text for each eye, near the middle of its lens. */
    private class Cover(context: Context, private val title: String, private val hint: String) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            for (eye in listOf(0.3125f, 0.6875f)) {
                paint.color = Color.WHITE
                paint.textSize = height * 0.042f
                canvas.drawText(title, width * eye, height * 0.5f, paint)
                paint.color = Color.GRAY
                paint.textSize = height * 0.028f
                canvas.drawText(hint, width * eye, height * 0.56f, paint)
            }
        }
    }

    companion object {
        private const val TAG = "ShineView-Launch"
        private const val SYSTEM_UI = "com.android.systemui"
        private const val TICK_MS = 150L
        private const val RETRY_MS = 1_500L
        private const val RECENTS_TICKS = 5
        private const val SHARE_TIMEOUT_MS = 20_000L
        private const val TYPE_TIMEOUT_MS = 8_000L

        /** A new app may first unpack itself and ask for permissions. */
        const val FIRST_START_TIMEOUT_MS = 180_000L
        private const val SETTLE_MS = 700L

        /** Typing into other apps needs Android 13. */
        val canType get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

        /** Null while "Controller shortcuts" is off. */
        val current: VrLauncher? get() = NovaAccessibilityService.instance.value?.launcher
    }
}
