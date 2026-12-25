/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.terminal

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import java.io.IOException
import kotlin.concurrent.thread

/**
 * The shell of the Terminal page. It outlives the page, so programs keep running
 * behind a video or game. Main thread only.
 */
object Shell {
    const val COLUMNS = 80
    const val ROWS = 24
    private const val SCROLLBACK = 2000
    private const val TAG = "ShineView-Terminal"

    sealed interface State {
        data object Idle : State
        data class SettingUp(val percent: Int) : State
        data object Running : State
        data object Ended : State
        data class Failed(val reason: String) : State
    }

    var state: State = State.Idle
        private set(value) { field = value; onChange() }

    var onChange: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var session: TerminalSession? = null

    /** The screen, or null while no shell is running. */
    val terminal: TerminalEmulator? get() = session?.emulator

    fun send(text: String) {
        val bytes = text.toByteArray()
        session?.write(bytes, 0, bytes.size)
    }

    /** Sets up the system on first use, then starts a shell unless one is running. */
    fun start(context: Context) {
        if (state is State.SettingUp || state is State.Running) return
        val system = TermuxSystem(context.applicationContext)
        if (system.isInstalled) return open(system)
        state = State.SettingUp(0)
        thread(name = "ShineView-Terminal-Setup") {
            var shown = 0
            try {
                system.install { if (it != shown) { shown = it; main.post { state = State.SettingUp(it) } } }
                main.post { open(system) }
            } catch (e: IOException) {
                Log.w(TAG, "Setup failed", e)
                main.post { state = State.Failed(e.message ?: "The setup failed.") }
            }
        }
    }

    private fun open(system: TermuxSystem) {
        val command = system.loginCommand()
        session = TerminalSession(command[0], system.directory, command, system.environment(), SCROLLBACK, client)
            .apply { updateSize(COLUMNS, ROWS, 16, 27) } // starts it
        state = State.Running
    }

    private val client = object : TerminalSessionClient {
        override fun onTextChanged(changed: TerminalSession) = onChange()
        override fun onColorsChanged(changed: TerminalSession) = onChange()
        override fun onSessionFinished(finished: TerminalSession) {
            Log.i(TAG, "The shell ended with ${finished.exitStatus}")
            if (finished !== session) return
            session = null
            state = State.Ended
        }
        override fun onTitleChanged(changed: TerminalSession) = Unit
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) = Unit
        override fun onPasteTextFromClipboard(session: TerminalSession?) = Unit
        override fun onBell(session: TerminalSession) = Unit
        override fun onTerminalCursorStateChange(state: Boolean) = Unit
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) { Log.e(TAG, message.orEmpty()) }
        override fun logWarn(tag: String?, message: String?) { Log.w(TAG, message.orEmpty()) }
        override fun logInfo(tag: String?, message: String?) = Unit
        override fun logDebug(tag: String?, message: String?) = Unit
        override fun logVerbose(tag: String?, message: String?) = Unit
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) { Log.e(TAG, message.orEmpty(), e) }
        override fun logStackTrace(tag: String?, e: Exception?) { Log.e(TAG, "Terminal error", e) }
    }
}
