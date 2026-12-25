/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.novavr.app.emulator.GameLibrary
import org.novavr.app.input.shizuku.ShizukuManager
import org.novavr.app.input.shizuku.ShizukuStatus
import org.novavr.app.launcher.HomeActivity
import org.novavr.app.theater.WindowSetupPage
import org.novavr.app.media.MediaLibrary
import org.novavr.app.BuildConfig
import org.novavr.app.R
import org.novavr.app.setup.IncludedApps
import org.novavr.app.input.accessibility.NovaAccessibilityService
import org.novavr.app.mirror.MirrorState
import org.novavr.app.pad.Pad
import org.novavr.app.pad.PadMappings
import org.novavr.app.pad.isNintendoLayout
import org.novavr.app.theater.GameApp
import org.novavr.app.theater.GameApps
import org.novavr.app.ui.theme.NovaColors

@Composable
private fun rememberControllers(): List<InputDevice> {
    val context = LocalContext.current
    var pads by remember { mutableStateOf(PadMappings.controllers()) }
    DisposableEffect(context) {
        val manager = context.getSystemService(InputManager::class.java)
        val listener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { pads = PadMappings.controllers() }
            override fun onInputDeviceRemoved(id: Int) { pads = PadMappings.controllers() }
            override fun onInputDeviceChanged(id: Int) { pads = PadMappings.controllers() }
        }
        manager.registerInputDeviceListener(listener, Handler(Looper.getMainLooper()))
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return pads
}

