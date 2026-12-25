/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.launcher

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.novavr.app.R
import org.novavr.app.ui.theme.NovaColors
import java.util.Date

@Composable
fun LauncherScreen(model: LauncherModel, homePresses: Int, onEnterVr: () -> Unit, onSettings: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    DisposableEffect(model) {
        val stop = model.watch { version++ }
        onDispose { stop() }
    }
    val apps by produceState(emptyList<LauncherEntry>(), version) {
        value = withContext(Dispatchers.IO) { model.load() }
    }
    var favourites by remember { mutableStateOf(model.favourites) }
    var search by rememberSaveable { mutableStateOf("") }
    val grid = rememberLazyGridState()
    val focus = LocalFocusManager.current
    LaunchedEffect(homePresses) {
        search = ""
        focus.clearFocus()
        grid.scrollToItem(0)
    }
    // Home is the last screen: Back only leaves the search.
    BackHandler { search = ""; focus.clearFocus() }

    val found = apps.filter { it.name.contains(search.trim(), ignoreCase = true) }
    val pinned = favourites.mapNotNull { id -> apps.firstOrNull { it.id == id } }
    val toggle = { entry: LauncherEntry ->
        favourites = if (entry.id in favourites) favourites - entry.id else favourites + entry.id
        model.favourites = favourites
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(84.dp),
        state = grid,
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Clock(Modifier.weight(1f))
                TextButton(onClick = onSettings) { Text("ShineView settings") }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Button(
                onClick = onEnterVr,
                modifier = Modifier.fillMaxWidth().height(64.dp),
                shape = MaterialTheme.shapes.large,
                colors = ButtonDefaults.buttonColors(containerColor = NovaColors.Accent),
            ) {
                Icon(painterResource(R.drawable.ic_vr), contentDescription = null)
                Spacer(Modifier.width(12.dp))
                Text("Enter VR", style = MaterialTheme.typography.titleMedium)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search apps") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { found.firstOrNull()?.let(model::open) }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (search.isBlank() && pinned.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Heading("Favourites") }
            items(pinned, key = { "pinned ${it.id}" }) { AppIcon(it, model, pinned = true, onToggle = toggle) }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Heading(if (search.isBlank()) "All apps" else "Found") }
        items(found, key = { it.id }) { AppIcon(it, model, pinned = it.id in favourites, onToggle = toggle) }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = NovaColors.TextSecondary, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Clock(modifier: Modifier) {
    val context = LocalContext.current
    val now by produceState(Date()) {
        while (true) {
            value = Date()
            delay(60_000 - System.currentTimeMillis() % 60_000)
        }
    }
    Column(modifier) {
        Text(DateFormat.getTimeFormat(context).format(now), style = MaterialTheme.typography.displaySmall)
        Text(DateFormat.getLongDateFormat(context).format(now), color = NovaColors.TextSecondary)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppIcon(entry: LauncherEntry, model: LauncherModel, pinned: Boolean, onToggle: (LauncherEntry) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                .combinedClickable(onLongClick = { menu = true }, onLongClickLabel = "Options") { model.open(entry) }
                .padding(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (entry.icon != null) {
                Image(entry.icon.asImageBitmap(), contentDescription = null, Modifier.size(52.dp))
            } else {
                Spacer(Modifier.size(52.dp))
            }
            Text(
                entry.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp),
            )
        }
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            fun act(action: () -> Unit) = { menu = false; action() }
            DropdownMenuItem({ Text(if (pinned) "Remove from favourites" else "Add to favourites") }, act { onToggle(entry) })
            DropdownMenuItem({ Text("App info") }, act { model.showInfo(entry) })
            DropdownMenuItem({ Text("Uninstall") }, act { model.uninstall(entry) })
        }
    }
}
