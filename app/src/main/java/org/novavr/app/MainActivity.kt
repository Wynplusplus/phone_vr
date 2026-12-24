/*
 * NovaVR - Your Smartphone. Your Virtual Workspace.
 * Copyright (C) 2026 NovaVR contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.novavr.app.mirror.MirrorLauncherDialogs
import org.novavr.app.mirror.MirrorStatus
import org.novavr.app.mirror.ScreenMirrorService
import org.novavr.app.mirror.rememberMirrorLauncher
import org.novavr.app.pad.PadMappings
import org.novavr.app.theater.GameApps
import org.novavr.app.input.accessibility.VrLauncher
import org.novavr.app.mirror.MirrorState
import org.novavr.app.theater.TheaterActivity
import org.novavr.app.ui.CalibrationScreen
import org.novavr.app.ui.HomeScreen
import org.novavr.app.ui.PadWizard
import org.novavr.app.ui.PadWizardScreen
import org.novavr.app.ui.SettingsScreen
import org.novavr.app.ui.theme.NovaVRTheme
import org.novavr.app.utils.DeviceInfo
import org.novavr.app.vr.VRActivity
import org.novavr.cardboard.CardboardNative
import org.novavr.cardboard.DeviceParams

private enum class Destination { HOME, SETTINGS, CALIBRATION, CONTROLLER }

class MainActivity : ComponentActivity() {

    private var wizard by mutableStateOf<PadWizard?>(null)
    private var gameRequested by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) onAction(intent)

        setContent {
            NovaVRTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ShineViewApp()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        onAction(intent)
    }

    private fun onAction(intent: Intent) {
        if (intent.action == ACTION_START_GAME) {
            ScreenMirrorService.requestedApp = intent.getStringExtra(EXTRA_PACKAGE)
            gameRequested = true
        }
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        wizard?.onKey(event) == true || super.dispatchKeyEvent(event)

    @Composable
    private fun ShineViewApp() {
        val repository = novaApp.settings
        val settings by repository.settings.collectAsStateWithLifecycle()
        val mirrorState by MirrorStatus.state.collectAsStateWithLifecycle()
        val mirrorLauncher = rememberMirrorLauncher()
        MirrorLauncherDialogs(mirrorLauncher)
        LaunchedEffect(gameRequested) {
            if (gameRequested) {
                gameRequested = false
                mirrorLauncher.start()
            }
        }
        val deviceInfo = remember { DeviceInfo.query(this) }
        val profileLensSeparationMm = remember {
            runCatching {
                CardboardNative.initialize(this)
                DeviceParams.describe(CardboardNative.headsetProfileParams())?.interLensDistanceMm
            }.getOrNull()
        }
        var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
        val goHome = { wizard = null; destination = Destination.HOME }

        BackHandler(enabled = destination != Destination.HOME) { goHome() }

        Crossfade(targetState = destination, label = "navigation", modifier = Modifier.safeDrawingPadding()) { screen ->
            when (screen) {
                Destination.HOME -> HomeScreen(
                    mirrorState = mirrorState,
                    onEnterVr = { startActivity(TheaterActivity.intent(this)) },
                    onStartGame = start@{ packageName ->
                        if (packageName == null && VrLauncher.current != null) {
                            startActivity(TheaterActivity.gamesIntent(this))
                            return@start
                        }
                        if (mirrorState is MirrorState.Active) startService(ScreenMirrorService.stopIntent(this))
                        GameApps(this).choose(this, packageName)
                    },
                    onReturnToGame = {
                        moveTaskToBack(true)
                        startService(ScreenMirrorService.showVrIntent(this))
                    },
                    onStopGame = { startService(ScreenMirrorService.stopIntent(this)) },
                    onDismissError = MirrorStatus::clearError,
                    onSetUpController = { pad ->
                        wizard = PadWizard(pad, PadMappings(this), goHome)
                        destination = Destination.CONTROLLER
                    },
                    onFitHeadset = { startActivity(TheaterActivity.fitIntent(this)) },
                    onSensorTest = { destination = Destination.CALIBRATION },
                    onAdvanced = { destination = Destination.SETTINGS },
                )

                Destination.CONTROLLER -> wizard?.let { PadWizardScreen(it, onBack = goHome) }

                Destination.SETTINGS -> SettingsScreen(
                    settings = settings,
                    deviceInfo = deviceInfo,
                    profileLensSeparationMm = profileLensSeparationMm,
                    onUpdate = repository::update,
                    onReset = repository::resetToDefaults,
                    onBack = goHome,
                )

                Destination.CALIBRATION -> CalibrationScreen(
                    settings = settings,
                    deviceInfo = deviceInfo,
                    profileLensSeparationMm = profileLensSeparationMm,
                    onUpdate = repository::update,
                    onStartEyeTest = { startActivity(VRActivity.intent(this, calibration = true)) },
                    onBack = goHome,
                )
            }
        }
    }

    companion object {
        const val ACTION_START_GAME = "org.shineview.app.START_GAME"
        const val EXTRA_PACKAGE = "package"
    }
}
