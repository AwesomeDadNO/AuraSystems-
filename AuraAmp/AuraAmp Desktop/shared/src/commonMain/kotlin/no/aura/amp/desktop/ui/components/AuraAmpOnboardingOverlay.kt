package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.PersonAdd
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.i18n.AuraAmpI18n
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.theme.AuraColors
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.model.AuraLanguage

private enum class OnboardingStep {
    CHOOSE,
    RESTORE_CORE,
    TRANSFER_DEVICE,
    START_FRESH,
}

/**
 * First-run onboarding overlay in AuraAmp's native Nordic Pine + Orange Glass aesthetic.
 * Supports both Desktop (mouse/keyboard) and Android TV (D-pad focusable).
 * Always starts in English with a live 15-language selector at the top.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AuraAmpOnboardingOverlay(
    isTvMode: Boolean,
    discoveredCoreServers: List<DiscoveredCoreServer>,
    localHandoffApps: List<InstalledAuraApp>,
    nearbyDevices: List<AuraPlayDevice>,
    isBusy: Boolean,
    feedback: String?,
    onSelectLanguage: (AuraLanguage) -> Unit,
    onScanSources: () -> Unit,
    onPairAuraCore: (baseUrl: String, code: String) -> Unit,
    onTransferFromApp: (packageId: String) -> Unit,
    onTransferFromDevice: (AuraPlayDevice, String) -> Unit,
    onStartFresh: (profileName: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var step by remember { mutableStateOf(OnboardingStep.CHOOSE) }
    var serverUrl by remember(discoveredCoreServers) {
        mutableStateOf(discoveredCoreServers.firstOrNull()?.baseUrl.orEmpty())
    }
    var pinCode by remember { mutableStateOf("") }
    var profileName by remember { mutableStateOf(t("Main Profile")) }
    var selectedDevice by remember { mutableStateOf<AuraPlayDevice?>(null) }

    LaunchedEffect(Unit) {
        onScanSources()
    }

    val selectedLang = AuraAmpI18n.language

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF072922), Color(0xFF0B1513), Color(0xFF090C0C))
                )
            )
            .padding(horizontal = if (isTvMode) 36.dp else 44.dp, vertical = if (isTvMode) 22.dp else 30.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 860.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(if (isTvMode) 16.dp else 20.dp),
        ) {
            // Header + Language selector matching the 15-language grid
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "AURAAMP",
                    color = AuraColors.Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.6.sp,
                )
                Text(
                    text = t("Welcome to AuraAmp"),
                    color = Color.White,
                    fontSize = if (isTvMode) 30.sp else 38.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.8).sp,
                )
                Text(
                    text = t("Choose how you want to set up this device."),
                    color = AuraColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }

            // 15-language selector pills (English default)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.Hairline, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = t("Language"),
                    color = Color.White,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AuraLanguage.entries.forEach { lang ->
                        val active = lang == selectedLang
                        Box(
                            modifier = Modifier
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

            when (step) {
                OnboardingStep.CHOOSE -> {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OnboardingChoiceCard(
                            icon = Icons.Rounded.CloudDownload,
                            title = t("Restore from AuraCore"),
                            subtitle = if (discoveredCoreServers.isNotEmpty()) {
                                "${t("Restore your profiles, Deezer ARL, playlists, and settings from your AuraCore server.")}  •  ${discoveredCoreServers.first().serverName}"
                            } else {
                                t("Restore your profiles, Deezer ARL, playlists, and settings from your AuraCore server.")
                            },
                            badge = if (discoveredCoreServers.isNotEmpty()) "LAN" else null,
                            highlighted = discoveredCoreServers.isNotEmpty(),
                            isTvMode = isTvMode,
                            onClick = { step = OnboardingStep.RESTORE_CORE },
                        )

                        val transferSubtitle = if (localHandoffApps.isNotEmpty()) {
                            localHandoffApps.joinToString(" • ") { t("Transfer from %s", it.displayName) }
                        } else {
                            t("Copy your profile and settings from another installed Aura app or a nearby device.")
                        }
                        OnboardingChoiceCard(
                            icon = Icons.Rounded.Devices,
                            title = t("Transfer from Aura App or Device"),
                            subtitle = transferSubtitle,
                            badge = if (localHandoffApps.isNotEmpty()) "${localHandoffApps.size}" else null,
                            highlighted = localHandoffApps.isNotEmpty() && discoveredCoreServers.isEmpty(),
                            isTvMode = isTvMode,
                            onClick = { step = OnboardingStep.TRANSFER_DEVICE },
                        )

                        OnboardingChoiceCard(
                            icon = Icons.Rounded.PersonAdd,
                            title = t("Start Fresh"),
                            subtitle = t("Create a new Main Profile on this device and configure sources manually."),
                            badge = null,
                            highlighted = false,
                            isTvMode = isTvMode,
                            onClick = { step = OnboardingStep.START_FRESH },
                        )
                    }
                }

                OnboardingStep.RESTORE_CORE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(AuraColors.CardSurface)
                            .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(14.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(t("Restore from AuraCore"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        if (discoveredCoreServers.isNotEmpty()) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                discoveredCoreServers.forEach { srv ->
                                    OnboardingPill(
                                        label = "${srv.serverName} (${srv.baseUrl.removePrefix("http://")})",
                                        primary = serverUrl == srv.baseUrl,
                                        isTvMode = isTvMode,
                                        onClick = { serverUrl = srv.baseUrl },
                                    )
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                            OnboardingTextField(
                                value = serverUrl,
                                onValueChange = { serverUrl = it },
                                placeholder = "https://192.168.10.248:8443 or Tailscale",
                                modifier = Modifier.weight(0.62f),
                            )
                            OnboardingTextField(
                                value = pinCode,
                                onValueChange = { pinCode = it.filter { ch -> ch.isDigit() }.take(6) },
                                placeholder = t("Pairing code (6 digits)"),
                                modifier = Modifier.weight(0.38f),
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OnboardingPill(label = t("Back"), primary = false, isTvMode = isTvMode, onClick = { step = OnboardingStep.CHOOSE })
                            OnboardingPill(label = t("Scan"), primary = false, isTvMode = isTvMode, onClick = onScanSources)
                            OnboardingPill(
                                label = if (isBusy) t("Syncing…") else t("Pair AuraCore"),
                                primary = true,
                                isTvMode = isTvMode,
                                onClick = { if (!isBusy) onPairAuraCore(serverUrl, pinCode) },
                            )
                        }
                    }
                }

                OnboardingStep.TRANSFER_DEVICE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(AuraColors.CardSurface)
                            .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(14.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(t("Transfer from…"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            t("Import profile, credentials, and settings from another Aura app or device."),
                            color = AuraColors.TextSecondary,
                            fontSize = 13.sp,
                        )
                        if (localHandoffApps.isNotEmpty()) {
                            localHandoffApps.forEach { app ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.05f))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.displayName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        Text("${app.activeProfileName} • ${app.profileCount}", color = AuraColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    OnboardingPill(
                                        label = t("Transfer from %s", app.displayName),
                                        primary = true,
                                        isTvMode = isTvMode,
                                        onClick = { onTransferFromApp(app.packageId) },
                                    )
                                }
                            }
                        }
                        if (nearbyDevices.isNotEmpty()) {
                            nearbyDevices.forEach { dev ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color.White.copy(alpha = 0.05f))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(dev.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                        Text("${dev.host}:${dev.port}", color = AuraColors.TextSecondary, fontSize = 12.sp)
                                    }
                                    OnboardingPill(
                                        label = t("Transfer"),
                                        primary = false,
                                        isTvMode = isTvMode,
                                        onClick = { selectedDevice = dev },
                                    )
                                }
                            }
                        }
                        selectedDevice?.let { dev ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                OnboardingTextField(
                                    value = pinCode,
                                    onValueChange = { pinCode = it.filter { ch -> ch.isDigit() }.take(6) },
                                    placeholder = t("Pairing code (6 digits)"),
                                    modifier = Modifier.weight(1f),
                                )
                                OnboardingPill(
                                    label = t("Transfer from %s", dev.name),
                                    primary = true,
                                    isTvMode = isTvMode,
                                    onClick = { onTransferFromDevice(dev, pinCode) },
                                )
                            }
                        }
                        if (localHandoffApps.isEmpty() && nearbyDevices.isEmpty()) {
                            Text(
                                t("No other Aura apps or devices found on this device or network yet."),
                                color = AuraColors.TextSecondary,
                                fontSize = 13.sp,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OnboardingPill(label = t("Back"), primary = false, isTvMode = isTvMode, onClick = { step = OnboardingStep.CHOOSE })
                            OnboardingPill(label = t("Scan"), primary = false, isTvMode = isTvMode, onClick = onScanSources)
                        }
                    }
                }

                OnboardingStep.START_FRESH -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(AuraColors.CardSurface)
                            .border(1.dp, AuraColors.Hairline, RoundedCornerShape(14.dp))
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(t("Start Fresh"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        OnboardingTextField(
                            value = profileName,
                            onValueChange = { profileName = it.take(28) },
                            placeholder = t("Main Profile"),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OnboardingPill(label = t("Back"), primary = false, isTvMode = isTvMode, onClick = { step = OnboardingStep.CHOOSE })
                            OnboardingPill(
                                label = t("Continue"),
                                primary = true,
                                isTvMode = isTvMode,
                                onClick = { onStartFresh(profileName.trim().ifBlank { t("Main Profile") }) },
                            )
                        }
                    }
                }
            }

            if (!feedback.isNullOrBlank()) {
                Text(text = feedback, color = AuraColors.AccentSoft, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun OnboardingChoiceCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badge: String?,
    highlighted: Boolean,
    isTvMode: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .auraTvFocusable(isTvMode = isTvMode, shape = shape, focusScale = 1.02f, onClick = onClick)
            .background(if (highlighted) AuraColors.Accent.copy(alpha = 0.14f) else AuraColors.CardSurface, shape)
            .border(1.dp, if (highlighted) AuraColors.Accent else AuraColors.Hairline, shape)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(AuraColors.Accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(22.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                if (!badge.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AuraColors.Accent)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(badge, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Text(subtitle, color = AuraColors.TextSecondary, fontSize = 13.sp)
        }
    }
}

@Composable
private fun OnboardingPill(
    label: String,
    primary: Boolean,
    isTvMode: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .auraTvFocusable(isTvMode = isTvMode, shape = RoundedCornerShape(10.dp), onClick = onClick)
            .background(
                if (primary) AuraColors.Accent else Color.White.copy(alpha = 0.08f),
                RoundedCornerShape(10.dp),
            )
            .border(
                1.dp,
                if (primary) AuraColors.Accent else Color.White.copy(alpha = 0.16f),
                RoundedCornerShape(10.dp),
            )
            .padding(horizontal = 16.dp, vertical = 9.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun OnboardingTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(42.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color.Black.copy(alpha = 0.28f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(placeholder, color = AuraColors.TextSecondary, fontSize = 13.sp)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(AuraColors.Accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
