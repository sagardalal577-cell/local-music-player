package com.example.localmusicplayer

import android.os.Build
import android.os.Bundle
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import com.example.localmusicplayer.player.PlayerViewModel
import com.example.localmusicplayer.ui.LibraryScreens

class MainActivity : ComponentActivity() {
    private lateinit var playerViewModel: PlayerViewModel

    private val requestAudioPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) playerViewModel.refreshLibrary()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        preferHighRefreshRate()
        playerViewModel = ViewModelProvider(this)[PlayerViewModel::class.java]
        if (savedInstanceState == null) {
            handleIncomingAudioIntent(intent)
        }
        setContent {
            LibraryScreens(playerViewModel)
        }
        requestAudioPermissionIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingAudioIntent(intent)
    }

    private fun handleIncomingAudioIntent(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW) return
        val uri: Uri? = intent.data
        if (uri == null) {
            playerViewModel.reportUiError("The selected audio file has no readable URI.")
            return
        }
        if (
            uri.scheme == "content" &&
            (intent.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0
        ) {
            val grantFlags = intent.flags and (
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            if (grantFlags != 0) {
                runCatching {
                    contentResolver.takePersistableUriPermission(uri, grantFlags)
                }.onFailure { exception ->
                    Log.w(TAG, "Unable to persist the external audio URI permission.", exception)
                }
            }
        }
        playerViewModel.playUri(uri)
    }

    private fun requestAudioPermissionIfNeeded() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            requestAudioPermission.launch(permission)
        }
    }

    private fun preferHighRefreshRate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                preferredRefreshRate = TARGET_REFRESH_RATE_HZ
            }
        }
    }

    private companion object {
        const val TAG = "MainActivity"
        const val TARGET_REFRESH_RATE_HZ = 120f
    }
}