/** Everything needed before the phone goes into the headset, on one page. */
@Composable
fun HomeScreen(
    mirrorState: MirrorState,
    onEnterVr: () -> Unit,
    onStartGame: (packageName: String?) -> Unit,
    onReturnToGame: () -> Unit,
    onStopGame: () -> Unit,
    onDismissError: () -> Unit,
    onSetUpController: (InputDevice) -> Unit,
    onFitHeadset: () -> Unit,
    onAdvanced: () -> Unit,
    onSensorTest: () -> Unit,
) {
    val context = LocalContext.current
    var overlayAllowed by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var shortcutsOn by remember { mutableStateOf(NovaAccessibilityService.isEnabledInSettings(context)) }
    val library = remember { GameLibrary(context) }
    val media = remember { MediaLibrary(context) }
    var gameFolder by remember { mutableStateOf(library.folder) }
    var mediaAllowed by remember { mutableStateOf(media.allowed(audio = false) && media.allowed(audio = true)) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) library.useFolder(tree)
        gameFolder = library.folder
    }
    val askMedia = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mediaAllowed = media.allowed(audio = false) && media.allowed(audio = true)
    }
    var isHome by remember { mutableStateOf(HomeActivity.isHomeApp(context)) }
    val askHome = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        isHome = HomeActivity.isHomeApp(context)
    }
    val shizuku by ShizukuManager.status.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        ShizukuManager.init(context)
        ShizukuManager.refresh()
        isHome = HomeActivity.isHomeApp(context)
        gameFolder = library.folder
        mediaAllowed = media.allowed(audio = false) && media.allowed(audio = true)
        overlayAllowed = Settings.canDrawOverlays(context)
        shortcutsOn = NovaAccessibilityService.isEnabledInSettings(context)
        onPauseOrDispose { }
    }
    val controllers = rememberControllers()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column {
            Text("ShineView", style = MaterialTheme.typography.headlineLarge)
            Text(stringResource(R.string.tagline), style = MaterialTheme.typography.bodyMedium, color = NovaColors.TextSecondary)
        }

        if (mirrorState is MirrorState.Active) {
            SectionCard("Game running in VR") {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = onReturnToGame, modifier = Modifier.weight(1f)) { Text("Back to game") }
                    OutlinedButton(onClick = onStopGame, modifier = Modifier.weight(1f)) { Text("Stop") }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Enter VR", "Games, YouTube, media, laptop and terminal", R.drawable.ic_vr, onEnterVr)
            BigButton("Play another app in VR", if (shortcutsOn) "Emulators and other apps" else "Choose “A single app”, then your emulator", R.drawable.ic_cast) { onStartGame(null) }
            GameRow(onStartGame)
            if (mirrorState is MirrorState.Failed) {
                Text(mirrorState.message, color = NovaColors.Error, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = onDismissError) { Text("OK") }
            }
        }

        IncludedAppsCard()

        SectionCard("Games and media") {
            Permission(
                "Game folder", "The folder with your console games, for the built-in emulator. ShineView can read only this folder.",
                gameFolder != null, on = "Chosen ✓", off = "Choose",
            ) { pickFolder.launch(null) }
            if (gameFolder != null) TextButton(onClick = { pickFolder.launch(null) }) { Text("Choose another game folder") }
            Permission("Videos and music", "Lists the media on this phone under “My media”.", mediaAllowed) {
                askMedia.launch(MediaLibrary.permissions)
            }
        }

        SectionCard("Controller") {
            if (controllers.isEmpty()) {
                Text(
                    "No controller connected. Hold its pairing button, then add it in the phone's Bluetooth settings.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = { context.open(Settings.ACTION_BLUETOOTH_SETTINGS) }) { Text("Bluetooth settings") }
            }
            controllers.forEach { pad ->
                val learned = remember(pad) { PadMappings(context).hasLearned(pad) }
                Text(pad.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    when {
                        learned -> "Buttons set up by you"
                        isNintendoLayout(pad.vendorId, pad.name) -> "Switch layout detected"
                        else -> "Xbox layout detected"
                    } + ". If A and B are swapped or buttons do the wrong thing, set them up.",
                    style = MaterialTheme.typography.bodySmall,
                    color = NovaColors.TextSecondary,
                )
                OutlinedButton(onClick = { onSetUpController(pad) }) { Text("Set up buttons") }
            }
        }

        SectionCard("Keyboard and mouse") {
            Text(
                "Pair them in the phone's Bluetooth settings or plug them in with a USB-C adapter.\n" +
                    "• Menu: point and click, right-click = back, or arrows, Enter and Esc. Type to search.\n" +
                    "• Games: typing goes straight to the game, clicks act as taps. The mouse needs “Controller shortcuts” below.\n" +
                    "• In a game: Ctrl+Alt + R = recentre, + / − = size, ↑ / ↓ = distance, M = menu, C = direct mouse for PC games.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        SectionCard("Permissions for games") {
            Permission(
                "Display over other apps", "Needed to show a game on the virtual screen.", overlayAllowed,
            ) {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")),
                )
            }
            Permission(
                "Controller shortcuts (recommended)",
                "Opens other apps without taking the phone out, lets the Home button recentre, resize and leave them, and the mouse or controller click in them. Without it, Home closes the game. In Accessibility, choose “ShineView controller shortcuts”. " +
                    "If the switch is greyed out: App info → ⋮ → Allow restricted settings.",
                shortcutsOn,
            ) { context.startActivity(NovaAccessibilityService.settingsIntent()) }
        }

        SectionCard("Headset") {
            Text(
                "Centre the phone on the thin line, then turn the headset's wheels until the picture is sharp. " +
                    "“Fit headset” fine-tunes it while you wear it, with the controller or by swiping.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onFitHeadset, modifier = Modifier.weight(1f)) { Text("Fit headset") }
                OutlinedButton(onClick = onAdvanced, modifier = Modifier.weight(1f)) { Text("Advanced") }
            }
            TextButton(onClick = onSensorTest) { Text("Motion sensor test") }
        }

        SectionCard("Home screen and windows") {
            Permission(
                "Use ShineView as home screen", "Pressing Home then shows ShineView with all your apps. You can switch back here at any time.",
                isHome, on = "On ✓",
            ) { askHome.launch(HomeActivity.chooseIntent(context)) }
            if (isHome) TextButton(onClick = { askHome.launch(HomeActivity.chooseIntent(context)) }) { Text("Use another home screen") }
            Permission(
                "Floating windows in VR",
                when (shizuku) {
                    ShizukuStatus.NotInstalled -> "Opens several apps side by side in VR. Needs the free helper app Shizuku: install it first."
                    ShizukuStatus.PermissionRequired, ShizukuStatus.PermissionDenied -> "Shizuku is running. Allow ShineView to use it."
                    else -> "Open Shizuku and start it with “Wireless debugging”. Needed again after every restart of the phone."
                },
                shizuku.authorized, on = "Ready ✓",
                off = when (shizuku) {
                    ShizukuStatus.NotInstalled -> "Install"
                    ShizukuStatus.PermissionRequired, ShizukuStatus.PermissionDenied -> "Allow"
                    else -> "Open"
                },
            ) { (context as? android.app.Activity)?.let { WindowSetupPage.openShizuku(it, shizuku) } }
        }

        SectionCard("Good to know") {
            Text(
                "• Laptop: start “ShineView Laptop” there, then open Laptop in VR.\n" +
                    "• Terminal: a Linux command line with Termux's programs, built in.\n" +
                    "• NewPipe: Share a video → ShineView plays it in VR.\n" +
                    "• Look away from the screen for 3 seconds to recentre it.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            "Version ${BuildConfig.VERSION_NAME} · GPL-3.0 · Built on NovaVR, Google Cardboard, NewPipe Extractor, LibretroDroid, libretro cores and Termux",
            style = MaterialTheme.typography.bodySmall,
            color = NovaColors.TextSecondary,
        )
    }
}

