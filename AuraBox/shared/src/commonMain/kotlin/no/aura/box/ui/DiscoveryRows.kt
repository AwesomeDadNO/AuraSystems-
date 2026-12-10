package no.aura.box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import no.aura.box.*
import no.aura.os.v2.tmdb.TmdbDetails
import no.aura.os.v2.tmdb.TmdbTitle

internal fun TmdbDetails.posterTitle() =
    TmdbTitle(ref, title, overview, posterPath, backdropPath, date, voteAverage, voteCount, emptyList())

fun LazyListScope.discoveryRows(
    discovery: HomeDiscovery,
    onFocus: ((FocusRequester) -> Unit)? = null,
    openCollection: ((String) -> Boolean)? = null,
    open: (TmdbTitle) -> Unit,
) {
    discovery.shelves.forEach { row ->
        item("discovery-${row.key}") {
            val provider = row.provider
            if (row.landscape) ContentRow(row.label, row.items, portrait = false, onFocus = onFocus, open = open)
            else if (provider == null) HomePosters(row.items, open, row.label, ranked = row.ranked, onFocus = onFocus)
            else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                HomePosters(row.items, open, row.label, logo = provider.logo, onFocus = onFocus)
                Text(t("Recent releases · Norway availability by JustWatch"), color = Muted)
            }
        }
    }
    if (discovery.collections.isNotEmpty()) item("discovery-collections") {
        var selected by remember { mutableStateOf<String?>(null) }
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Shelf(t("Collections and universes"), spacing = 14.dp) {
                items(discovery.collections, key = { it.name }) { collection ->
                    val width = LocalMetrics.current.posterWidth
                    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        TitleCard(collection.items.first(), width, portrait = true, onFocus = onFocus) {
                            if (openCollection?.invoke(collection.name) != true) {
                                selected = if (selected == collection.name) null else collection.name
                            }
                        }
                        Text(collection.name, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            discovery.collections.firstOrNull { it.name == selected }?.let { collection ->
                HomePosters(collection.items, open, collection.name, onFocus = onFocus)
            }
        }
    }
}
