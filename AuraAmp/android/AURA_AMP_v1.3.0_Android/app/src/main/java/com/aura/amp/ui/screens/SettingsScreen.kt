package com.aura.amp.ui.screens

import com.aura.amp.repository.parsePairingQr
import com.aura.amp.repository.QrCameraPermissionRequired
import com.aura.amp.i18n.tr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.AuraConnectManager
import com.aura.amp.data.FollowManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.MobileAuraGuard
import com.aura.amp.repository.AmcServerInfo
import com.aura.amp.repository.AmcLibrarySummary
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.repository.PlexManager
import com.aura.amp.repository.PlexUser
import com.aura.amp.repository.EmbyManager
import com.aura.amp.repository.EmbyUser
import com.aura.amp.repository.JellyfinManager
import com.aura.amp.repository.JellyfinUser
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    onOpenAbout: (highlightAudioQuality: Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var importingLocalFiles by remember { mutableStateOf(false) }
    var localImportStatus by remember { mutableStateOf("") }
    val localAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            importingLocalFiles = true
            val summary = LocalAudioManager.importFiles(context, uris)
            importingLocalFiles = false
            localImportStatus = when {
                summary.imported > 0 && summary.skipped > 0 -> tr("%s imported, %s skipped", summary.imported, summary.skipped)
                summary.imported > 0 -> "${summary.imported} local ${if (summary.imported == 1) "file" else "files"} imported"
                else -> tr("No supported audio files were imported")
            }
        }
    }

    // Plex State
    var plexPinId by remember { mutableLongStateOf(0L) }
    var plexPinCode by remember { mutableStateOf<String?>(null) }
    var plexUsers by remember { mutableStateOf<List<PlexUser>>(emptyList()) }
    var selectedPlexUser by remember { mutableStateOf(UserPreferences.getPlexUserName(context)) }
    var isGeneratingPin by remember { mutableStateOf(false) }
    var isVerifyingPin by remember { mutableStateOf(false) }

    // AuraCore & Embedded Modules State
    val tailnet = remember(context) { MobileAuraGuard.tailnet(context) }
    val tailnetStatus by tailnet.status.collectAsState()
    var tailnetBusy by remember { mutableStateOf(false) }
    var guardWanted by remember { mutableStateOf(MobileAuraGuard.wanted(context)) }
    var guardActive by remember { mutableStateOf(MobileAuraGuard.active(context)) }
    var guardBusy by remember { mutableStateOf(false) }
    var auraCoreConnected by remember { mutableStateOf(UserPreferences.isAuraCoreConnected(context)) }
    var auraCoreServerUrl by remember { mutableStateOf(UserPreferences.getAuraCoreServerUrl(context)) }
    var auraCoreServerName by remember { mutableStateOf(UserPreferences.getAuraCoreServerName(context)) }
    var auraCoreVersion by remember { mutableStateOf(UserPreferences.getAuraCoreVersion(context)) }
    var auraCoreUrlInput by remember { mutableStateOf(UserPreferences.getAuraCoreServerUrl(context)) }
    var auraCoreCodeInput by remember { mutableStateOf("") }
    var auraSyncEnabled by remember { mutableStateOf(UserPreferences.isAuraSyncEnabled(context)) }
    var manualPeerAddress by remember { mutableStateOf("") }
    var manualPeerCode by remember { mutableStateOf("") }
    var isDiscoveringAuraCore by remember { mutableStateOf(false) }
    var isPairingAuraCore by remember { mutableStateOf(false) }
    var isSyncingAuraCore by remember { mutableStateOf(false) }
    var auraCoreDiscoveredServers by remember { mutableStateOf<List<AmcServerInfo>>(emptyList()) }
    var auraCoreStatusMsg by remember { mutableStateOf("") }
    val amcSummaryFlow by AmcManager.librarySummary.collectAsState()
    var amcSummary by remember { mutableStateOf<AmcLibrarySummary?>(amcSummaryFlow) }
    val syncStatus by AuraSyncManager.syncStatus.collectAsState()
    val auraProfiles by AuraSyncManager.profiles.collectAsState()
    val activeAuraProfile by AuraSyncManager.activeProfile.collectAsState()
    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    val followedArtists by FollowManager.followedArtists.collectAsState()

    LaunchedEffect(auraCoreConnected) {
        if (auraCoreConnected) {
            guardActive = MobileAuraGuard.ensureEnrolled(context)
            val res = AmcManager.fetchLibrarySummary(context)
            if (res.isSuccess) {
                amcSummary = res.getOrNull()
            }
            AuraSyncManager.pullAndMerge(context)
            auraCoreVersion = UserPreferences.getAuraCoreVersion(context)
        } else if (auraCoreUrlInput.isBlank()) {
            val profile = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                no.aura.connect.pairing.AndroidCoreProfiles.readPeer(context, no.aura.connect.pairing.AuraApp.Amp)
            }
            if (profile != null && auraCoreUrlInput.isBlank()) auraCoreUrlInput = profile.address
        }
    }

    // Eclipse Deezer ARL State
    var deezerArlInput by remember { mutableStateOf(UserPreferences.getDeezerArlToken(context)) }
    var deezerArlSaved by remember { mutableStateOf(UserPreferences.getDeezerArlToken(context).isNotBlank()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(scrollState)
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row {
            Text(com.aura.amp.i18n.twoTone("App Settings").first, style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(com.aura.amp.i18n.twoTone("App Settings").second, style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
        }

        AppearanceCard(context)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("AuraGuard", color = AuraTextPrimary)
            androidx.compose.material3.Switch(checked = guardWanted, enabled = !guardBusy, onCheckedChange = { enabled ->
                guardBusy = true
                scope.launch {
                    try {
                        if (MobileAuraGuard.setWanted(context, enabled)) {
                            guardWanted = enabled
                            guardActive = MobileAuraGuard.active(context)
                            if (auraCoreConnected) AuraSyncManager.startRealtimeSync(context)
                        } else {
                            auraCoreStatusMsg = "Kunne ikke oppdatere AuraGuard."
                        }
                    } finally { guardBusy = false }
                }
            })
        }

        // Language Picker (English default + 14 languages matching AuraBox)
        LanguagePickerCard(context)

        // Section 1: Unified AuraConnect & AuraSync (One-time pairing, Manual Sync, Admin Backup)
        val pairedPeers by AuraConnectManager.pairedTvs.collectAsState()
        var isBackingUp by remember { mutableStateOf(false) }
        val isAdminUser = syncStatus.canManageProfiles || syncStatus.activeProfileId == "p_admin"
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr("AuraConnect & AuraSync"),
                            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = if (auraCoreConnected) {
                                "${auraCoreServerName.ifBlank { "AuraCore" }} • ${amcSummary?.tracks ?: 0} ${tr("Songs").lowercase()}"
                            } else {
                                tr("One-time pairing for encrypted sync, casting, and remote control.")
                            },
                            style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                        )
                    }
                    if (auraCoreConnected) {
                        Surface(shape = RoundedCornerShape(99.dp), color = Color(0x222ECC71)) {
                            Text(
                                text = tr("Active"),
                                color = AuraStatusGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (auraCoreConnected) {
                    val plainUrl = UserPreferences.getAuraCorePlainUrl(context)
                    val connectionType = when {
                        guardActive -> "AuraGuard (TLS-pinned)"
                        UserPreferences.getAuraCorePin(context).isNotBlank() -> "HTTPS (TLS-pinned)"
                        else -> "LAN"
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${tr("Connected")} · ${auraCoreServerName.ifBlank { "AuraCore" }}",
                            color = AuraTextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "${tr("Connection")}: $connectionType",
                            color = AuraTextSecondary,
                            fontSize = 12.sp
                        )
                        Text(
                            text = "${tr("Local URL")}: ${plainUrl.ifBlank { auraCoreServerUrl }}",
                            color = AuraTextSecondary,
                            fontSize = 11.5.sp
                        )
                        if (auraCoreServerUrl.isNotBlank() && auraCoreServerUrl != plainUrl) {
                            Text(
                                text = "${tr("Secure URL")}: $auraCoreServerUrl",
                                color = AuraTextSecondary,
                                fontSize = 11.5.sp
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "AuraGuard:",
                                color = AuraTextPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when {
                                    guardActive -> tr("Protected with AuraGuard.")
                                    !guardWanted -> "AuraGuard er slått av."
                                    MobileAuraGuard.available(context) -> tr("AuraGuard is waiting for activation.")
                                    else -> tr("AuraGuard is not available on this device.")
                                },
                                color = if (guardActive) AuraStatusGreen else AuraTextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    // Innebygd Tailscale er deaktivert i klientappene. Brukere benytter den vanlige Tailscale-appen ved behov.

                    val linkedProfileName = activeAuraProfile?.name
                        ?: syncStatus.activeProfileName.ifBlank { UserPreferences.getAuraCoreProfileName(context) }
                            .ifBlank { syncStatus.activeProfileId }
                    Text(
                        text = "$linkedProfileName • ${likedTracks.size} likes • ${userPlaylists.size} playlists • ${followedArtists.size} artists",
                        fontSize = 12.sp,
                        color = AuraTextSecondary
                    )
                    if (auraProfiles.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(auraProfiles) { profile ->
                                val selected = profile.profileId == syncStatus.activeProfileId
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = when {
                                        selected -> AuraOrangeAccent
                                        profile.granted -> AuraPill
                                        else -> Color(0x22FFFFFF)
                                    },
                                    modifier = Modifier.clickable(enabled = profile.granted && !isSyncingAuraCore) {
                                        scope.launch {
                                            isSyncingAuraCore = true
                                            val res = AuraSyncManager.selectAuraCoreProfile(context, profile.profileId)
                                            isSyncingAuraCore = false
                                            auraCoreStatusMsg = if (res.isSuccess) "${profile.name} synced." else res.exceptionOrNull()?.message ?: "Profile switch failed."
                                        }
                                    }
                                ) {
                                    Text(
                                        text = buildString {
                                            if (profile.avatar.isNotBlank()) append("${profile.avatar} ")
                                            append(profile.name)
                                            if (!profile.granted) append(" 🔒")
                                        },
                                        fontSize = 11.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) AuraOnAccent else if (profile.granted) AuraTextPrimary else AuraTextSecondary,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (syncStatus.lastSyncedAt > 0L) {
                        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(syncStatus.lastSyncedAt))
                        Text(text = tr("Last synced: %s", timeStr), fontSize = 11.sp, color = AuraOrangeAccent)
                    }

                    // Minimal actions: Manual Sync (users), Manual System Backup (Admin only), Unpair
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    isSyncingAuraCore = true
                                    val res = AuraSyncManager.pullAndMerge(context, force = true)
                                    AmcManager.fetchLibrarySummary(context).getOrNull()?.let { amcSummary = it }
                                    auraCoreVersion = UserPreferences.getAuraCoreVersion(context)
                                    isSyncingAuraCore = false
                                    auraCoreStatusMsg = if (res.isSuccess) tr("AuraSync done!") else tr("Sync failed: %s", res.exceptionOrNull()?.message)
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                            enabled = !isSyncingAuraCore
                        ) {
                            Text(if (isSyncingAuraCore) "…" else tr("Sync Now"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent)
                        }

                        if (isAdminUser) {
                            Button(
                                onClick = {
                                    scope.launch {
                                        isBackingUp = true
                                        val res = AuraSyncManager.createSystemBackup(context)
                                        isBackingUp = false
                                        auraCoreStatusMsg = res.getOrElse { it.message ?: "Backup failed." }
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f),
                                enabled = !isBackingUp
                            ) {
                                Text(if (isBackingUp) "…" else tr("System Backup"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            }
                        }
                    }

                    com.aura.amp.ui.components.BuyMeACoffeeCard()

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scope.launch {
                                    isPairingAuraCore = true
                                    auraCoreStatusMsg = tr("Checking AuraServer connection…")
                                    val verify = AmcManager.verifySessionAndEpoch(context)
                                    val sum = AmcManager.fetchLibrarySummary(context)
                                    if (sum.isSuccess) amcSummary = sum.getOrNull()
                                    isPairingAuraCore = false
                                    auraCoreStatusMsg = if (verify.isSuccess) {
                                        tr("Reconnected to %s!", auraCoreServerName.ifBlank { "AuraServer" })
                                    } else {
                                        verify.exceptionOrNull()?.message ?: tr("Reconnect failed.")
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f),
                            enabled = !isPairingAuraCore
                        ) {
                            Text(tr("Reconnect"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        }
                        Button(
                            onClick = {
                                scope.launch {
                                    AmcManager.unpair(context)
                                    guardActive = false
                                    auraCoreConnected = false
                                    auraCoreServerUrl = ""
                                    auraCoreServerName = ""
                                    amcSummary = null
                                    auraCoreStatusMsg = tr("Disconnected from AuraServer.")
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE74C3C)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(tr("Disconnect"), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Text(
                        text = tr("Connect to your own AuraCore server on the home network (for example port 8989). This gives you AuraMusic Engine, AuraSync (profile sync) and the TV remote."),
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary, lineHeight = 17.sp)
                    )

                    Button(
                        onClick = {
                            val activity = context as? com.aura.amp.MainActivity ?: return@Button
                            scope.launch {
                                try {
                                    auraCoreStatusMsg = tr("Opening QR scanner …")
                                    val raw = activity.scanCoreQr()
                                    if (raw == null) {
                                        auraCoreStatusMsg = tr("Scan cancelled.")
                                        return@launch
                                    }
                                    val offer = parsePairingQr(raw)
                                    if (offer == null) {
                                        auraCoreStatusMsg = tr("QR code is invalid or expired. Create a new one in AuraCore.")
                                        return@launch
                                    }
                                    isPairingAuraCore = true
                                    auraCoreStatusMsg = tr("Connecting to AuraCore …")
                                    val stableDeviceId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
                                    val devIdentity = UserPreferences.ensureAuraCoreDeviceIdentity(context)
                                    val res = AmcManager.claimCode(
                                        offer.address, offer.code, deviceId = stableDeviceId, qrOffer = offer,
                                        deviceType = no.aura.connect.tailnet.tailnetDeviceType(context),
                                        publicKeySpkiBase64 = devIdentity.publicKeySpkiBase64,
                                    )
                                    isPairingAuraCore = false
                                    if (res.isSuccess) {
                                        val pair = res.getOrThrow()
                                        UserPreferences.saveAuraCoreConnection(context, pair.baseUrl, pair.token, pair.serverId, pair.serverName,
                                            plainUrl = pair.plainUrl, pin = pair.pin)
                                        AmcManager.renewDeviceCertificate(context)
                                        guardActive = MobileAuraGuard.ensureEnrolled(context)
                                        auraCoreConnected = true
                                        auraCoreServerUrl = pair.baseUrl
                                        auraCoreServerName = pair.serverName
                                        auraCoreStatusMsg = tr("Connected to AuraCore!")

                                        val sumRes = AmcManager.fetchLibrarySummary(context)
                                        if (sumRes.isSuccess) amcSummary = sumRes.getOrNull()
                                        AuraSyncManager.pullAndMerge(context, force = true)
                                        AuraSyncManager.startRealtimeSync(context)
                                        auraCoreVersion = UserPreferences.getAuraCoreVersion(context)
                                    } else {
                                        auraCoreStatusMsg = res.exceptionOrNull()?.message ?: tr("Pairing failed.")
                                    }
                                } catch (_: QrCameraPermissionRequired) {
                                    auraCoreStatusMsg = tr("Allow AuraAmp to use the camera to scan the QR code.")
                                } catch (e: Exception) {
                                    auraCoreStatusMsg = e.message ?: tr("Could not open QR scanner.")
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isPairingAuraCore
                    ) {
                        Text(tr("📷 Scan AuraCore QR Code"), fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                isDiscoveringAuraCore = true
                                auraCoreStatusMsg = tr("Scanning local network for AuraServer (UDP 47132)…")
                                auraCoreDiscoveredServers = AmcManager.discoverServers(3000, context)
                                isDiscoveringAuraCore = false
                                if (auraCoreDiscoveredServers.isEmpty()) {
                                    auraCoreStatusMsg = tr("No AuraServer found on LAN. Enter LAN IP (e.g. https://192.168.10.248:8443) or Tailscale address.")
                                } else {
                                    auraCoreStatusMsg = tr("Found %s AuraServer instance(s).", auraCoreDiscoveredServers.size)
                                    if (auraCoreDiscoveredServers.size == 1) {
                                        auraCoreUrlInput = auraCoreDiscoveredServers.first().baseUrl
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isDiscoveringAuraCore
                    ) {
                        Text(if (isDiscoveringAuraCore) tr("Searching Wi-Fi …") else tr("✨ Scan Local Network for AuraServer"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }

                    if (auraCoreDiscoveredServers.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(tr("Found on the network:"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            auraCoreDiscoveredServers.forEach { server ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(AuraSurfaceVariant)
                                        .clickable { auraCoreUrlInput = server.baseUrl }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(server.serverName, fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 13.sp)
                                        Text(server.baseUrl, fontSize = 11.sp, color = AuraTextSecondary)
                                    }
                                    Text(tr("Use →"), color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = auraCoreUrlInput,
                        onValueChange = { auraCoreUrlInput = it },
                        label = { Text(tr("AuraServer address (https://192.168.x.x:8443 or Tailscale)")) },
                        placeholder = { Text("https://192.168.10.248:8443 or host.ts.net", color = AuraTextSecondary) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    OutlinedTextField(
                        value = auraCoreCodeInput,
                        onValueChange = { auraCoreCodeInput = it.take(6) },
                        label = { Text(tr("6-digit pairing code from AuraCore")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    Button(
                        onClick = {
                            if (auraCoreUrlInput.isBlank() || auraCoreCodeInput.isBlank()) {
                                auraCoreStatusMsg = tr("Enter both the server address and the 6-digit code.")
                                return@Button
                            }
                            scope.launch {
                                isPairingAuraCore = true
                                auraCoreStatusMsg = tr("Connecting to AuraCore …")
                                val stableDeviceId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
                                val devIdentity = UserPreferences.ensureAuraCoreDeviceIdentity(context)
                                val res = AmcManager.claimCode(
                                    auraCoreUrlInput, auraCoreCodeInput, deviceId = stableDeviceId,
                                    deviceType = no.aura.connect.tailnet.tailnetDeviceType(context),
                                    publicKeySpkiBase64 = devIdentity.publicKeySpkiBase64,
                                )
                                isPairingAuraCore = false
                                if (res.isSuccess) {
                                    val pair = res.getOrThrow()
                                    UserPreferences.saveAuraCoreConnection(context, pair.baseUrl, pair.token, pair.serverId, pair.serverName,
                                        plainUrl = pair.plainUrl, pin = pair.pin)
                                    AmcManager.renewDeviceCertificate(context)
                                    guardActive = MobileAuraGuard.ensureEnrolled(context)
                                    auraCoreConnected = true
                                    auraCoreServerUrl = pair.baseUrl
                                    auraCoreServerName = pair.serverName
                                    auraCoreStatusMsg = tr("Connected to AuraCore!")

                                    // Run initial library, profile-match & bidirectional sync pull + live SSE stream
                                    val sumRes = AmcManager.fetchLibrarySummary(context)
                                    if (sumRes.isSuccess) amcSummary = sumRes.getOrNull()
                                    AuraSyncManager.pullAndMerge(context, force = true)
                                    AuraSyncManager.startRealtimeSync(context)
                                    auraCoreVersion = UserPreferences.getAuraCoreVersion(context)
                                } else {
                                    auraCoreStatusMsg = res.exceptionOrNull()?.message ?: tr("Pairing failed.")
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isPairingAuraCore
                    ) {
                        Text(if (isPairingAuraCore) tr("Connecting …") else tr("🔗 Connect to AuraCore"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                }

                if (auraCoreStatusMsg.isNotBlank()) {
                    Text(
                        text = auraCoreStatusMsg,
                        style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Medium)
                    )
                }
            }
        }

        // Section 1a: Direct Local Devices (AuraConnect P2P — always available, even without AuraServer)
        val discoveredPeers by AuraConnectManager.devices.collectAsState()
        val peerPhase by AuraConnectManager.phase.collectAsState()
        val peerMessage by AuraConnectManager.message.collectAsState()
        val phonePairingPin by AuraConnectManager.pairingCode.collectAsState()
        val phoneEndpoint by AuraConnectManager.localEndpoint.collectAsState()
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tr("Direct Local Devices (AuraConnect)"),
                            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = tr("Connect directly to Desktop, TV, or another phone without AuraServer."),
                            style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            AuraConnectManager.init(context)
                            AuraConnectManager.scan(forceFromSettings = true)
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (peerPhase == AuraConnectManager.Phase.SCANNING) tr("Scanning…") else tr("Find Local Devices"),
                            fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent
                        )
                    }
                    Button(
                        onClick = {
                            AuraConnectManager.init(context)
                            if (phonePairingPin == null) AuraConnectManager.openPairingWindow()
                            else AuraConnectManager.closePairingWindow()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            if (phonePairingPin == null) tr("Show Pairing Code") else tr("Hide Code"),
                            fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary
                        )
                    }
                }

                if (phonePairingPin != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .border(1.dp, AuraOrangeAccent, RoundedCornerShape(12.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(tr("Pair to this phone using code:"), fontSize = 12.sp, color = AuraTextSecondary)
                        Text(phonePairingPin.orEmpty(), fontSize = 26.sp, fontWeight = FontWeight.Black, color = AuraOrangeAccent, letterSpacing = 4.sp)
                        phoneEndpoint?.takeIf { it.isNotBlank() }?.let { ep ->
                            Text("${tr("Address")}: $ep", fontSize = 11.5.sp, color = AuraTextPrimary)
                        }
                    }
                }

                val unpairedPeers = discoveredPeers.filter { dev -> pairedPeers.none { it.deviceId == dev.deviceId } }
                if (unpairedPeers.isNotEmpty()) {
                    Text(tr("Available devices on this network:"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    unpairedPeers.forEach { dev ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(AuraSurfaceVariant)
                                .clickable {
                                    manualPeerAddress = "${dev.host}:${dev.port}"
                                    AuraConnectManager.select(dev)
                                    AuraConnectManager.openRemote()
                                }
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dev.name, fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 13.sp)
                                Text("${dev.host}:${dev.port} • ${dev.platform.name}", fontSize = 11.sp, color = AuraTextSecondary)
                            }
                            Text(tr("Pair →"), color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = manualPeerAddress,
                        onValueChange = { manualPeerAddress = it },
                        label = { Text(tr("Device IP:47131 or Tailscale")) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AuraOrangeAccent, unfocusedBorderColor = AuraPill),
                    )
                    OutlinedTextField(
                        value = manualPeerCode,
                        onValueChange = { manualPeerCode = it.filter { ch -> ch.isDigit() }.take(6) },
                        label = { Text(tr("PIN")) },
                        singleLine = true,
                        modifier = Modifier.width(105.dp),
                        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = AuraOrangeAccent, unfocusedBorderColor = AuraPill),
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            AuraConnectManager.init(context)
                            val target = AuraConnectManager.addManual(manualPeerAddress)
                            if (target != null) {
                                AuraConnectManager.connect(target, manualPeerCode, sendArl = false)
                            }
                        },
                        enabled = manualPeerAddress.isNotBlank() && manualPeerCode.length == 6,
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(tr("Pair Device"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                    Button(
                        onClick = { AuraConnectManager.openRemote() },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(tr("Remote Control"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    }
                }

                if (pairedPeers.isNotEmpty()) {
                    Text(tr("Trusted devices (%s):", pairedPeers.size), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    pairedPeers.forEach { tv ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(AuraSurfaceVariant)
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tv.name, fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 13.sp)
                                val stateLabel = if (tv.isConnected) tr("Connected") else tr("Available")
                                Text("${tv.device.host}:${tv.device.port} • $stateLabel", fontSize = 11.sp,
                                    color = if (tv.isConnected) AuraStatusGreen else AuraTextSecondary)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = {
                                    AuraConnectManager.playOn(tv)
                                    AuraConnectManager.openRemote()
                                }) {
                                    Text(tr("Connect"), color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                                TextButton(onClick = { AuraConnectManager.forget(tv) }) {
                                    Text(tr("Remove"), color = Color(0xFFE74C3C), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }

                peerMessage?.takeIf { it.isNotBlank() }?.let { msg ->
                    Text(msg, style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent))
                }
            }
        }

        // Section 1ab: AuraSync (works directly P2P or via AuraServer)
        val lastSyncedDisplayMs = syncStatus.lastSyncedAt.takeIf { it > 0L } ?: UserPreferences.getAuraSyncLastAt(context)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(tr("AuraSync"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                        val targets = buildList {
                            if (auraCoreConnected) add("AuraServer")
                            if (pairedPeers.isNotEmpty()) add("${pairedPeers.size} ${tr("trusted device(s)")}")
                        }
                        Text(
                            text = if (targets.isEmpty()) tr("Pair an AuraServer or local device to sync playlists, likes, history & ARL.")
                            else tr("Sync targets: %s", targets.joinToString(" + ")),
                            style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
                        )
                    }
                    Switch(
                        checked = auraSyncEnabled,
                        onCheckedChange = { enabled ->
                            auraSyncEnabled = enabled
                            UserPreferences.setAuraSyncEnabled(context, enabled)
                        },
                    )
                }

                if (lastSyncedDisplayMs > 0L) {
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastSyncedDisplayMs))
                    Text(tr("Last synced: %s", timeStr), fontSize = 12.sp, color = AuraOrangeAccent)
                }
                Text(
                    "${userPlaylists.size} playlists • ${likedTracks.size} liked • ${followedArtists.size} followed",
                    fontSize = 11.5.sp,
                    color = AuraTextSecondary,
                )
                Button(
                    onClick = {
                        scope.launch {
                            isSyncingAuraCore = true
                            val res = AuraSyncManager.syncAll(context)
                            if (auraCoreConnected) {
                                AmcManager.fetchLibrarySummary(context).getOrNull()?.let { amcSummary = it }
                            }
                            isSyncingAuraCore = false
                            auraCoreStatusMsg = res.getOrElse { it.message ?: tr("Sync failed.") }
                        }
                    },
                    enabled = auraSyncEnabled && !isSyncingAuraCore && (auraCoreConnected || pairedPeers.isNotEmpty()),
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (isSyncingAuraCore) tr("Syncing…") else tr("Sync Now"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                }
                if (syncStatus.message.isNotBlank()) {
                    Text(syncStatus.message, fontSize = 12.sp, color = AuraTextSecondary)
                }
            }
        }

        // Section 1b: Transfer from… (for users who started fresh and want to import from another Aura app or device)
        TransferFromCard(
            context = context,
            auraCoreConnected = auraCoreConnected,
            pairedDevices = pairedPeers,
        )

        // Section 2: Plex Media Server (AuraOS PIN Flow)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = tr("2. Plex Media Server • AuraOS PIN Flow"),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = tr("Connect via Plex OAuth PIN. Generate PIN, claim at plex.tv/link, and choose user profile."),
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                Button(
                    onClick = {
                        scope.launch {
                            isGeneratingPin = true
                            val pinResp = PlexManager.generatePin()
                            if (pinResp != null) {
                                plexPinId = pinResp.id
                                plexPinCode = pinResp.code
                            }
                            isGeneratingPin = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5A00D)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isGeneratingPin
                ) {
                    Text(if (isGeneratingPin) tr("Generating PIN...") else tr("✨ Generate PIN"), fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                }

                // In-Page PIN Box
                if (plexPinCode != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AuraOrangeAccent, RoundedCornerShape(16.dp))
                            .background(AuraSurfaceVariant)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(tr("YOUR PLEX PIN CODE:"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                        Text(
                            text = plexPinCode!!,
                            style = TextStyle(fontSize = 42.sp, fontWeight = FontWeight.Black, color = AuraOrangeAccent)
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(plexPinCode!!))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(tr("📋 Copy"), color = AuraOnAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }

                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(plexPinCode!!))
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://plex.tv/link"))
                                    context.startActivity(intent)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C303E)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(tr("🔗 Connect ↗"), color = AuraTextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    isVerifyingPin = true
                                    val authToken = PlexManager.pollPin(plexPinId)
                                    if (authToken != null) {
                                        UserPreferences.setPlexAuthToken(context, authToken)
                                        val users = PlexManager.fetchUsers(authToken)
                                        plexUsers = users
                                        if (users.isNotEmpty()) {
                                            selectedPlexUser = users[0].name
                                            UserPreferences.setPlexUserName(context, users[0].name)
                                        }
                                    }
                                    isVerifyingPin = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF27AE60)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isVerifyingPin
                        ) {
                            Text(if (isVerifyingPin) "Verifying..." else tr("✓ Verify Connection"), color = AuraTextPrimary, fontWeight = FontWeight.Bold)
                        }

                        if (plexUsers.isNotEmpty()) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(tr("Select Plex User Profile:"), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                                plexUsers.forEach { u ->
                                    Button(
                                        onClick = {
                                            selectedPlexUser = u.name
                                            UserPreferences.setPlexUserName(context, u.name)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = if (selectedPlexUser == u.name) AuraOrangeAccent else AuraPill),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(u.name, color = (if (selectedPlexUser == u.name) AuraOnAccent else AuraTextPrimary))
                                    }
                                }
                            }
                        }

                        if (selectedPlexUser.isNotBlank()) {
                            Text(
                                text = tr("🟢 Connected Plex User: %s", selectedPlexUser),
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraStatusGreen)
                            )
                        }
                    }
                }
            }
        }

        Text(tr("Music Sources"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
        EmbySettingsCard(context)
        JellyfinSettingsCard(context)
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(tr("Local Files"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(tr("Import music stored on this device. Select multiple MP3, WAV or M4A files at once."),
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                Button(onClick = { localAudioPicker.launch(arrayOf("audio/*")) }, enabled = !importingLocalFiles,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent), modifier = Modifier.fillMaxWidth()) {
                    Text(if (importingLocalFiles) "Importing…" else tr("Choose files from device"), color = AuraOnAccent, fontWeight = FontWeight.Bold)
                }
                if (localImportStatus.isNotBlank()) Text(localImportStatus, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            }
        }

        // Section 3: Eclipse / Deezer ARL Integration
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = tr("3. Secondary Source • Eclipse / Deezer ARL"),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = tr("Enter your Deezer ARL token to construct your Eclipse manifest endpoint."),
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                // Mask Deezer ARL token so ONLY the first 5 characters are shown and the rest are hidden
                val arlMaskTransformation = remember {
                    VisualTransformation { text ->
                        val raw = text.text
                        val masked = if (raw.length <= 5) raw else raw.take(5) + "•".repeat(raw.length - 5)
                        TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
                    }
                }

                OutlinedTextField(
                    value = deezerArlInput,
                    onValueChange = { deezerArlInput = it },
                    label = { Text(tr("Deezer ARL Token"), color = AuraTextSecondary) },
                    singleLine = true,
                    visualTransformation = arlMaskTransformation,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = AuraOrangeAccent,
                        unfocusedBorderColor = AuraFieldBorder
                    )
                )

                Button(
                    onClick = {
                        val token = deezerArlInput.trim()
                        UserPreferences.setDeezerArlToken(context, token)
                        deezerArlSaved = token.isNotBlank()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(tr("＋ Save Deezer ARL Token"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                }

                if (deezerArlSaved) {
                    val savedPreview = deezerArlInput.trim().let { t ->
                        if (t.length <= 5) t else t.take(5) + "••••••••"
                    }
                    Text(
                        text = tr("🟢 Connected • Eclipse (Deezer ARL)") + " ($savedPreview)",
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraStatusGreen)
                    )
                }
            }
        }

        // Section 4: Audio Quality (Streaming & Download) — persisted in UserPreferences & forced on Deezer/Eclipse
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = tr("4. Audio Quality (Streaming & Download)"),
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = tr("Select preferred streaming and offline download quality."),
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                var selectedQuality by remember {
                    mutableStateOf(UserPreferences.getPreferredAudioQuality(context))
                }

                UserPreferences.AudioQuality.entries.forEach { q ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedQuality = q
                                UserPreferences.setPreferredAudioQuality(context, q)
                            }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (q == UserPreferences.AudioQuality.LOSSLESS_FLAC) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Lossless FLAC",
                                    style = TextStyle(fontSize = 14.sp, color = AuraTextPrimary)
                                )
                                Text(
                                    text = "(ingen garanti)",
                                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(AuraOrangeAccent.copy(alpha = 0.14f))
                                        .border(1.dp, AuraOrangeAccent.copy(alpha = 0.85f), CircleShape)
                                        .clickable { onOpenAbout(true) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "?",
                                        style = TextStyle(
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = AuraOrangeAccent
                                        )
                                    )
                                }
                            }
                        } else {
                            Text(q.label, style = TextStyle(fontSize = 14.sp, color = AuraTextPrimary))
                        }
                        RadioButton(
                            selected = selectedQuality == q,
                            onClick = {
                                selectedQuality = q
                                UserPreferences.setPreferredAudioQuality(context, q)
                            },
                            colors = RadioButtonDefaults.colors(selectedColor = AuraOrangeAccent)
                        )
                    }
                }
            }
        }
        // Section 5: Streaming services (Spotify, Apple Music, YouTube Music) — catalog + Deezer matching
        com.aura.amp.ui.components.StreamingSourcesCard()

        // Section 6: About AuraAmp & Audio Quality FAQ
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp))
                .clickable { onOpenAbout(false) },
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = "About AuraAmp",
                        style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Text(
                        text = "Versjon ${com.aura.amp.BuildConfig.VERSION_NAME} • Lydkvalitet & Lossless FLAC-info",
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(AuraOrangeAccent.copy(alpha = 0.14f))
                        .border(1.dp, AuraOrangeAccent.copy(alpha = 0.7f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "?",
                        style = TextStyle(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = AuraOrangeAccent
                        )
                    )
                }
            }
        }

    }
}

/** Palette switch: the new slate look, or the original "Classic" colours (nothing else changes). */
@Composable
private fun AppearanceCard(context: android.content.Context) {
    val current = AuraPalette.id
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Appearance"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(tr("Switch colours any time — only the look changes, every feature stays."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(AuraPaletteId.SLATE to "Slate (new)", AuraPaletteId.CLASSIC to "Classic").forEach { (id, label) ->
                    val selected = current == id
                    val swatch = if (id == AuraPaletteId.CLASSIC) AuraPalette.CLASSIC else AuraPalette.SLATE
                    Row(
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(if (selected) AuraOrangeAccent.copy(alpha = 0.18f) else AuraPill)
                            .border(1.dp, if (selected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(14.dp))
                            .clickable { AuraPalette.select(context, id) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(swatch.diagonalStart, swatch.diagonalEnd))))
                        Text(label, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmbySettingsCard(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(UserPreferences.getEmbyServerUrl(context)) }
    var username by remember { mutableStateOf(UserPreferences.getEmbyUserName(context)) }
    var password by remember { mutableStateOf("") }
    var selectedUserId by remember { mutableStateOf(UserPreferences.getEmbyUserId(context)) }
    var users by remember { mutableStateOf<List<EmbyUser>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(UserPreferences.isEmbyConnected(context)) }
    var status by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Emby Media Server"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(tr("Connect to your Emby server and browse the music available to your account."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Server address")) }, placeholder = { Text("https://emby.example.com") }, singleLine = true)
            OutlinedTextField(value = username, onValueChange = { username = it; selectedUserId = "" }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Username")) }, singleLine = true)
            if (users.isNotEmpty()) {
                Text(tr("Available Emby users"), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                users.forEach { user ->
                    TextButton(onClick = { username = user.name; selectedUserId = user.id }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (selectedUserId == user.id) "✓ ${user.name}" else user.name,
                            color = if (selectedUserId == user.id) AuraOrangeAccent else Color.White)
                    }
                }
            }
            OutlinedTextField(value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Password")) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button(onClick = {
                scope.launch {
                    busy = true
                    selectedUserId = ""
                    users = EmbyManager.fetchUsers(serverUrl)
                    status = if (users.isEmpty()) "No public users found; enter the account name to sign in." else tr("Choose a user, then enter its password.")
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraPill)) {
                Text(if (busy) tr("Loading users…") else tr("Load available users"), color = AuraTextPrimary)
            }
            Button(onClick = {
                scope.launch {
                    busy = true
                    val result = EmbyManager.authenticate(serverUrl, username, password)
                    if (result != null && (selectedUserId.isBlank() || result.userId == selectedUserId)) {
                        UserPreferences.saveEmbyConnection(context, serverUrl, result.token, result.userId, result.userName)
                        username = result.userName
                        selectedUserId = result.userId
                        password = ""
                        connected = true
                        status = "Connected as ${result.userName}."
                    } else {
                        connected = false
                        status = if (result == null) tr("Could not sign in. Check the server address, username and password.")
                            else tr("That login returned a different user than the selected Emby profile.")
                    }
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent)) {
                Text(if (busy) "Connecting…" else tr("Connect Emby"), color = AuraOnAccent, fontWeight = FontWeight.Bold)
            }
            if (connected) Text(tr("Connected • %s", UserPreferences.getEmbyUserName(context)), color = AuraStatusGreen)
            if (status.isNotBlank()) Text(status, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            if (connected) TextButton(onClick = {
                UserPreferences.clearEmbyConnection(context)
                connected = false
                users = emptyList()
                status = "Emby disconnected."
            }) { Text(tr("Disconnect Emby"), color = AuraTextSecondary) }
        }
    }
}

@Composable
private fun JellyfinSettingsCard(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(UserPreferences.getJellyfinServerUrl(context)) }
    var username by remember { mutableStateOf(UserPreferences.getJellyfinUserName(context)) }
    var password by remember { mutableStateOf("") }
    var selectedUserId by remember { mutableStateOf(UserPreferences.getJellyfinUserId(context)) }
    var users by remember { mutableStateOf<List<JellyfinUser>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(UserPreferences.isJellyfinConnected(context)) }
    var status by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Jellyfin Media Server"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(tr("Connect to your Jellyfin server and browse the music available to your account."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Server address")) }, placeholder = { Text("https://jellyfin.example.com") }, singleLine = true)
            OutlinedTextField(value = username, onValueChange = { username = it; selectedUserId = "" }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Username")) }, singleLine = true)
            if (users.isNotEmpty()) {
                Text(tr("Available Jellyfin users"), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                users.forEach { user ->
                    TextButton(onClick = { username = user.name; selectedUserId = user.id }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (selectedUserId == user.id) "✓ ${user.name}" else user.name,
                            color = if (selectedUserId == user.id) AuraOrangeAccent else Color.White)
                    }
                }
            }
            OutlinedTextField(value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text(tr("Password")) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button(onClick = {
                scope.launch {
                    busy = true
                    selectedUserId = ""
                    users = JellyfinManager.fetchUsers(serverUrl)
                    status = if (users.isEmpty()) "No public users found; enter the account name to sign in." else tr("Choose a user, then enter its password.")
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraPill)) {
                Text(if (busy) tr("Loading users…") else tr("Load available users"), color = AuraTextPrimary)
            }
            Button(onClick = {
                scope.launch {
                    busy = true
                    val result = JellyfinManager.authenticate(serverUrl, username, password)
                    if (result != null && (selectedUserId.isBlank() || result.userId == selectedUserId)) {
                        UserPreferences.saveJellyfinConnection(context, serverUrl, result.token, result.userId, result.userName)
                        username = result.userName
                        selectedUserId = result.userId
                        password = ""
                        connected = true
                        status = "Connected as ${result.userName}."
                    } else {
                        connected = false
                        status = if (result == null) tr("Could not sign in. Check the server address, username and password.")
                            else tr("That login returned a different user than the selected Jellyfin profile.")
                    }
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent)) {
                Text(if (busy) "Connecting…" else tr("Connect Jellyfin"), color = AuraOnAccent, fontWeight = FontWeight.Bold)
            }
            if (connected) Text(tr("Connected • %s", UserPreferences.getJellyfinUserName(context)), color = AuraStatusGreen)
            if (status.isNotBlank()) Text(status, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            if (connected) TextButton(onClick = {
                UserPreferences.clearJellyfinConnection(context)
                connected = false
                users = emptyList()
                status = "Jellyfin disconnected."
            }) { Text(tr("Disconnect Jellyfin"), color = AuraTextSecondary) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LanguagePickerCard(context: android.content.Context) {
    val activeLang = com.aura.amp.i18n.I18n.language
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = tr("Language"),
                style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            )
            Text(
                text = tr("App language."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                no.aura.connect.model.AuraLanguage.entries.forEach { lang ->
                    val selected = lang.code == activeLang
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (selected) Color(0xFF8BE2BC) else AuraSurfaceVariant)
                            .clickable { UserPreferences.setAppLanguage(context, lang.code) }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = lang.nativeName,
                            color = if (selected) Color(0xFF0A1F18) else AuraTextPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferFromCard(
    context: android.content.Context,
    auraCoreConnected: Boolean,
    pairedDevices: List<AuraConnectManager.PairedTv>,
) {
    val scope = rememberCoroutineScope()
    var localApps by remember { mutableStateOf<List<no.aura.connect.handoff.InstalledAuraApp>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        localApps = runCatching { AuraConnectManager.handoffProvider?.discoverLocalApps().orEmpty() }.getOrDefault(emptyList())
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard),
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = tr("Transfer from…"),
                style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            )
            Text(
                text = tr("Import profile, credentials, and settings from another Aura app or device."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
            )

            if (auraCoreConnected) {
                Button(
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            busy = true
                            val res = AuraSyncManager.pullAndMerge(context, force = true)
                            status = if (res.isSuccess) tr("Transfer complete!") else res.exceptionOrNull()?.message ?: "Transfer failed."
                            busy = false
                        }
                    },
                ) {
                    Text(tr("Transfer from %s", "AuraCore"), color = AuraOnAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            localApps.forEach { installed ->
                Button(
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            busy = true
                            val snap = AuraConnectManager.handoffProvider?.importFromApp(installed.packageId)?.getOrNull()
                            if (snap != null) {
                                AuraSyncManager.importSnapshot(context, snap)
                                status = tr("Transfer complete!")
                            } else {
                                status = "Transfer failed."
                            }
                            busy = false
                        }
                    },
                ) {
                    Text(tr("Transfer from %s", installed.displayName), color = AuraOnAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            pairedDevices.forEach { dev ->
                Button(
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        scope.launch {
                            busy = true
                            val snap = AuraConnectManager.syncModule?.pullSnapshot(dev.deviceId)
                            if (snap != null) {
                                AuraSyncManager.importSnapshot(context, snap)
                                status = tr("Transfer complete!")
                            } else {
                                status = "No snapshot returned from ${dev.name}."
                            }
                            busy = false
                        }
                    },
                ) {
                    Text(tr("Transfer from %s", dev.name), color = AuraTextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }

            if (!auraCoreConnected && localApps.isEmpty() && pairedDevices.isEmpty()) {
                Text(tr("No other Aura apps or devices found yet."), color = AuraTextSecondary, fontSize = 12.sp)
            }

            if (status.isNotBlank()) {
                Text(status, color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}
