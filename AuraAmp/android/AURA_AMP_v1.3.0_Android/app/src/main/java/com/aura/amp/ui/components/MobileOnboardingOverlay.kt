package com.aura.amp.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.AuraConnectManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.i18n.I18n
import com.aura.amp.i18n.tr
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.AmcServerInfo
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch
import no.aura.connect.handoff.InstalledAuraApp
import no.aura.connect.model.AuraLanguage

private enum class MobileOnboardingStep { CHOOSE, RESTORE_CORE, TRANSFER, FRESH }

/**
 * First-run onboarding screen in AuraAmp Android's native visual style.
 * Defaults to English with a live 15-language pill picker at the top.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MobileOnboardingOverlay(
    onFinished: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf(MobileOnboardingStep.CHOOSE) }
    var servers by remember { mutableStateOf<List<AmcServerInfo>>(emptyList()) }
    var localApps by remember { mutableStateOf<List<InstalledAuraApp>>(emptyList()) }
    var serverUrl by remember { mutableStateOf("") }
    var pinCode by remember { mutableStateOf("") }
    var profileName by remember { mutableStateOf(tr("Main Profile")) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    val selectedLangCode = I18n.language

    LaunchedEffect(Unit) {
        servers = runCatching { AmcManager.discoverServers(2500, context) }.getOrDefault(emptyList())
        if (servers.isNotEmpty()) serverUrl = servers.first().baseUrl
        localApps = runCatching { AuraConnectManager.handoffProvider?.discoverLocalApps().orEmpty() }.getOrDefault(emptyList())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("AURAAMP", color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Text(tr("Welcome to AuraAmp"), color = AuraTextPrimary, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                Text(tr("Choose how you want to set up this device."), color = AuraTextSecondary, fontSize = 14.sp)
            }

            // 15-language selector (English default)
            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = AuraCard)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(tr("Language"), color = AuraTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuraLanguage.entries.forEach { lang ->
                            val active = lang.code == selectedLangCode
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (active) Color(0xFF8BE2BC) else AuraSurfaceVariant)
                                    .clickable { UserPreferences.setAppLanguage(context, lang.code) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = lang.nativeName,
                                    color = if (active) Color(0xFF0A1F18) else AuraTextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }

            when (step) {
                MobileOnboardingStep.CHOOSE -> {
                    OnboardingCardButton(
                        title = tr("Restore from AuraCore"),
                        subtitle = if (servers.isNotEmpty()) "${servers.first().serverName} • ${servers.first().baseUrl}" else tr("One-time pairing for encrypted sync, casting, and remote control."),
                        highlighted = servers.isNotEmpty(),
                        onClick = { step = MobileOnboardingStep.RESTORE_CORE },
                    )
                    OnboardingCardButton(
                        title = tr("Transfer from Aura App or Device"),
                        subtitle = if (localApps.isNotEmpty()) localApps.joinToString(" • ") { tr("Transfer from %s", it.displayName) } else tr("Import profile, credentials, and settings from another Aura app or device."),
                        highlighted = localApps.isNotEmpty() && servers.isEmpty(),
                        onClick = { step = MobileOnboardingStep.TRANSFER },
                    )
                    OnboardingCardButton(
                        title = tr("Start Fresh"),
                        subtitle = tr("Main Profile"),
                        highlighted = false,
                        onClick = { step = MobileOnboardingStep.FRESH },
                    )
                }

                MobileOnboardingStep.RESTORE_CORE -> {
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = AuraCard)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(tr("Restore from AuraCore"), color = AuraTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            OutlinedTextField(
                                value = serverUrl,
                                onValueChange = { serverUrl = it },
                                label = { Text("AuraCore URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = pinCode,
                                onValueChange = { pinCode = it.filter { c -> c.isDigit() }.take(6) },
                                label = { Text(tr("6-digit pairing code from AuraCore")) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { step = MobileOnboardingStep.CHOOSE }, modifier = Modifier.weight(1f)) {
                                    Text(tr("Back"))
                                }
                                Button(
                                    enabled = !busy && pinCode.length == 6 && serverUrl.isNotBlank(),
                                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        scope.launch {
                                            busy = true
                                            val devId = UserPreferences.getOrCreateAuraCoreDeviceId(context)
                                            val devIdentity = UserPreferences.ensureAuraCoreDeviceIdentity(context)
                                            val res = AmcManager.claimCode(
                                                serverUrl,
                                                pinCode,
                                                deviceId = devId,
                                                publicKeySpkiBase64 = devIdentity.publicKeySpkiBase64,
                                            )
                                            if (res.isSuccess) {
                                                val pair = res.getOrThrow()
                                                UserPreferences.saveAuraCoreConnection(
                                                    context, pair.baseUrl, pair.token, pair.serverId, pair.serverName,
                                                    plainUrl = pair.plainUrl, pin = pair.pin,
                                                )
                                                AmcManager.renewDeviceCertificate(context)
                                                AuraSyncManager.pullAndMerge(context, force = true)
                                                AuraSyncManager.startRealtimeSync(context)
                                                UserPreferences.setOnboardingCompleted(context, true)
                                                onFinished()
                                            } else {
                                                feedback = res.exceptionOrNull()?.message ?: "Pairing failed."
                                            }
                                            busy = false
                                        }
                                    },
                                ) {
                                    Text(if (busy) "…" else tr("Connect"), color = AuraOnAccent, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }

                MobileOnboardingStep.TRANSFER -> {
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = AuraCard)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(tr("Transfer from…"), color = AuraTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            if (localApps.isEmpty()) {
                                Text(tr("No other Aura apps or devices found yet."), color = AuraTextSecondary, fontSize = 13.sp)
                            } else {
                                localApps.forEach { app ->
                                    Button(
                                        enabled = !busy,
                                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            scope.launch {
                                                busy = true
                                                val snap = AuraConnectManager.handoffProvider?.importFromApp(app.packageId)?.getOrNull()
                                                if (snap != null) {
                                                    AuraSyncManager.importSnapshot(context, snap)
                                                    UserPreferences.setOnboardingCompleted(context, true)
                                                    onFinished()
                                                } else {
                                                    feedback = "Transfer failed."
                                                }
                                                busy = false
                                            }
                                        },
                                    ) {
                                        Text(tr("Transfer from %s", app.displayName), color = AuraOnAccent, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                            OutlinedButton(onClick = { step = MobileOnboardingStep.CHOOSE }, modifier = Modifier.fillMaxWidth()) {
                                Text(tr("Back"))
                            }
                        }
                    }
                }

                MobileOnboardingStep.FRESH -> {
                    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = AuraCard)) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(tr("Start Fresh"), color = AuraTextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                            OutlinedTextField(
                                value = profileName,
                                onValueChange = { profileName = it.take(28) },
                                label = { Text(tr("Main Profile")) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { step = MobileOnboardingStep.CHOOSE }, modifier = Modifier.weight(1f)) {
                                    Text(tr("Back"))
                                }
                                Button(
                                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        UserPreferences.setUserName(context, profileName.trim().ifBlank { tr("Main Profile") })
                                        UserPreferences.setOnboardingCompleted(context, true)
                                        onFinished()
                                    },
                                ) {
                                    Text(tr("Continue"), color = AuraOnAccent, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }

            feedback?.let { Text(it, color = AuraOrangeAccent, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun OnboardingCardButton(
    title: String,
    subtitle: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (highlighted) Modifier.border(1.5.dp, AuraOrangeAccent, RoundedCornerShape(18.dp)) else Modifier)
            .clickable(onClick = onClick),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, color = AuraTextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = AuraTextSecondary, fontSize = 12.5.sp)
        }
    }
}
