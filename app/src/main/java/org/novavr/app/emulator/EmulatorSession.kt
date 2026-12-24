/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.swordfish.libretrodroid.LibretroDroid
import com.swordfish.libretrodroid.Variable
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * One running game. LibretroDroid's native side does the emulation, sound and
 * timing; this thread gives it an OpenGL context that draws straight onto the
 * virtual screen's [Surface]. LibretroDroid's own session class needs a view,
 * which there is none for here.
 *
 * Only one session can exist at a time. Call everything from the main thread;
 * callbacks arrive there too.
 */
@SuppressLint("RestrictedApi")
class EmulatorSession(
    private val context: Context,
    private val game: GameLibrary.Prepared,
    private val saves: GameLibrary.Saves,
    private val surface: Surface,
    private val width: Int,
    private val height: Int,
    private val onStarted: () -> Unit,
    private val onFailed: (String) -> Unit,
) {
    private val thread = HandlerThread("ShineView-Emulator", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())

    // All below: emulator thread.
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var egl: EGLContext = EGL14.EGL_NO_CONTEXT
    private var window: EGLSurface = EGL14.EGL_NO_SURFACE
    private var created = false
    private var ready = false
    private var running = false
    private var savedMemory: ByteArray? = null

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                if (LibretroDroid.step { _, _, _ -> }) EGL14.eglSwapBuffers(display, window)
            } catch (e: Exception) {
                return fail("The game stopped working.", e)
            }
            handler.post(this)
        }
    }

    init {
        handler.post(::start)
    }

    private fun start() {
        try {
            openGl()
            val system = File(context.filesDir, "system").apply { mkdirs() }
            RetroStart.create(
                File(context.applicationInfo.nativeLibraryDir, game.system.library).path,
                system.path,
                File(context.filesDir, "saves").apply { mkdirs() }.path,
                game.system.options.map { Variable(it.key, it.value) }.toTypedArray(),
                OWN_TIMING,
            )
            created = true
            LibretroDroid.loadGameFromPath(game.file.path)
            saves.readMemory()?.let { LibretroDroid.unserializeSRAM(it) }
            LibretroDroid.onContextCreated()
            LibretroDroid.onSurfaceChanged(width, height)
            ready = true
            Log.i(TAG, "Started ${game.system}")
            main.post(onStarted)
        } catch (e: Exception) {
            fail(if (game.system.disc) "This disc cannot be played." else "This game cannot be played.", e)
        }
    }

    private fun fail(message: String, e: Exception) {
        Log.w(TAG, message, e)
        running = false
        main.post { onFailed(message) }
    }

    private fun openGl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) { "No EGL display" }
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_NONE,
            ),
            0, configs, 0, 1, IntArray(1), 0,
        )
        val config = checkNotNull(configs[0]) { "No EGL config" }
        egl = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        window = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(window != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, window, window, egl)) { "No EGL surface" }
        // The core keeps time by itself; never wait for the headset picture.
        EGL14.eglSwapInterval(display, 0)
    }

    fun resume() = post {
        if (running) return@post
        LibretroDroid.resume()
        running = true
        frame.run()
    }

    fun pause() = post {
        if (running) {
            running = false
            LibretroDroid.pause()
        }
        saveMemory()
    }

    private fun saveMemory() {
        val memory = runCatching { LibretroDroid.serializeSRAM() }.getOrNull() ?: return
        if (memory.isEmpty() || savedMemory?.contentEquals(memory) == true) return
        if (saves.writeMemory(memory)) savedMemory = memory
    }

    /** [done] tells whether it worked, on the main thread. */
    fun saveState(done: (Boolean) -> Unit) = post {
        val state = runCatching { LibretroDroid.serializeState() }.getOrNull()
        val ok = state != null && state.isNotEmpty() && saves.writeState(state)
        main.post { done(ok) }
    }

    fun loadState(done: (Boolean) -> Unit) = post {
        val ok = runCatching { saves.readState()?.let(LibretroDroid::unserializeState) }.getOrNull() == true
        main.post { done(ok) }
    }

    fun restart() = post { LibretroDroid.reset() }

    fun speed(times: Int) = post { LibretroDroid.setFrameSpeed(times) }

    fun key(action: Int, retroKey: Int) = post { LibretroDroid.onKeyEvent(0, action, retroKey) }

    fun motion(source: Int, x: Float, y: Float) = post { LibretroDroid.onMotionEvent(0, source, x, y) }

    private inline fun post(crossinline action: () -> Unit) {
        handler.post { if (ready) action() }
    }

    /** Saves, ends the game and waits for that: the surface may go away right after. */
    fun close() {
        val finished = CountDownLatch(1)
        handler.post {
            try {
                if (running) LibretroDroid.pause()
                running = false
                if (ready) saveMemory()
                if (created) LibretroDroid.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "Unclean end", e)
            } finally {
                ready = false
                closeGl()
                finished.countDown()
            }
        }
        thread.quitSafely()
        if (!finished.await(5, TimeUnit.SECONDS)) Log.w(TAG, "The emulator is still closing")
    }

    private fun closeGl() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (egl != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, egl)
        EGL14.eglReleaseThread()
    }

    private companion object {
        const val TAG = "ShineView-Emulator"

        /** No console runs at this rate, so the game keeps its own time instead of the display's. */
        const val OWN_TIMING = 1000f
    }
}
