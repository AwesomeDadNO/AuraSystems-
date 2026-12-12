package com.aura.amp

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.aura.amp.data.AuraNotificationManager
import com.aura.amp.data.DownloadManager
import com.aura.amp.repository.SpotifyAuthManager
import com.aura.amp.ui.theme.AuraAmpTheme
import com.aura.amp.ui.screens.MainScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(Dispatchers.Main)

    private var qrReceiver: ((Result<String?>) -> Unit)? = null
    private val qrLauncher = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        val receiver = qrReceiver
        qrReceiver = null
        val denied = result.originalIntent?.getBooleanExtra(com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true
        receiver?.invoke(if (denied) Result.failure(com.aura.amp.repository.QrCameraPermissionRequired()) else Result.success(result.contents))
    }

    suspend fun scanCoreQr(): String? = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        if (qrReceiver != null) {
            continuation.resumeWith(Result.failure(IllegalStateException("QR scanner is already open")))
        } else {
            val receiver: (Result<String?>) -> Unit = { if (continuation.isActive) continuation.resumeWith(it) }
            qrReceiver = receiver
            continuation.invokeOnCancellation { if (qrReceiver === receiver) qrReceiver = null }
            try {
                qrLauncher.launch(
                    com.journeyapps.barcodescanner.ScanOptions()
                        .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                        .setPrompt(com.aura.amp.i18n.tr("Scan the pairing QR code in AuraCore"))
                        .setBeepEnabled(false)
                        .setBarcodeImageEnabled(false)
                )
            } catch (error: Exception) {
                if (qrReceiver === receiver) qrReceiver = null
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }
        }
    }

    override fun onDestroy() {
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        scope.launch(Dispatchers.IO) {
            val nativeLoaded = no.aura.sdk.AuraSdkBridge.isNativeLoaded
            val protocolVersion = no.aura.sdk.AuraSdkBridge.protocolVersion()
            android.util.Log.i(
                "AuraSdkBridge",
                "AuraSdkBridge runtime check: isNativeLoaded=$nativeLoaded protocolVersion=$protocolVersion",
            )
        }
        com.aura.amp.data.UserPreferences.migrateAuraCoreTrustState(applicationContext)
        com.aura.amp.data.UserPreferences.publishAuraCoreProfile(this)
        com.aura.amp.repository.MobileAuraGuard.offerSiblingBroker(applicationContext)
        scope.launch {
            while (true) {
                if (com.aura.amp.repository.MobileAuraGuard.connectFromSibling(applicationContext)) {
                    com.aura.amp.repository.AuraSyncManager.startRealtimeSync(applicationContext)
                }
                com.aura.amp.repository.MobileAuraGuard.ensureEnrolled(applicationContext)
                kotlinx.coroutines.delay(30_000)
            }
        }
        DownloadManager.init(applicationContext)
        AuraNotificationManager.init(applicationContext)
        com.aura.amp.player.AuraEqualizerManager.init(applicationContext)
        SpotifyAuthManager.init(applicationContext)
        com.aura.amp.ui.theme.AuraPalette.init(applicationContext)

        // Request System Notification permission on Android 13+ (SDK 33)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        handleIntent(intent)
        
        setContent {
            AuraAmpTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        com.aura.amp.repository.AuraSyncManager.syncIfStale(applicationContext)
        scope.launch {
            AuraNotificationManager.checkFollowedArtistsNewReleases(applicationContext)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AuraWidgetEngine.EXTRA_OPEN_PLAYER, false) == true) {
            AuraWidgetEngine.requestOpenPlayer()
            intent.removeExtra(AuraWidgetEngine.EXTRA_OPEN_PLAYER)
        }
        val uri = intent?.data
        if (uri != null && uri.scheme == "auraamp" && uri.host == "spotify") {
            val code = uri.getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                val state = uri.getQueryParameter("state")
                scope.launch {
                    SpotifyAuthManager.handleOAuthCallback(applicationContext, code, state)
                }
            }
        }
    }
}
