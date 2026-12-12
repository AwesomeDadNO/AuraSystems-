package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.AuraCoreConnectionInfo
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.AuraSyncSnapshot
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.EclipseStatus
import no.aura.amp.desktop.core.MediaServerKind
import no.aura.amp.desktop.core.MediaServerStatus
import no.aura.amp.desktop.core.PendingSasPrompt
import no.aura.amp.desktop.core.PlexPinState
import no.aura.amp.desktop.i18n.AuraAmpI18n
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.ScreensaverSelectionMode
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import no.aura.amp.desktop.ui.components.auraTvFocusable
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.model.AuraLanguage

data class ServerExtraActions(
    val onReconnectCore: () -> Unit = {},
    val onToggleAuraSync: (Boolean) -> Unit = {},
    val onConnectPairedDevice: (AuraPlayDevice) -> Unit = {},
)

val LocalServerExtraActions = androidx.compose.runtime.staticCompositionLocalOf { ServerExtraActions() }

/**
 * Clean, streamlined Settings screen for AuraAmp Desktop & Android TV:
 *  1. Language (English default + 14 translations matching AuraBox)
 *  2. AuraConnect & AuraSync (one-time pairing, manual Sync Now for users, manual System Backup for Admin)
 *  3. Transfer from… (import from another installed Aura app, paired device, or AuraCore)
 *  4. Audio Output (Local DAC + paired AuraPlay receivers & AuraSpeakers)
 *  5. Deezer via Eclipse, Media Servers, and Local Audio
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ServerDeviceScreen(
    devices: List<OutputDevice>,
    onSelectOutput: (String) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    auraCoreInfo: AuraCoreConnectionInfo = AuraCoreConnectionInfo(),
    discoveredCoreServers: List<DiscoveredCoreServer> = emptyList(),
    isBusyCore: Boolean = false,
    coreFeedback: String? = null,
    onDiscoverCore: () -> Unit = {},
    onActivateAuraGuard: (Boolean) -> Unit = {},
    onTailnetAction: (Boolean) -> Unit = {},
    onPairCore: (baseUrl: String, code: String) -> Unit = { _, _ -> },
    syncSnapshot: AuraSyncSnapshot = AuraSyncSnapshot(),
    onSyncCore: () -> Unit = {},
    onUnpairCore: () -> Unit = {},
    isAdmin: Boolean = true,
    onCreateSystemBackup: () -> Unit = {},
    localHandoffApps: List<InstalledAuraApp> = emptyList(),
    pairedAuraPlayDevices: List<AuraPlayDevice> = emptyList(),
    onRefreshTransferSources: () -> Unit = {},
    onTransferFromApp: (packageId: String) -> Unit = {},
    onTransferFromDevice: (AuraPlayDevice) -> Unit = {},
    onTransferFromCore: () -> Unit = {},
    onForgetPairedDevice: (String) -> Unit = {},
    onSelectLanguage: (AuraLanguage) -> Unit = {},
    eclipseStatus: EclipseStatus = EclipseStatus(),
    eclipseFeedback: String? = null,
    isBusyEclipse: Boolean = false,
    onSaveDeezerArl: (String) -> Unit = {},
    onClearDeezerArl: () -> Unit = {},
    plexStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.PLEX),
    jellyfinStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.JELLYFIN),
    embyStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.EMBY),
    plexPin: PlexPinState? = null,
    mediaServerFeedback: String? = null,
    isBusyMediaServer: Boolean = false,
    onStartPlexPin: () -> Unit = {},
    onPollPlexPin: (Long) -> Unit = {},
    onConnectJellyfin: (url: String, user: String, pass: String) -> Unit = { _, _, _ -> },
    onConnectEmby: (url: String, user: String, pass: String) -> Unit = { _, _, _ -> },
    onDisconnectMediaServer: (MediaServerKind) -> Unit = {},
    discoveredAuraPlay: List<AuraPlayDevice> = emptyList(),
    auraPlayStatus: String? = null,
    auraPlayReceiverReady: Boolean = false,
    isAuraPlayConnected: Boolean = false,
    pendingSas: PendingSasPrompt? = null,
    onScanAuraPlay: () -> Unit = {},
    onPairAuraPlay: (AuraPlayDevice, String) -> Unit = { _, _ -> },
    onPairManualAuraPlay: (hostPort: String, code: String) -> Unit = { _, _ -> },
    onSendPlaylistsToTv: () -> Unit = {},
    onSendArlToTv: () -> Unit = {},
    onConfirmSas: (Boolean) -> Unit = {},
    auraPlayPairingCode: String? = null,
    auraPlayLocalEndpoint: String? = null,
    onOpenAuraPlayPairing: () -> Unit = {},
    onCloseAuraPlayPairing: () -> Unit = {},
    localTracksCount: Int = 0,
    isVlcAvailable: Boolean = true,
    isTvMode: Boolean = false,
    onToggleTvMode: () -> Unit = {},
    screensaverIdleMinutes: Int = 0,
    screensaverMode: String = "random",
    selectedScreensaverId: String = "sunset_train",
    onSelectScreensaverIdle: (Int) -> Unit = {},
    onSelectScreensaverMode: (String) -> Unit = {},
    onSelectScreensaverWallpaper: (String) -> Unit = {},
    onLaunchScreensaver: () -> Unit = {},
    onOpenLocalFiles: () -> Unit = {},
    onOpenLocalFolder: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var serverUrlInput by remember(auraCoreInfo.baseUrl, discoveredCoreServers) {
        mutableStateOf(
            auraCoreInfo.plainUrl.ifBlank {
                auraCoreInfo.baseUrl.ifBlank {
                    discoveredCoreServers.firstOrNull()?.baseUrl.orEmpty()
                }
            }
        )
    }
    var pairingCodeInput by remember { mutableStateOf("") }
    var localDeviceUrlInput by remember { mutableStateOf("") }
    var localDeviceCodeInput by remember { mutableStateOf("") }
    var showPairPanel by remember { mutableStateOf(false) }
    val serverExtra = LocalServerExtraActions.current
    var arlInput by remember { mutableStateOf("") }

    var selectedMediaTab by remember { mutableStateOf(MediaServerKind.PLEX) }
    var jfUrl by remember { mutableStateOf(jellyfinStatus.serverUrl.ifBlank { "http://192.168.1.10:8096" }) }
    var jfUser by remember { mutableStateOf(jellyfinStatus.userName) }
    var jfPass by remember { mutableStateOf("") }
    var embyUrl by remember { mutableStateOf(embyStatus.serverUrl.ifBlank { "http://192.168.1.10:8096" }) }
    var embyUser by remember { mutableStateOf(embyStatus.userName) }
    var embyPass by remember { mutableStateOf("") }

    val selectedLanguage = AuraAmpI18n.language

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = if (isTvMode) 16.dp else 24.dp,
                end = if (isTvMode) 20.dp else 34.dp,
                top = if (isTvMode) 12.dp else 20.dp,
            ),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isTvMode) 10.dp else 12.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = t("Settings").uppercase(),
                        color = AuraColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.1.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (auraCoreInfo.connected && auraCoreInfo.serverName.isNotBlank()) {
                            "${t("Settings")} • ${auraCoreInfo.serverName}"
                        } else {
                            t("Settings")
                        },
                        color = AuraColors.TextPrimary,
                        fontSize = if (isTvMode) 32.sp else 42.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.0).sp,
                    )
                }

                SecondaryActionChip(
                    label = if (isTvMode) t("Desktop Mode") else t("TV Mode (Cmd+T)"),
                    icon = Icons.Rounded.DesktopWindows,
                    isTvMode = isTvMode,
                    onClick = onToggleTvMode,
                )
            }
        }

        // ---- 1. Language (15-language pill grid matching AuraBox) ----
        item(key = "language_card") {
            val shape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Language, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(18.dp))
                    Column {
                        Text(
                            text = t("Language"),
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = t("App language."),
                            color = AuraColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AuraLanguage.entries.forEachIndexed { idx, lang ->
                        val active = lang == selectedLanguage
                        Box(
                            modifier = Modifier
                                .then(
                                    if (idx == 0) {
                                        Modifier
                                            .focusRequester(contentFocusRequester)
                                            .focusProperties {
                                                up = topCardsFocusRequester
                                                left = railFocusRequester
                                            }
                                    } else {
                                        Modifier
                                    }
                                )
                                .auraTvFocusable(
                                    isTvMode = isTvMode,
                                    shape = CircleShape,
                                    onClick = { onSelectLanguage(lang) },
                                )
                                .background(
                                    if (active) Color(0xFF8BE2BC) else Color.White.copy(alpha = 0.06f),
                                    CircleShape,
                                )
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = lang.nativeName,
                                color = if (active) Color(0xFF0A1F18) else Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // ---- 2. Unified AuraConnect & AuraSync (One-time pairing, Manual Sync, Admin Backup) ----
        item(key = "auraconnect_unified_card") {
            val shape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(
                        1.dp,
                        if (auraCoreInfo.connected || pairedAuraPlayDevices.isNotEmpty()) AuraColors.AccentBorder else AuraColors.Hairline,
                        shape,
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = if (auraCoreInfo.tlsPinned) Icons.Rounded.Lock else Icons.Rounded.CastConnected,
                            contentDescription = null,
                            tint = AuraColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = t("AuraConnect & AuraSync"),
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = if (auraCoreInfo.connected) {
                                    "${auraCoreInfo.serverName.ifBlank { "AuraCore" }}  •  ${t("Paired")}  •  ${pairedAuraPlayDevices.size} ${t("Paired Devices").lowercase()}"
                                } else {
                                    t("One-time pairing for encrypted sync, casting, and remote control.")
                                },
                                color = AuraColors.TextSecondary,
                                fontSize = 12.5.sp,
                            )
                        }
                    }

                    // Minimal, clean action set: Sync Now (all users), System Backup (Admin only), Pair Device (one-time)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (auraCoreInfo.connected || pairedAuraPlayDevices.isNotEmpty()) {
                            AccentChipButton(
                                label = if (isBusyCore) t("Syncing…") else t("Sync Now"),
                                isTvMode = isTvMode,
                                onClick = onSyncCore,
                            )
                        }
                        if (isAdmin && auraCoreInfo.connected) {
                            SecondaryActionChip(
                                label = t("System Backup"),
                                icon = Icons.Rounded.Backup,
                                isTvMode = isTvMode,
                                onClick = onCreateSystemBackup,
                            )
                        }
                        SecondaryActionChip(
                            label = if (showPairPanel) t("Close") else t("Pair Device"),
                            icon = Icons.Rounded.Devices,
                            isTvMode = isTvMode,
                            onClick = {
                                showPairPanel = !showPairPanel
                                if (showPairPanel) {
                                    onDiscoverCore()
                                    onScanAuraPlay()
                                } else {
                                    onCloseAuraPlayPairing()
                                }
                            },
                        )
                    }
                }

                // One-time pairing drawer (shown automatically if nothing is paired yet, or when user clicks Pair Device)
                if (showPairPanel || (!auraCoreInfo.connected && pairedAuraPlayDevices.isEmpty())) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black.copy(alpha = 0.22f))
                            .border(1.dp, AuraColors.Hairline, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!auraCoreInfo.connected) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "AuraServer (LAN / Tailscale)",
                                    color = Color.White,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                SecondaryActionChip(
                                    label = if (isBusyCore) t("Searching…") else t("Scan Network"),
                                    icon = Icons.Rounded.Refresh,
                                    isTvMode = isTvMode,
                                    onClick = onDiscoverCore,
                                )
                            }
                            if (discoveredCoreServers.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    discoveredCoreServers.forEach { srv ->
                                        SecondaryActionChip(
                                            label = "${srv.serverName} (${srv.baseUrl.removePrefix("https://").removePrefix("http://")})",
                                            icon = Icons.Rounded.Dns,
                                            isTvMode = isTvMode,
                                            onClick = { serverUrlInput = srv.baseUrl },
                                        )
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CompactField(
                                    value = serverUrlInput,
                                    onValueChange = { serverUrlInput = it },
                                    placeholder = "https://192.168.10.248:8443 or Tailscale",
                                    onFocusChanged = onTextInputFocusChanged,
                                    isTvMode = isTvMode,
                                    modifier = Modifier.weight(0.54f).focusProperties { left = railFocusRequester },
                                )
                                CompactField(
                                    value = pairingCodeInput,
                                    onValueChange = { pairingCodeInput = it.filter { ch -> ch.isDigit() }.take(6) },
                                    placeholder = t("Pairing code (6 digits)"),
                                    onFocusChanged = onTextInputFocusChanged,
                                    isTvMode = isTvMode,
                                    modifier = Modifier.weight(0.24f),
                                )
                                AccentChipButton(
                                    label = if (isBusyCore) t("Connecting…") else t("Pair AuraServer"),
                                    isTvMode = isTvMode,
                                    onClick = { onPairCore(serverUrlInput, pairingCodeInput) },
                                )
                            }
                        }

                        // Direct Local Devices (AuraConnect P2P — works with or without AuraServer)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Direkte lokale enheter (AuraConnect)",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            SecondaryActionChip(
                                label = t("Scan Local Devices"),
                                icon = Icons.Rounded.Refresh,
                                isTvMode = isTvMode,
                                onClick = onScanAuraPlay,
                            )
                        }

                        // This device's one-time pairing code (for pairing a phone/remote/TV TO this device once)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(t("This device's pairing code"), color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                auraPlayLocalEndpoint?.takeIf { it.isNotBlank() }?.let { ep ->
                                    Text(ep, color = AuraColors.TextSecondary, fontSize = 11.5.sp)
                                }
                            }
                            if (!auraPlayPairingCode.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.Black.copy(alpha = 0.45f))
                                        .border(1.5.dp, AuraColors.Accent, RoundedCornerShape(8.dp))
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text(
                                        text = auraPlayPairingCode,
                                        color = Color.White,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Black,
                                        letterSpacing = 3.sp,
                                    )
                                }
                            } else {
                                SecondaryActionChip(
                                    label = t("Show Code"),
                                    icon = Icons.Rounded.Key,
                                    isTvMode = isTvMode,
                                    onClick = onOpenAuraPlayPairing,
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CompactField(
                                value = localDeviceUrlInput,
                                onValueChange = { localDeviceUrlInput = it },
                                placeholder = "Enhet IP:47131 eller Tailscale",
                                onFocusChanged = onTextInputFocusChanged,
                                isTvMode = isTvMode,
                                modifier = Modifier.weight(0.54f),
                            )
                            CompactField(
                                value = localDeviceCodeInput,
                                onValueChange = { localDeviceCodeInput = it.filter { ch -> ch.isDigit() }.take(6) },
                                placeholder = t("6-digit code"),
                                onFocusChanged = onTextInputFocusChanged,
                                isTvMode = isTvMode,
                                modifier = Modifier.weight(0.24f),
                            )
                            AccentChipButton(
                                label = t("Pair Device"),
                                isTvMode = isTvMode,
                                onClick = {
                                    val codeToUse = localDeviceCodeInput.ifBlank { pairingCodeInput }
                                    onPairManualAuraPlay(localDeviceUrlInput, codeToUse)
                                },
                            )
                        }

                        val unpaired = discoveredAuraPlay.filter { !it.isPaired }
                        if (unpaired.isNotEmpty()) {
                            unpaired.forEach { dev ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text("${dev.name} (${dev.host}:${dev.port})", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                    SecondaryActionChip(
                                        label = t("Pair Device"),
                                        icon = Icons.Rounded.Devices,
                                        isTvMode = isTvMode,
                                        onClick = { onPairAuraPlay(dev, localDeviceCodeInput.ifBlank { pairingCodeInput }) },
                                    )
                                }
                            }
                        }
                    }
                }

                // Clean paired summary (AuraCore + paired devices)
                if (auraCoreInfo.connected) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${t("Connected")} · ${auraCoreInfo.serverName.ifBlank { "AuraCore" }}",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "${t("Connection")}: ${if (auraCoreInfo.guardActive) "AuraGuard (TLS-pinned)" else if (auraCoreInfo.tlsPinned) "HTTPS (TLS-pinned)" else "LAN"}  •  ${auraCoreInfo.tracksCount} ${t("Songs").lowercase()}",
                                    color = AuraColors.TextSecondary,
                                    fontSize = 12.sp,
                                )
                                Text(
                                    text = "${t("Local URL")}: ${auraCoreInfo.plainUrl.ifBlank { auraCoreInfo.baseUrl }}",
                                    color = AuraColors.TextSecondary,
                                    fontSize = 11.5.sp,
                                )
                                if (auraCoreInfo.baseUrl != auraCoreInfo.plainUrl && auraCoreInfo.baseUrl.isNotBlank()) {
                                    Text(
                                        text = "${t("Secure URL")}: ${auraCoreInfo.baseUrl}",
                                        color = AuraColors.TextSecondary,
                                        fontSize = 11.5.sp,
                                    )
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                SecondaryActionChip(label = t("Reconnect"), isTvMode = isTvMode, onClick = serverExtra.onReconnectCore)
                                SecondaryActionChip(label = t("Unpair"), isTvMode = isTvMode, onClick = onUnpairCore)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                text = "AuraGuard:",
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = when {
                                    auraCoreInfo.guardActive -> "Beskyttet med AuraGuard (aktiv)."
                                    auraCoreInfo.guardAvailable -> "AuraGuard klar for aktivering."
                                    else -> "Ikke konfigurert."
                                },
                                color = if (auraCoreInfo.guardActive) AuraColors.Accent else AuraColors.TextSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("AuraGuard")
                    androidx.compose.material3.Switch(
                        checked = auraCoreInfo.guardWanted, enabled = !isBusyCore, onCheckedChange = onActivateAuraGuard,
                    )
                }

                if (auraCoreInfo.tailnetStatus.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Innebygd Tailscale", fontSize = 17.sp)
                        Text(
                            auraCoreInfo.tailnetAddress?.let { "Tilkoblet. AuraCore er tilgjengelig via ${it.substringAfter("://")}." }
                                ?: when {
                                    !auraCoreInfo.connected -> "Koble til AuraCore først."
                                    auraCoreInfo.tailnetStatus == "Disconnected" -> "Nå AuraCore utenfor hjemmet uten Tailscale-appen."
                                    else -> auraCoreInfo.tailnetStatus
                                },
                            color = AuraColors.TextSecondary, fontSize = 14.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (auraCoreInfo.connected && auraCoreInfo.tailnetAddress == null) {
                                SecondaryActionChip(
                                    label = if (isBusyCore) "Kobler til …" else if (auraCoreInfo.tailnetConfigured) "Prøv igjen" else "Koble til via AuraCore",
                                    isTvMode = isTvMode,
                                    onClick = { if (!isBusyCore) onTailnetAction(true) },
                                )
                            }
                            if (auraCoreInfo.tailnetEnabled && auraCoreInfo.tailnetConfigured) {
                                SecondaryActionChip(label = "Slå av", isTvMode = isTvMode,
                                    onClick = { if (!isBusyCore) onTailnetAction(false) })
                            }
                        }
                    }
                }

                if (pairedAuraPlayDevices.isNotEmpty()) {
                    pairedAuraPlayDevices.forEach { peer ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.White.copy(alpha = 0.04f))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(peer.name, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                                val statusTag = if (peer.isConnected) t("Connected") else t("Paired")
                                Text("${peer.host}:${peer.port}  •  $statusTag", color = if (peer.isConnected) AuraColors.Accent else AuraColors.TextSecondary, fontSize = 11.5.sp)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                SecondaryActionChip(
                                    label = t("Connect / Remote"),
                                    icon = Icons.Rounded.CastConnected,
                                    isTvMode = isTvMode,
                                    onClick = { serverExtra.onConnectPairedDevice(peer) },
                                )
                                SecondaryActionChip(
                                    label = t("Sync"),
                                    icon = Icons.Rounded.Sync,
                                    isTvMode = isTvMode,
                                    onClick = { onTransferFromDevice(peer) },
                                )
                                SecondaryActionChip(
                                    label = t("Unpair"),
                                    isTvMode = isTvMode,
                                    onClick = { onForgetPairedDevice(peer.deviceId) },
                                )
                            }
                        }
                    }
                }

                // AuraSync Controls (Works with AuraServer and/or direct P2P devices)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.04f))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "AuraSync (${if (syncSnapshot.enabled) t("Active") else t("Disabled")})",
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val peersCount = pairedAuraPlayDevices.size + if (auraCoreInfo.connected) 1 else 0
                        val ageText = if (syncSnapshot.lastSyncedMs > 0L) {
                            val sec = ((no.aura.connect.util.currentTimeMillis() - syncSnapshot.lastSyncedMs) / 1000L).coerceAtLeast(0L)
                            if (sec < 60L) "nå nettopp" else "${sec / 60L} min siden"
                        } else {
                            "ikke synkronisert ennå"
                        }
                        Text(
                            text = "Mål: $peersCount • Sist: $ageText • ${syncSnapshot.statusMessage}",
                            color = if (syncSnapshot.errorMessage != null) Color(0xFFE57373) else AuraColors.TextSecondary,
                            fontSize = 11.5.sp,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.Switch(
                            checked = syncSnapshot.enabled,
                            onCheckedChange = serverExtra.onToggleAuraSync,
                        )
                        if (syncSnapshot.enabled && (auraCoreInfo.connected || pairedAuraPlayDevices.isNotEmpty())) {
                            AccentChipButton(
                                label = if (isBusyCore) t("Syncing…") else t("Sync Now"),
                                isTvMode = isTvMode,
                                onClick = onSyncCore,
                            )
                        }
                    }
                }

                val combinedFeedback = coreFeedback?.takeIf { it.isNotBlank() } ?: auraPlayStatus?.takeIf { it.isNotBlank() }
                if (!combinedFeedback.isNullOrBlank()) {
                    Text(text = combinedFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 3. Transfer from… (for users who started fresh and want to import later) ----
        item(key = "transfer_from_card") {
            val shape = RoundedCornerShape(12.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(t("Transfer from…"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Text(
                            t("Import profile, credentials, and settings from another Aura app or device."),
                            color = AuraColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                    SecondaryActionChip(
                        label = t("Scan"),
                        icon = Icons.Rounded.Refresh,
                        isTvMode = isTvMode,
                        onClick = onRefreshTransferSources,
                    )
                }

                if (auraCoreInfo.connected) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(auraCoreInfo.serverName.ifBlank { "AuraCore" }, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        AccentChipButton(
                            label = t("Transfer from %s", "AuraCore"),
                            isTvMode = isTvMode,
                            onClick = onTransferFromCore,
                        )
                    }
                }

                localHandoffApps.forEach { installed ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(installed.displayName, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            Text("${installed.activeProfileName} • ${installed.profileCount}", color = AuraColors.TextSecondary, fontSize = 11.5.sp)
                        }
                        AccentChipButton(
                            label = t("Transfer from %s", installed.displayName),
                            isTvMode = isTvMode,
                            onClick = { onTransferFromApp(installed.packageId) },
                        )
                    }
                }

                pairedAuraPlayDevices.forEach { peer ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(peer.name, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                            Text(peer.host, color = AuraColors.TextSecondary, fontSize = 11.5.sp)
                        }
                        SecondaryActionChip(
                            label = t("Transfer from %s", peer.name),
                            icon = Icons.Rounded.Sync,
                            isTvMode = isTvMode,
                            onClick = { onTransferFromDevice(peer) },
                        )
                    }
                }

                if (!auraCoreInfo.connected && localHandoffApps.isEmpty() && pairedAuraPlayDevices.isEmpty()) {
                    Text(
                        text = t("No other Aura apps or devices found on this device or network yet."),
                        color = AuraColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        // ---- 4. Deezer & Eclipse (ARL) ----
        item(key = "deezer_eclipse_card") {
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, if (eclipseStatus.connected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(18.dp))
                        Column {
                            Text(
                                text = t("Deezer Account (Eclipse ARL)").uppercase(),
                                color = AuraColors.TextSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.9.sp,
                            )
                            Text(
                                text = eclipseStatus.statusMessage,
                                color = AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    if (eclipseStatus.connected) {
                        SecondaryActionChip(
                            label = t("Remove ARL"),
                            isTvMode = isTvMode,
                            onClick = onClearDeezerArl,
                            modifier = Modifier.focusProperties { left = railFocusRequester },
                        )
                    }
                }

                if (!eclipseStatus.connected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactField(
                            value = arlInput,
                            onValueChange = { arlInput = it },
                            placeholder = "Paste Deezer ARL token…",
                            onFocusChanged = onTextInputFocusChanged,
                            isSecret = true,
                            isTvMode = isTvMode,
                            modifier = Modifier.weight(1f).focusProperties { left = railFocusRequester },
                        )
                        AccentChipButton(
                            label = if (isBusyEclipse) "…" else t("Connect"),
                            isTvMode = isTvMode,
                            onClick = { onSaveDeezerArl(arlInput) },
                        )
                    }
                }

                if (!eclipseFeedback.isNullOrBlank()) {
                    Text(text = eclipseFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 5. Media Servers (Plex / Jellyfin / Emby) ----
        item(key = "media_servers_card") {
            val shape = RoundedCornerShape(10.dp)
            val currentStatus = when (selectedMediaTab) {
                MediaServerKind.PLEX -> plexStatus
                MediaServerKind.JELLYFIN -> jellyfinStatus
                MediaServerKind.EMBY -> embyStatus
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, if (currentStatus.connected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "${t("Media Servers").uppercase()} (PLEX • JELLYFIN • EMBY)",
                            color = AuraColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                        )
                        Text(
                            text = currentStatus.statusMessage,
                            color = AuraColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MediaServerKind.entries.forEach { kind ->
                            val isSelected = kind == selectedMediaTab
                            val connected = when (kind) {
                                MediaServerKind.PLEX -> plexStatus.connected
                                MediaServerKind.JELLYFIN -> jellyfinStatus.connected
                                MediaServerKind.EMBY -> embyStatus.connected
                            }
                            val tabShape = RoundedCornerShape(8.dp)
                            Row(
                                modifier = Modifier
                                    .auraTvFocusable(isTvMode = isTvMode, shape = tabShape, focusScale = 1.04f, onClick = { selectedMediaTab = kind })
                                    .background(if (isSelected) AuraColors.AccentTint else AuraColors.CardSurfaceSubtle)
                                    .border(1.dp, if (isSelected) AuraColors.Accent else AuraColors.Hairline, tabShape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (connected) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(AuraColors.StatusOnline))
                                }
                                Text(
                                    text = kind.label,
                                    color = if (isSelected) AuraColors.Accent else AuraColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                when (selectedMediaTab) {
                    MediaServerKind.PLEX -> {
                        if (plexStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Plex connected (${plexStatus.tracksCount} tracks).", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = t("Unpair"), isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.PLEX) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (plexPin != null) "Visit plex.tv/link and enter code: ${plexPin.code}" else "Sign in with Plex PIN to load your music library.",
                                    color = if (plexPin != null) AuraColors.Accent else AuraColors.TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = if (plexPin != null) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (plexPin == null) {
                                    AccentChipButton(
                                        label = if (isBusyMediaServer) "…" else "Plex PIN",
                                        isTvMode = isTvMode,
                                        onClick = onStartPlexPin,
                                    )
                                } else {
                                    AccentChipButton(
                                        label = t("Continue"),
                                        isTvMode = isTvMode,
                                        onClick = { onPollPlexPin(plexPin.pinId) },
                                    )
                                }
                            }
                        }
                    }

                    MediaServerKind.JELLYFIN -> {
                        if (jellyfinStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${jellyfinStatus.serverUrl} (${jellyfinStatus.tracksCount} tracks)", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = t("Unpair"), isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.JELLYFIN) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CompactField(jfUrl, { jfUrl = it }, "http://192.168.1.10:8096", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.42f))
                                CompactField(jfUser, { jfUser = it }, "Username", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.24f))
                                CompactField(jfPass, { jfPass = it }, "Password", onTextInputFocusChanged, isSecret = true, isTvMode = isTvMode, modifier = Modifier.weight(0.20f))
                                AccentChipButton(label = if (isBusyMediaServer) "…" else t("Connect"), isTvMode = isTvMode, onClick = { onConnectJellyfin(jfUrl, jfUser, jfPass) })
                            }
                        }
                    }

                    MediaServerKind.EMBY -> {
                        if (embyStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${embyStatus.serverUrl} (${embyStatus.tracksCount} tracks)", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = t("Unpair"), isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.EMBY) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CompactField(embyUrl, { embyUrl = it }, "http://192.168.1.10:8096", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.42f))
                                CompactField(embyUser, { embyUser = it }, "Username", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.24f))
                                CompactField(embyPass, { embyPass = it }, "Password", onTextInputFocusChanged, isSecret = true, isTvMode = isTvMode, modifier = Modifier.weight(0.20f))
                                AccentChipButton(label = if (isBusyMediaServer) "…" else t("Connect"), isTvMode = isTvMode, onClick = { onConnectEmby(embyUrl, embyUser, embyPass) })
                            }
                        }
                    }
                }

                if (!mediaServerFeedback.isNullOrBlank()) {
                    Text(text = mediaServerFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 5b. Screensaver Settings (Mode, Wallpaper selection, Startup, Local Weather) ----
        item(key = "screensaver_settings_card") {
            val shape = RoundedCornerShape(12.dp)
            val currentMode = ScreensaverSelectionMode.fromId(screensaverMode)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Rounded.Nightlight, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(20.dp))
                        Column {
                            Text(
                                text = t("Screensaver"),
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = t("4K ambient scenes with local weather and animated weather icons under the clock."),
                                color = AuraColors.TextSecondary,
                                fontSize = 12.5.sp,
                            )
                        }
                    }
                    AccentChipButton(
                        label = t("Start Now"),
                        isTvMode = isTvMode,
                        onClick = onLaunchScreensaver,
                    )
                }

                Text(
                    text = t("Screensaver Mode"),
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        ScreensaverSelectionMode.RANDOM to t("Random"),
                        ScreensaverSelectionMode.SELECTED to t("Selected"),
                        ScreensaverSelectionMode.PHOTO_SLIDESHOW to "${t("Photo Slideshow")} (${t("Coming soon")})",
                    ).forEach { (mode, label) ->
                        val isPhoto = mode == ScreensaverSelectionMode.PHOTO_SLIDESHOW
                        val selected = currentMode == mode
                        Box(
                            modifier = Modifier
                                .then(
                                    if (!isPhoto) {
                                        Modifier.auraTvFocusable(
                                            isTvMode = isTvMode,
                                            shape = CircleShape,
                                            onClick = { onSelectScreensaverMode(mode.id) },
                                        )
                                    } else Modifier
                                )
                                .background(
                                    when {
                                        selected -> AuraColors.Accent
                                        isPhoto -> Color.White.copy(alpha = 0.03f)
                                        else -> Color.White.copy(alpha = 0.06f)
                                    },
                                    CircleShape,
                                )
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                color = when {
                                    selected -> Color.White
                                    isPhoto -> AuraColors.TextMuted
                                    else -> Color.White
                                },
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }

                if (currentMode == ScreensaverSelectionMode.SELECTED) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ScreensaverWallpaper.entries.forEach { wp ->
                            val wpSelected = selectedScreensaverId == wp.id
                            Box(
                                modifier = Modifier
                                    .auraTvFocusable(
                                        isTvMode = isTvMode,
                                        shape = RoundedCornerShape(10.dp),
                                        onClick = { onSelectScreensaverWallpaper(wp.id) },
                                    )
                                    .background(
                                        if (wpSelected) AuraColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .border(
                                        1.dp,
                                        if (wpSelected) AuraColors.Accent else AuraColors.Hairline,
                                        RoundedCornerShape(10.dp),
                                    )
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = t(wp.label),
                                    color = if (wpSelected) AuraColors.Accent else Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = if (wpSelected) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }

                Text(
                    text = t("Screensaver Startup"),
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        0 to t("Manual"),
                        1 to t("After 1 min"),
                        3 to t("After 3 min"),
                        5 to t("After 5 min"),
                    ).forEach { (mins, label) ->
                        val selected = screensaverIdleMinutes == mins
                        Box(
                            modifier = Modifier
                                .auraTvFocusable(
                                    isTvMode = isTvMode,
                                    shape = CircleShape,
                                    onClick = { onSelectScreensaverIdle(mins) },
                                )
                                .background(
                                    if (selected) AuraColors.Accent else Color.White.copy(alpha = 0.06f),
                                    CircleShape,
                                )
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = label,
                                color = Color.White,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }

        // ---- 6. Local Audio Playback (Desktop only) ----
        if (!isTvMode) {
            item(key = "local_audio_card") {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(AuraColors.CardSurface)
                        .border(1.dp, AuraColors.Hairline, shape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = t("Local Music Playback"),
                            color = AuraColors.TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = buildString {
                                append(if (isVlcAvailable) "libVLC ready" else "libVLC not found")
                                if (localTracksCount > 0) append("  •  $localTracksCount local tracks")
                            },
                            color = AuraColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentChipButton(label = t("Add Files"), isTvMode = false, onClick = onOpenLocalFiles)
                        AccentChipButton(label = t("Add Folder"), isTvMode = false, onClick = onOpenLocalFolder)
                    }
                }
            }
        }

        // ---- 7. Audio Outputs & Paired Receivers ----
        item(key = "outputs_header") {
            Text(
                text = t("Audio Output").uppercase(),
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp,
                modifier = Modifier.padding(top = 6.dp),
            )
        }

        itemsIndexed(devices, key = { _, d -> d.id }) { index, device ->
            OutputDeviceCard(
                device = device,
                isTvMode = isTvMode,
                onClick = { onSelectOutput(device.id) },
                modifier = Modifier.focusProperties {
                    if (index == devices.lastIndex) down = dockPlayFocusRequester
                    left = railFocusRequester
                },
            )
        }
    }
}

@Composable
private fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onFocusChanged: (Boolean) -> Unit,
    isSecret: Boolean = false,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    var isEditing by remember(isTvMode) { mutableStateOf(!isTvMode) }
    val inputFocus = remember { FocusRequester() }
    val boxFocus = remember { FocusRequester() }

    if (isTvMode && !isEditing) {
        Box(
            modifier = modifier
                .height(40.dp)
                .auraTvFocusable(
                    isTvMode = true,
                    shape = shape,
                    focusRequester = boxFocus,
                    focusScale = 1.03f,
                    onClick = { isEditing = true },
                )
                .background(AuraColors.CardSurfaceSubtle, shape)
                .border(1.dp, AuraColors.Hairline, shape)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val displayText = when {
                value.isEmpty() -> "$placeholder (OK)"
                isSecret -> "•".repeat(value.length.coerceAtMost(24))
                else -> value
            }
            Text(
                text = displayText,
                color = if (value.isEmpty()) AuraColors.TextSecondary.copy(alpha = 0.72f) else Color.White,
                fontSize = 13.sp,
                maxLines = 1,
            )
        }
        return
    }

    LaunchedEffect(isTvMode, isEditing) {
        if (isTvMode && isEditing) {
            kotlinx.coroutines.delay(40L)
            runCatching { inputFocus.requestFocus() }
        }
    }

    Box(
        modifier = modifier
            .height(if (isTvMode) 40.dp else 38.dp)
            .clip(shape)
            .background(AuraColors.CardSurfaceSubtle)
            .border(if (focused) 2.dp else 1.dp, if (focused) AuraColors.Accent else AuraColors.Hairline, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, color = AuraColors.TextSecondary.copy(alpha = 0.65f), fontSize = 13.sp, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
            cursorBrush = SolidColor(AuraColors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (isTvMode) {
                        isEditing = false
                        onFocusChanged(false)
                    }
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(inputFocus)
                .onKeyEvent { event ->
                    if (isTvMode && event.type == KeyEventType.KeyUp &&
                        (event.key == Key.Escape || event.key == Key.Back || event.key == Key.Enter)
                    ) {
                        isEditing = false
                        onFocusChanged(false)
                        true
                    } else {
                        false
                    }
                }
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                    if (isTvMode && !it.isFocused && isEditing) {
                        isEditing = false
                    }
                },
        )
    }
}

@Composable
private fun AccentChipButton(
    label: String,
    onClick: () -> Unit,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = modifier
            .height(if (isTvMode) 38.dp else 36.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.08f,
                focusTintAlpha = 0.0f,
                focusBorderColor = Color.White,
                onClick = onClick,
            )
            .background(AuraColors.Accent, shape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SecondaryActionChip(
    label: String,
    icon: ImageVector = Icons.Rounded.Refresh,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .height(if (isTvMode) 36.dp else 34.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.07f,
                onClick = onClick,
            )
            .background(AuraColors.CardSurfaceSubtle, shape)
            .border(1.dp, AuraColors.Hairline, shape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(text = label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun OutputDeviceCard(
    device: OutputDevice,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.035f,
                onClick = onClick,
            )
            .background(if (isHovered || isFocused) AuraColors.CardSurfaceHover else AuraColors.CardSurface, shape)
            .border(
                width = if (isFocused) 2.5.dp else 1.dp,
                color = when {
                    isFocused -> AuraColors.Accent
                    device.active -> AuraColors.AccentBorder
                    else -> AuraColors.Hairline
                },
                shape = shape,
            )
            .hoverable(interactionSource),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (device.isRemoteAuraPlay) Icons.Rounded.Tv else Icons.Rounded.Speaker,
                contentDescription = null,
                tint = if (device.active) AuraColors.Accent else AuraColors.TextSecondary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = if (device.active) AuraColors.Accent else AuraColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${device.transport}  •  ${device.spec}",
                    color = AuraColors.TextSecondary,
                    fontSize = 12.5.sp,
                )
            }
            if (device.active) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = "Active", tint = AuraColors.Accent, modifier = Modifier.size(20.dp))
            }
        }

        if (device.active) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(AuraColors.Accent)
            )
        }
    }
}
