package no.aura.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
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
import no.aura.box.AuraAmpAction
import no.aura.box.AuraAmpCompanion
import no.aura.box.AuraAmpWidgetState
import no.aura.box.t
import no.aura.box.ui.LocalAuraAppearance

@Composable
internal fun TvAuraAmpCards(companion: AuraAmpCompanion, playback: AuraAmpWidgetState, controlsModifier: Modifier) {
    val scope = rememberCoroutineScope()
    var sending by remember(companion) { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val appearance = LocalAuraAppearance.current
    val glass = Brush.horizontalGradient(listOf(appearance.panel, appearance.top, appearance.background))
    val next = playback.upcoming.firstOrNull()
    val playLabel = t(if (playback.playing) "Pause" else "Play")

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 10.dp
        val controlWidth = 92.dp
        val cardWidth = ((maxWidth - controlWidth - gap * 3) / 3).coerceIn(136.dp, 320.dp)
        val card = Modifier.width(cardWidth).height(68.dp).clip(shape).background(glass)
            .padding(horizontal = 14.dp, vertical = 8.dp)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(gap)) {
            item("amp-play-pause") {
                var focused by remember { mutableStateOf(false) }
                Row(controlsModifier.width(controlWidth).height(68.dp).clip(shape)
                    .background(glass).border(2.dp, if (focused) Orange else Color.Transparent, shape)
                    .onFocusChanged { focused = it.isFocused }
                    .clickable(enabled = playback.canControl, role = Role.Button) {
                        if (!sending) {
                            sending = true
                            val action = if (playback.playing) AuraAmpAction.Pause else AuraAmpAction.Play
                            scope.launch {
                                try { companion.control(action) } finally { sending = false }
                            }
                        }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                ) {
                    Icon(if (playback.playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = null, tint = Orange)
                    Text(playLabel, fontSize = 13.sp, color = Color.White)
                }
            }
            item("amp-now") {
                TvAuraAmpInfoCard(playback.artist.ifBlank { t("Now playing") }, playback.title, card)
            }
            item("amp-next") {
                TvAuraAmpInfoCard(next?.artist?.takeIf(String::isNotBlank) ?: t("Up next"),
                    next?.title ?: t("No next track"), card)
            }
            item("amp-playlist") {
                TvAuraAmpInfoCard(t("Playlist"), playback.playlist ?: t("Queue"), card)
            }
        }
    }
}

@Composable
private fun TvAuraAmpInfoCard(label: String, title: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(label, color = Orange, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
