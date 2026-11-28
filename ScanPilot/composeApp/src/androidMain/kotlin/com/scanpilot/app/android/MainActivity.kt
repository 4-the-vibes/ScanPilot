package com.scanpilot.app.android

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.scanpilot.app.AppController
import com.scanpilot.app.ui.App
import kotlinx.coroutines.CompletableDeferred

/** Keeps the connection alive across rotations: the controller lives in the Application. */
class ScanPilotApp : Application() {
    lateinit var platform: AndroidPlatform
    lateinit var controller: AppController

    override fun onCreate() {
        super.onCreate()
        platform = AndroidPlatform(this)
        controller = AppController(platform)
    }
}

class MainActivity : ComponentActivity() {
    private var pending: CompletableDeferred<Boolean>? = null

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        pending?.complete(result.values.all { it })
        pending = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ScanPilotApp
        app.platform.activity = this
        app.platform.permissionRequester = { perms ->
            val d = CompletableDeferred<Boolean>()
            runOnUiThread { pending = d; permissionLauncher.launch(perms) }
            d.await()
        }
        val wide = resources.configuration.smallestScreenWidthDp >= 600
        setContent { App(app.controller, wide) }
    }

    override fun onDestroy() {
        val app = application as ScanPilotApp
        if (app.platform.activity === this) { app.platform.activity = null; app.platform.permissionRequester = null }
        super.onDestroy()
    }
}
