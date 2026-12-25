/*
 * NovaVR - Your Smartphone. Your Virtual Workspace.
 * Copyright (C) 2026 NovaVR contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.input.shizuku

import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import java.lang.reflect.Method
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.util.Log
import android.view.Surface
import kotlin.system.exitProcess

/**
 * Shizuku *user service*: this class is instantiated by Shizuku in a separate
 * process running as the **shell** user (uid 2000) — the same privileges as
 * `adb shell`, never root.
 *
 * The shell user holds `INJECT_EVENTS`, so it can inject input events with the
 * (hidden) `InputManagerGlobal.injectInputEvent`. This is what `adb shell input`
 * does. Injected pointer events are hit-tested like real ones, so they reach
 * the app under the given coordinates.
 *
 * Nothing here runs in NovaVR's own process. The process exits when NovaVR
 * unbinds (Shizuku calls [destroy]).
 */
class InjectorUserService : IInputInjector.Stub() {

    private val injector: Pair<Any, Method> by lazy { resolveInjector() }
    private val setActionButton: Method? by lazy {
        runCatching { MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType) }.getOrNull()
    }

    override fun destroy() {
        exitProcess(0)
    }

    override fun uid(): Int = Process.myUid()

    override fun injectMouse(
        action: Int,
        x: Float,
        y: Float,
        buttonState: Int,
        actionButton: Int,
        vScroll: Float,
        hScroll: Float,
        downTime: Long,
    ): Boolean {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (buttonState != 0) 1f else 0f
                size = 1f
                setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
                setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
            },
        )
        val event = MotionEvent.obtain(
            if (downTime > 0) downTime else now, now, action, 1, props, coords,
            0, buttonState, 1f, 1f, VIRTUAL_DEVICE_ID, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        if (action == MotionEvent.ACTION_BUTTON_PRESS || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            setActionButton?.invoke(event, actionButton)
        }
        return try {
            inject(event)
        } finally {
            event.recycle()
        }
    }

    override fun injectKey(action: Int, keyCode: Int, metaState: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val event = KeyEvent(
            now, now, action, keyCode, 0, metaState, VIRTUAL_DEVICE_ID, 0, 0, InputDevice.SOURCE_KEYBOARD,
        )
        return inject(event)
    }

    override fun enableAccessibilityService(flattenedComponent: String): String? = try {
        val current = run("settings", "get", "secure", "enabled_accessibility_services").trim()
        val list = current.split(':').filter { it.isNotBlank() && it != "null" }.toMutableList()
        if (flattenedComponent !in list) list += flattenedComponent
        run("settings", "put", "secure", "enabled_accessibility_services", list.joinToString(":"))
        run("settings", "put", "secure", "accessibility_enabled", "1")
        null
    } catch (e: Exception) {
        e.message ?: e.toString()
    }

    // Floating windows: every app gets a display of its own -------------------

    private val displays = HashMap<Int, VirtualDisplay>()

    /** The shell app's context: displays may only be created in the caller's own name. */
    private val shellContext: Context by lazy {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getMethod("currentActivityThread").invoke(null)
            ?: threadClass.getMethod("systemMain").invoke(null)
        val system = threadClass.getMethod("getSystemContext").invoke(thread) as Context
        system.createPackageContext("com.android.shell", 0)
    }

    override fun openDisplay(surface: Surface, width: Int, height: Int, dpi: Int): Int = synchronized(displays) {
        try {
            val display = shellContext.getSystemService(DisplayManager::class.java)
                .createVirtualDisplay("ShineView window", width, height, dpi, surface, DISPLAY_FLAGS) ?: return -1
            val id = display.display.displayId
            displays[id] = display
            runCatching { hideKeyboard(id) }.onFailure { Log.w(TAG, "Keyboard may show", it) }
            // The window keeps its shape whatever orientation the app asks for.
            runCatching { run("wm", "fixed-to-user-rotation", "-d", "$id", "enabled") }
            runCatching { run("wm", "set-ignore-orientation-request", "-d", "$id", "true") }
            id
        } catch (e: Exception) {
            Log.w(TAG, "Cannot open a display", e)
            -1
        }
    }

    override fun closeDisplay(displayId: Int): Unit = synchronized(displays) {
        displays.remove(displayId)?.release()
    }

    override fun launch(displayId: Int, flattenedComponent: String): String? = try {
        check(displayId in displays) { "The window is closed." }
        val out = run(
            "cmd", "activity", "start-activity", "--display", "$displayId", "-n", flattenedComponent,
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000",
        )
        focusMainDisplay()
        out.lines().firstOrNull { it.startsWith("Error") || "Exception" in it }
    } catch (e: Exception) {
        e.message ?: e.toString()
    }

    private fun service(name: String, stub: String): Any {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name)
        return Class.forName("$stub\$Stub").getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)!!
    }

    /** Opening an app raises its display, and with it the controller's target. */
    override fun focusMainDisplay() {
        val int = Int::class.javaPrimitiveType
        runCatching {
            Class.forName("android.app.IActivityTaskManager").getMethod("focusTopTask", int)
                .invoke(service("activity_task", "android.app.IActivityTaskManager"), 0)
        }.onFailure { Log.w(TAG, "Cannot focus the main display", it) }
    }

    /** Android's keyboard would otherwise open on the phone's display, over the VR picture. */
    private fun hideKeyboard(displayId: Int) {
        val int = Int::class.javaPrimitiveType
        Class.forName("android.view.IWindowManager").getMethod("setDisplayImePolicy", int, int)
            .invoke(service("window", "android.view.IWindowManager"), displayId, IME_POLICY_HIDE)
    }

    override fun hasApp(displayId: Int): Boolean = try {
        val out = run("cmd", "activity", "stack", "list")
        // "RootTask id=7 ... displayId=3 ..." followed by its tasks.
        out.lines().any { it.startsWith("RootTask") && Regex("displayId=$displayId\\b").containsMatchIn(it) }
    } catch (e: Exception) {
        true
    }

    override fun touch(displayId: Int, action: Int, x: Float, y: Float, downTime: Long) =
        pointer(displayId, action, x, y, downTime, 0f, InputDevice.SOURCE_TOUCHSCREEN, MotionEvent.TOOL_TYPE_FINGER)

    override fun scroll(displayId: Int, x: Float, y: Float, vertical: Float) = pointer(
        displayId, MotionEvent.ACTION_SCROLL, x, y, SystemClock.uptimeMillis(), vertical,
        InputDevice.SOURCE_MOUSE, MotionEvent.TOOL_TYPE_MOUSE,
    )

    private fun pointer(
        displayId: Int, action: Int, x: Float, y: Float, downTime: Long, vertical: Float, source: Int, tool: Int,
    ): Boolean {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = if (action == MotionEvent.ACTION_UP) 0f else 1f
                size = 1f
                setAxisValue(MotionEvent.AXIS_VSCROLL, vertical)
            },
        )
        val event = MotionEvent.obtain(
            downTime, SystemClock.uptimeMillis(), action, 1, props, coords, 0, 0, 1f, 1f, VIRTUAL_DEVICE_ID, 0, source, 0,
        )
        return try { inject(event, displayId) } finally { event.recycle() }
    }

    override fun forwardKey(displayId: Int, event: KeyEvent) = inject(event, displayId)

    override fun forwardMotion(displayId: Int, event: MotionEvent) = inject(event, displayId)

    override fun typeText(displayId: Int, text: String): Boolean {
        val events = KeyCharacterMap.load(VIRTUAL_DEVICE_ID).getEvents(text.toCharArray()) ?: return false
        return events.all { inject(KeyEvent.changeTimeRepeat(it, SystemClock.uptimeMillis(), 0), displayId) }
    }

    private val setDisplayId: Method by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private fun inject(event: InputEvent, displayId: Int): Boolean {
        setDisplayId.invoke(event, displayId)
        return inject(event)
    }

    private fun inject(event: InputEvent): Boolean {
        val (target, method) = injector
        return method.invoke(target, event, INJECT_MODE_ASYNC) as Boolean
    }

    private fun resolveInjector(): Pair<Any, Method> {
        // Android 14+: InputManagerGlobal; older: InputManager.getInstance().
        runCatching {
            val cls = Class.forName("android.hardware.input.InputManagerGlobal")
            val instance = cls.getMethod("getInstance").invoke(null)!!
            return instance to cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        }
        val cls = Class.forName("android.hardware.input.InputManager")
        val instance = cls.getMethod("getInstance").invoke(null)!!
        return instance to cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    private fun run(vararg cmd: String): String {
        val process = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readText()
        if (process.waitFor() != 0) error("${cmd.joinToString(" ")} failed: $out")
        return out
    }

    private companion object {
        const val TAG = "ShineView-Shell"
        const val IME_POLICY_HIDE = 2

        /**
         * Hidden DisplayManager flags, as scrcpy uses them: public, presentation, own
         * content only, touch, destroy content on removal, trusted, always unlocked,
         * no touch sounds, and an input focus of its own, so that the controller
         * stays with ShineView.
         */
        val DISPLAY_FLAGS = 0b1011 or (1 shl 6) or (1 shl 8) or (1 shl 10) or
            (if (Build.VERSION.SDK_INT >= 33) (1 shl 11) or (1 shl 12) or (1 shl 13) else 0) or
            (if (Build.VERSION.SDK_INT >= 34) 1 shl 14 else 0) or
            // Without this, every key sent to the window would take the controller away.
            (if (Build.VERSION.SDK_INT >= 35) 1 shl 16 else 0)
        const val INJECT_MODE_ASYNC = 0
        val VIRTUAL_DEVICE_ID = KeyCharacterMap.VIRTUAL_KEYBOARD
    }
}
