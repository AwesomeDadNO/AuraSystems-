package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.aura.box.ui.Brand
import no.aura.box.ui.LocalAuraAppearance

@Composable
fun AuraAmpInfoCards(companion: AuraAmpCompanion, playback: AuraAmpWidgetState, controlsModifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var sending by remember(companion) { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val appearance = LocalAuraAppearance.current
    val glass = Brush.horizontalGradient(listOf(appearance.panel, appearance.top, appearance.background))
    val next = playback.upcoming.firstOrNull()
    val playLabel = t(if (playback.playing) "Pause" else "Play")

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 10.dp
        val controlWidth = 110.dp
        val cardWidth = ((maxWidth - controlWidth - gap * 3) / 3).coerceIn(136.dp, 320.dp)
        val card = Modifier.width(cardWidth).height(68.dp).clip(shape).background(glass)
            .padding(horizontal = 14.dp, vertical = 8.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
            item("amp-transport") {
                Row(Modifier.width(controlWidth).height(68.dp).clip(shape).background(glass),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    val playAction = if (playback.playing) AuraAmpAction.Pause else AuraAmpAction.Play
                    val playIcon = if (playback.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow
                    @Composable
                    fun TransportButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
                        action: AuraAmpAction, modifier: Modifier = Modifier) {
                        var focused by remember { mutableStateOf(false) }
                        Box(modifier.size(48.dp).clip(shape)
                            .border(2.dp, if (focused) Brand else Color.Transparent, shape)
                            .onFocusChanged { focused = it.isFocused }
                            .clickable(enabled = playback.canControl, role = Role.Button, onClickLabel = label) {
                                if (!sending) {
                                    sending = true
                                    scope.launch {
                                        try { readCompanion { companion.control(action) } } finally { sending = false }
                                    }
                                }
                            }, contentAlignment = Alignment.Center) {
                            Icon(icon, contentDescription = label, tint = Brand)
                        }
                    }
                    TransportButton(playLabel, playIcon, playAction, controlsModifier)
                    TransportButton(t("Next track"), Icons.Outlined.SkipNext, AuraAmpAction.Next)
                }
            }
            item("amp-now") {
                AuraAmpInfoCard(playback.artist.ifBlank { t("Now playing") }, playback.title, card)
            }
            item("amp-next") {
                AuraAmpInfoCard(next?.artist?.takeIf(String::isNotBlank) ?: t("Up next"),
                    next?.title ?: t("No next track"), card)
            }
            item("amp-playlist") {
                AuraAmpInfoCard(t("Playlist"), playback.playlist ?: t("Queue"), card)
            }
        }
    }
}

@Composable
private fun AuraAmpInfoCard(label: String, title: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(label, color = Brand, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