/** Emulators and games on this phone, last played first. */
@Composable
private fun GameRow(onStart: (String) -> Unit) {
    val context = LocalContext.current
    val apps by produceState(emptyList<GameApp>()) {
        value = withContext(Dispatchers.IO) { GameApps(context).installed() }
    }
    if (apps.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
        apps.forEach { app ->
            Column(
                Modifier.width(88.dp).clip(MaterialTheme.shapes.medium)
                    .clickable(onClickLabel = "Play in VR") { onStart(app.packageName) }.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                app.icon?.let { Image(it.asImageBitmap(), contentDescription = null, Modifier.size(48.dp)) }
                Text(app.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun Context.open(action: String) = runCatching { startActivity(Intent(action)) }

@Composable
private fun BigButton(title: String, subtitle: String, icon: Int, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().height(76.dp),
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.buttonColors(containerColor = NovaColors.Accent),
    ) {
        Icon(painterResource(icon), contentDescription = null)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, maxLines = 1)
        }
    }
}

/** Only in the "full" build. */
@Composable
private fun IncludedAppsCard() {
    val context = LocalContext.current
    val included = remember { IncludedApps(context) }
    val apps = remember { included.list() }
    if (apps.isEmpty()) return
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(apps.filter(included::isInstalled)) }
    var busy by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        installed = apps.filter(included::isInstalled)
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                installed = apps.filter(included::isInstalled)
            }
        }
        val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    SectionCard("Included apps") {
        apps.forEach { app ->
            Permission(
                app.name, "${app.purpose} GPL-3.0, source: ${app.source}", app in installed,
                on = "Installed ✓", off = if (busy) "Wait…" else "Install",
            ) {
                if (!busy) scope.launch {
                    busy = true
                    try { included.install(app) } finally { busy = false }
                }
            }
        }
    }
}

@Composable
private fun Permission(title: String, why: String, granted: Boolean, on: String = "On ✓", off: String = "Turn on", onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(why, style = MaterialTheme.typography.bodySmall, color = NovaColors.TextSecondary)
        }
        Spacer(Modifier.width(12.dp))
        if (granted) Text(on, color = NovaColors.Success) else TextButton(onClick = onOpen) { Text(off) }
    }
}

/** Asks for each button by its printed name, so any clone's numbering works. */
class PadWizard(val device: InputDevice, private val mappings: PadMappings, private val onFinished: () -> Unit) {
    private val order = listOf(
        Pad.CONFIRM, Pad.BACK, Pad.SEARCH, Pad.RECENTER, Pad.L, Pad.R, Pad.ZL, Pad.ZR, Pad.MENU,
    )
    private val learned = LinkedHashMap<Int, Pad>()
    private var step by mutableStateOf(0)
    var warning by mutableStateOf<String?>(null)
        private set

    val current: Pad get() = order[step.coerceAtMost(order.lastIndex)]
    val progress: String get() = "${(step + 1).coerceAtMost(order.size)} of ${order.size}"

    fun onKey(event: KeyEvent): Boolean {
        if (event.device?.descriptor != device.descriptor || !KeyEvent.isGamepadButton(event.keyCode)) return false
        if (event.action != KeyEvent.ACTION_DOWN || event.repeatCount > 0) return true
        if (event.keyCode in learned) {
            warning = "That button is already used for ${learned[event.keyCode]?.label}."
            return true
        }
        learned[event.keyCode] = current
        next()
        return true
    }

    fun skip() = next()

    private fun next() {
        warning = null
        if (step == order.lastIndex) {
            if (learned.isNotEmpty()) mappings.save(device, learned)
            onFinished()
        } else {
            step++
        }
    }

    fun useAutomatic() {
        mappings.clear(device)
        onFinished()
    }
}

@Composable
fun PadWizardScreen(wizard: PadWizard, onBack: () -> Unit) {
    val hint = when (wizard.current) {
        Pad.MENU -> "On Xbox controllers: Menu (☰)"
        Pad.ZL -> "On Xbox controllers: LT. If nothing happens, skip it."
        Pad.ZR -> "On Xbox controllers: RT. If nothing happens, skip it."
        else -> "Press the button with this letter printed on it."
    }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        ScreenTitleBar("Set up buttons", onBack)
        Text(wizard.device.name, color = NovaColors.TextSecondary)
        Text("Press  ${wizard.current.label}", style = MaterialTheme.typography.headlineLarge)
        Text(hint, style = MaterialTheme.typography.bodyLarge)
        Text(wizard.progress, color = NovaColors.TextSecondary)
        wizard.warning?.let { Text(it, color = NovaColors.Warning) }
        OutlinedButton(onClick = wizard::skip) { Text("Skip this button") }
        TextButton(onClick = wizard::useAutomatic) { Text("Use automatic detection instead") }
    }
}
