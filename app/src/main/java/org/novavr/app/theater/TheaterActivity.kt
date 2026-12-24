/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.theater

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.compose.runtime.snapshotFlow
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import org.novavr.app.input.CursorFeedback
import org.novavr.app.input.CursorModel
import org.novavr.app.input.MouseMotion
import org.novavr.app.input.accessibility.NovaAccessibilityService
import org.novavr.app.mirror.MirrorSource
import org.novavr.app.mirror.MirrorState
import org.novavr.app.mirror.MirrorStatus
import org.novavr.app.mirror.ScreenMirrorService
import org.novavr.app.novaApp
import org.novavr.app.pad.Pad
import org.novavr.app.pad.PadAxes
import org.novavr.app.pad.PadMappings
import org.novavr.app.pad.keyboardPad
import org.novavr.app.vr.VRSession
import org.novavr.app.youtube.YouTube

/** The headset shell: menu, YouTube and laptop screen, entirely driven by a controller. */
class TheaterActivity : ComponentActivity(), TheaterHost {
    private lateinit var session: VRSession
    private lateinit var panel: Panel
    private lateinit var contentThread: HandlerThread
    private lateinit var mappings: PadMappings
    private val axes = PadAxes()
    private val cursor = CursorModel().apply { setContentSize(Panel.WIDTH, Panel.HEIGHT) }
    private val motion = MouseMotion()
    private var targets: List<Target> = emptyList()
    private val main = Handler(Looper.getMainLooper())
    private val pages = ArrayList<Page>()
    private var visible = false

    override val activity get() = this
    override val scope get() = lifecycleScope
    override val settings get() = novaApp.settings
    override lateinit var content: MirrorSource
        private set

    /** Home would otherwise leave for the launcher; only the shortcut service can see it. */
    private val homeFilter: (KeyEvent) -> Boolean = { event ->
        (event.keyCode == KeyEvent.KEYCODE_HOME && mappings.map(event) == Pad.HOME).also {
            if (it && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) onPad(Pad.HOME)
        }
    }

