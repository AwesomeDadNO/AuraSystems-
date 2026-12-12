package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraAmpLogoBadge
import no.aura.amp.desktop.ui.components.auraTvFocusable

const val AURA_APP_VERSION = "1.0.11"
const val AURA_BUY_ME_A_COFFEE_URL = "https://buymeacoffee.com/aurasystems"

/**
 * About & Help screen (`RailSection.ABOUT`):
 *  - AuraAmp identity, version number, and platform stack
 *  - In-depth explanation of Lossless FLAC quality (highlighted when opened from the `?` badge on the quality picker)
 *  - Buy Me a Coffee support card opening the external browser
 *  - Concise help guides & keyboard shortcuts
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    highlightQualityInfo: Boolean = false,
    onOpenExternalUrl: (String) -> Unit,
    onBackToSettings: () -> Unit,
    isTvMode: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 36.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // ---- Header ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AuraAmpLogoBadge(size = 46.dp)
                Column {
                    Text(
                        text = "${t("About AuraAmp").uppercase()} • AURASYSTEMS",
                        color = AuraColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "AuraAmp",
                            color = AuraColors.TextPrimary,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = (-0.8).sp,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.Accent.copy(alpha = 0.16f))
                                .border(1.dp, AuraColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(99.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "v$AURA_APP_VERSION",
                                color = AuraColors.Accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Text(
                        text = t("Frameless Hi-Res music player for Desktop & TV • 10-band DSP • AuraCore • AuraPlay v2"),
                        color = AuraColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(20.dp),
                            focusRequester = contentFocusRequester,
                            focusTintAlpha = 0f,
                            focusBorderColor = Color.White,
                            onClick = { onOpenExternalUrl(AURA_BUY_ME_A_COFFEE_URL) },
                        )
                        .background(Color(0xFFFFDD00), RoundedCornerShape(20.dp))
                        .focusProperties {
                            if (topCardsFocusRequester != null) up = topCardsFocusRequester
                            if (railFocusRequester != null) left = railFocusRequester
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalCafe,
                        contentDescription = null,
                        tint = Color(0xFF1A1400),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Buy Me a Coffee",
                        color = Color(0xFF1A1400),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = Color(0xFF1A1400),
                        modifier = Modifier.size(14.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(20.dp),
                            onClick = onBackToSettings,
                        )
                        .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                        .border(1.dp, AuraColors.Hairline, RoundedCornerShape(20.dp))
                        .focusProperties {
                            if (topCardsFocusRequester != null) up = topCardsFocusRequester
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = t("Settings"),
                        color = AuraColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ---- Section 1: In-depth Lossless FLAC Quality Explanation ----
        val qualityShape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(qualityShape)
                .background(
                    if (highlightQualityInfo) {
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xFF2D1E12).copy(alpha = 0.82f),
                                Color(0xFF1A1D20).copy(alpha = 0.78f),
                            )
                        )
                    } else {
                        Brush.horizontalGradient(
                            colors = listOf(
                                AuraColors.CardSurface.copy(alpha = 0.56f),
                                AuraColors.CardSurface.copy(alpha = 0.44f),
                            )
                        )
                    }
                )
                .border(
                    width = if (highlightQualityInfo) 1.5.dp else 1.dp,
                    color = if (highlightQualityInfo) AuraColors.Accent else Color.White.copy(alpha = 0.08f),
                    shape = qualityShape,
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                    contentDescription = null,
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = t("AUDIO QUALITY — HOW LOSSLESS FLAC WORKS"),
                    color = AuraColors.Accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.1.sp,
                )
            }

            Text(
                text = t("Selecting Lossless (FLAC) always requests the highest lossless stream available, depending on the audio source:"),
                color = AuraColors.TextPrimary,
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AboutBulletCard(
                    title = t("1. Personal Library (AuraCore / Media Server / Local)"),
                    body = t("Uncompressed 16-bit or 24-bit FLAC/WAV/ALAC plays bit-perfectly when stored on your AuraCore server, Plex/Jellyfin/Emby server, or locally on your device."),
                    modifier = Modifier.weight(1f),
                )
                AboutBulletCard(
                    title = t("2. Deezer via Eclipse (ARL)"),
                    body = t("Lossless FLAC over Deezer requires a Deezer HiFi subscription. Otherwise playback automatically falls back to 320 kbps or 128 kbps."),
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Verified,
                    contentDescription = null,
                    tint = AuraColors.StatusOnline,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = t("The bottom player bar always displays the real decoded format, sample rate, and bitrate."),
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        // ---- Section 2: About AuraAmp & Support ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AboutCard(
                icon = Icons.Outlined.Info,
                title = t("About AuraAmp").uppercase(),
                modifier = Modifier.weight(1.25f),
            ) {
                Text(
                    text = t("AuraAmp is built by AuraSystems as a fast, frameless, ad-free music player for Desktop, Mobile, and TV — uniting AuraCore, local files, Plex, Jellyfin, Emby, and Deezer/Eclipse."),
                    color = AuraColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AboutMetaChip("v$AURA_APP_VERSION")
                    AboutMetaChip("10-band DSP")
                    AboutMetaChip("AuraCore TLS-Pinned")
                    AboutMetaChip("AuraSync + AuraBox")
                    AboutMetaChip("AuraPlay v2")
                    AboutMetaChip("Spotify Import")
                }
            }

            AboutCard(
                icon = Icons.Rounded.LocalCafe,
                title = t("SUPPORT DEVELOPMENT"),
                modifier = Modifier.weight(0.95f),
            ) {
                Text(
                    text = t("Enjoying AuraAmp, AuraCore, and AuraBox? Support ongoing development and updates via Buy Me a Coffee."),
                    color = AuraColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFFDD00).copy(alpha = 0.14f))
                        .border(1.dp, Color(0xFFFFDD00).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .clickable { onOpenExternalUrl(AURA_BUY_ME_A_COFFEE_URL) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalCafe,
                            contentDescription = null,
                            tint = Color(0xFFFFDD00),
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Buy Me a Coffee",
                                color = AuraColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = AURA_BUY_ME_A_COFFEE_URL.removePrefix("https://"),
                                color = Color(0xFFFFDD00),
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = Color(0xFFFFDD00),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // ---- Section 3: Help Guides & Shortcuts ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AboutCard(
                icon = Icons.Outlined.GraphicEq,
                title = t("GETTING STARTED"),
                modifier = Modifier.weight(1.35f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HelpRow(
                        heading = "AuraCore & AuraMusicEngine",
                        text = t("Open Settings in the left rail to pair with AuraCore using a 6-digit code and stream securely with TLS pinning."),
                    )
                    HelpRow(
                        heading = "Deezer ARL (Eclipse)",
                        text = t("Paste your Deezer ARL token in Settings to stream full-length tracks in your preferred audio quality."),
                    )
                    HelpRow(
                        heading = "Spotify Playlist Import",
                        text = t("Open Playlists and connect Spotify (OAuth) in the sidebar to import playlists or Liked Songs."),
                    )
                    HelpRow(
                        heading = t("Equalizer & Top Widgets"),
                        text = t("Click the EQ icon in the player bar for 10-band DSP presets, or customize top bar widgets from the top-right button."),
                    )
                }
            }

            AboutCard(
                icon = Icons.Outlined.Keyboard,
                title = t("KEYBOARD SHORTCUTS"),
                modifier = Modifier.weight(0.85f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShortcutRow("Space", t("Play / Pause"))
                    ShortcutRow("Cmd + K", t("Search"))
                    ShortcutRow("Cmd + O", t("Open Audio Files"))
                    ShortcutRow("Cmd + ← / →", t("Previous / Next"))
                    ShortcutRow("Alt + ← / →", t("Back / Forward"))
                    ShortcutRow("Cmd + T", t("Toggle Desktop / TV Mode"))
                    ShortcutRow("Cmd + Shift + S", t("Screensaver"))
                    ShortcutRow("Esc", t("Close"))
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun AboutCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(AuraColors.CardSurface.copy(alpha = 0.52f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .padding(18.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = AuraColors.Accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
            )
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun AboutBulletCard(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.24f))
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            color = AuraColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = body,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun AboutMetaChip(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(99.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = AuraColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun HelpRow(heading: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = heading,
            color = AuraColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = text,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.5.sp,
        )
    }
}

@Composable
private fun ShortcutRow(keys: String, action: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = action,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                text = keys,
                color = AuraColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
