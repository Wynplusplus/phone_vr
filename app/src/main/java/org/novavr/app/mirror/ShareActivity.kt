/*
 * ShineView, based on NovaVR.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package org.novavr.app.mirror

import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import org.novavr.app.theater.TheaterActivity

/** Invisible: opens Android's sharing dialog and hands the answer to [ScreenMirrorService]. */
class ShareActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        Log.i("ShineView-Share", "sharing allowed=${result.resultCode == RESULT_OK}")
        if (result.resultCode == RESULT_OK && data != null) {
            ScreenMirrorService.requestedApp = intent.getStringExtra(EXTRA_PACKAGE)
            ContextCompat.startForegroundService(this, ScreenMirrorService.startIntent(this, result.resultCode, data))
        } else {
            startActivity(TheaterActivity.intent(this))
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the dialog is already open
        ask.launch(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }

    companion object {
        const val EXTRA_PACKAGE = "package"
    }
}