    private val repeat = object : Runnable {
        override fun run() {
            axes.held?.let { onPad(it); main.postDelayed(this, REPEAT_MS) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureWindow()
        mappings = PadMappings(this)
        panel = Panel()
        contentThread = HandlerThread("ShineView-Content").apply { start() }
        content = MirrorSource(Handler(contentThread.looper)).apply { setBufferSize(1920, 1080) }
        session = VRSession(
            context = this,
            settingsRepository = settings,
            calibrationMode = false,
            mirrorSource = content,
            cursorSource = { cursor.snapshot },
            dock = emptyList(),
            displayProvider = ::currentDisplay,
            onPreferredDisplayMode = { id ->
                if (window.attributes.preferredDisplayModeId != id) {
                    window.attributes = window.attributes.apply { preferredDisplayModeId = id }
                }
            },
            panelSource = panel.source,
            fixedAspect = 16f / 9f,
        )

        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent) = true.also { onPad(Pad.CONFIRM) }
            override fun onLongPress(e: MotionEvent) = session.recenter()
            // Swipes stand in for the arrows when no controller is at hand.
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                val sideways = kotlin.math.abs(velocityX) > kotlin.math.abs(velocityY)
                onPad(
                    if (sideways) { if (velocityX > 0) Pad.RIGHT else Pad.LEFT }
                    else if (velocityY > 0) Pad.DOWN else Pad.UP,
                )
                return true
            }
        })
        setContentView(
            FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(session.glView)
                // Lines the phone up with the middle of the headset.
                addView(
                    View(context).apply { setBackgroundColor(0x55FFFFFF) },
                    FrameLayout.LayoutParams(3, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER),
                )
                // Android's own arrow would show up in one eye only.
                pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
                setOnTouchListener { v, e -> gestures.onTouchEvent(e).also { if (it && e.action == MotionEvent.ACTION_UP) v.performClick() } }
                isClickable = true
            },
        )
        // With nothing focused, Android swallows the first arrow, Enter or Space after a click.
        session.glView.isFocusableInTouchMode = true
        session.glView.requestFocus()
        session.glView.setOnCapturedPointerListener { _, event -> onMouse(event); true }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // The phone's own back gesture leaves VR from the home page.
            override fun handleOnBackPressed() {
                if (pages.size > 1) onPad(Pad.BACK) else finish()
            }
        })
        lifecycleScope.launch {
            snapshotFlow { session.state.errorMessage }.filterNotNull().collect {
                Toast.makeText(this@TheaterActivity, it, Toast.LENGTH_LONG).show()
                finish()
            }
        }
        lifecycleScope.launch { settings.settings.collect { invalidate() } }
        lifecycleScope.launch { MirrorStatus.state.collect { invalidate() } }

        push(HomePage(this))
        if (intent.action == ACTION_FIT) push(FitPage(this))
        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_FIT && pages.lastOrNull() !is FitPage) push(FitPage(this))
        handleShare(intent)
    }

    /** "Share" from NewPipe, a browser or the YouTube app plays the video here. */
    private fun handleShare(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND) return
        val url = intent.getStringExtra(Intent.EXTRA_TEXT)?.let(YouTube::findVideoUrl)
        if (url == null) {
            Toast.makeText(this, "That is not a YouTube video link", Toast.LENGTH_LONG).show()
            return
        }
        while (pages.size > 1) pop()
        push(PlayerPage(this, url, ""))
    }

    override fun onResume() {
        super.onResume()
        visible = true
        NovaAccessibilityService.keyFilter = homeFilter
        session.resume()
        hideSystemBars()
        pages.lastOrNull()?.onShow()
        invalidate()
    }

    override fun onPause() {
        visible = false
        if (NovaAccessibilityService.keyFilter === homeFilter) NovaAccessibilityService.keyFilter = null
        main.removeCallbacks(repeat)
        axes.reset()
        pages.lastOrNull()?.onHide()
        session.pause()
        super.onPause()
    }

    override fun onDestroy() {
        pages.asReversed().forEach { it.onClose() }
        pages.clear()
        session.destroy()
        panel.release()
        content.release()
        contentThread.quitSafely()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
        if (hasFocus && mouseUsed) session.glView.requestPointerCapture()
    }

    // Navigation ---------------------------------------------------------------

    override fun push(page: Page) {
        if (visible) pages.lastOrNull()?.onHide()
        pages += page
        if (visible) page.onShow()
        invalidate()
    }

    override fun pop() {
        if (pages.size < 2) return
        val page = pages.removeAt(pages.lastIndex)
        if (visible) page.onHide()
        page.onClose()
        if (visible) pages.last().onShow()
        invalidate()
    }

    override fun refresh() {
        (pages.lastOrNull() as? LaptopPage)?.let { if (visible) { it.onHide(); it.onShow() } }
        invalidate()
    }

    override fun invalidate() {
        val page = pages.lastOrNull() ?: return
        targets = if (page.showsPanel) panel.render(page::draw) else emptyList()
        cursor.configure(enabled = page.showsPanel, autoHideSeconds = CURSOR_HIDE_SECONDS)
        session.setLayers(content = page.showsContent, panel = page.showsPanel)
    }

    override fun startGame(packageName: String?) {
        endGame() // Android shares one app per session.
        GameApps(this).choose(this, packageName)
        finish()
    }

    /** The paused game's task lies right below this one. */
    override fun resumeGame() {
        moveTaskToBack(true)
        startService(ScreenMirrorService.showVrIntent(this))
        finish()
    }

    override fun endGame() {
        if (MirrorStatus.state.value is MirrorState.Active) startService(ScreenMirrorService.stopIntent(this))
    }

    // Input --------------------------------------------------------------------

    private fun onPad(pad: Pad) {
        val page = pages.lastOrNull() ?: return
        if (!page.onPad(pad)) {
            when (pad) {
                Pad.BACK -> pop()
                Pad.RECENTER, Pad.HOME -> session.recenter()
                Pad.L -> session.adjustScreenSize(-1)
                Pad.R -> session.adjustScreenSize(1)
                Pad.ZL -> session.adjustScreenDistance(-1)
                Pad.ZR -> session.adjustScreenDistance(1)
                else -> Unit
            }
        }
        invalidate()
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // The phone's own back gesture goes through onBackPressedDispatcher instead.
        val phoneBack = event.keyCode == KeyEvent.KEYCODE_BACK && event.device?.isVirtual != false
        val keyboard = event.device?.isVirtual == false && !KeyEvent.isGamepadButton(event.keyCode)
        if (keyboard && event.action == KeyEvent.ACTION_DOWN && pages.lastOrNull()?.onKey(event) == true) {
            invalidate()
            return true
        }
        val pad = if (phoneBack) null else mappings.map(event) ?: if (keyboard) keyboardPad(event.keyCode) else null
        if (pad == null) return KeyEvent.isGamepadButton(event.keyCode) || super.dispatchKeyEvent(event)
        val repeats = pad.ordinal <= Pad.RIGHT.ordinal
        if (event.action == KeyEvent.ACTION_DOWN && (event.repeatCount == 0 || repeats)) onPad(pad)
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (!event.isFromSource(InputDevice.SOURCE_MOUSE)) return super.dispatchTouchEvent(event)
        onMouse(event)
        return true
    }

    private fun onMouse(event: MotionEvent) {
        val page = pages.lastOrNull() ?: return
        if (!session.glView.hasPointerCapture()) {
            // Otherwise Android's own arrow roams the display and presses the system bars.
            mouseUsed = true
            session.glView.requestFocus()
            session.glView.requestPointerCapture()
        }
        motion.update(event)
        if (motion.dx != 0f || motion.dy != 0f) {
            val scale = settings.current.cursorSensitivity * Panel.WIDTH / window.decorView.width.coerceAtLeast(1)
            cursor.moveBy(motion.dx * scale, motion.dy * scale)
            // A panel has no dock below it.
            if (cursor.inDock) cursor.moveBy(0f, Panel.HEIGHT - 1f - cursor.y)
            val target = targetAtCursor()
            if (target !== hovered) {
                hovered = target
                if (target != null) { target.hover(); invalidate(); hovered = targetAtCursor() }
            }
            page.onMouseMove()
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> when (event.actionButton) {
                MotionEvent.BUTTON_PRIMARY -> {
                    cursor.feedback(CursorFeedback.Kind.LEFT_CLICK)
                    targetAtCursor()?.let { it.click(it.fraction(cursor.x)) } ?: page.onClick()
                    invalidate()
                }
                MotionEvent.BUTTON_SECONDARY -> onPad(Pad.BACK)
                MotionEvent.BUTTON_TERTIARY -> session.recenter()
            }
            MotionEvent.ACTION_SCROLL -> {
                val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (v != 0f) { page.onWheel(if (v > 0) 1 else -1); invalidate() }
            }
        }
    }

    private var hovered: Target? = null
    private var mouseUsed = false
    private fun targetAtCursor() = targets.lastOrNull { it.contains(cursor.x, cursor.y) }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.isFromSource(InputDevice.SOURCE_MOUSE)) {
            onMouse(event)
            return true
        }
        if (!event.isFromSource(InputDevice.SOURCE_JOYSTICK) || event.action != MotionEvent.ACTION_MOVE) {
            return super.dispatchGenericMotionEvent(event)
        }
        val before = axes.held
        axes.update(event).forEach(::onPad)
        if (axes.held != before) {
            main.removeCallbacks(repeat)
            if (axes.held != null) main.postDelayed(repeat, REPEAT_DELAY_MS)
        }
        return true
    }

    // Window -------------------------------------------------------------------

    private fun configureWindow() {
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power.isSustainedPerformanceModeSupported) window.setSustainedPerformanceMode(true)
    }

    @Suppress("DEPRECATION")
    private fun currentDisplay() =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay

    private fun hideSystemBars() = WindowInsetsControllerCompat(window, window.decorView).run {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    companion object {
        private const val REPEAT_DELAY_MS = 420L
        private const val REPEAT_MS = 120L
        private const val CURSOR_HIDE_SECONDS = 4
        private const val ACTION_FIT = "org.shineview.app.FIT"
        fun fitIntent(context: Context) = intent(context).setAction(ACTION_FIT)
        fun intent(context: Context) = Intent(context, TheaterActivity::class.java)
    }
}
