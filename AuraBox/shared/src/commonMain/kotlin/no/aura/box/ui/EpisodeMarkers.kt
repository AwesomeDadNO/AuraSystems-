package no.aura.box.ui

/** Convert documented server markers to the same millisecond chapter model as embedded VLC chapters. */
object EpisodeMarkers {
    fun plex(root: Any?): List<EpisodeChapter> {
        val container = (root as? Map<*, *>)?.get("MediaContainer") as? Map<*, *> ?: return emptyList()
        val item = (container["Metadata"] as? List<*>)?.firstOrNull() as? Map<*, *> ?: return emptyList()
        return (item["Marker"] as? List<*>).orEmpty().take(64).mapNotNull { raw ->
            val marker = raw as? Map<*, *> ?: return@mapNotNull null
            val kind = when (marker["type"]?.toString()?.lowercase()) {
                "intro" -> "Intro"
                "recap" -> "Recap"
                "credits" -> if (marker["final"].toString() in setOf("1", "1.0", "true")) "Credits" else return@mapNotNull null
                else -> return@mapNotNull null
            }
            chapter(marker["startTimeOffset"], marker["endTimeOffset"], kind, 1)
        }
    }

    fun jellyfin(root: Any?): List<EpisodeChapter> {
        val items = (root as? Map<*, *>)?.get("Items") as? List<*> ?: return emptyList()
        return items.take(64).mapNotNull { raw ->
            val marker = raw as? Map<*, *> ?: return@mapNotNull null
            val kind = when (marker["Type"]?.toString()?.lowercase()) {
                "intro" -> "Intro"
                "recap" -> "Recap"
                else -> return@mapNotNull null
            }
            chapter(marker["StartTicks"], marker["EndTicks"], kind, 10_000)
        }
    }

    private fun chapter(start: Any?, end: Any?, kind: String, scale: Long): EpisodeChapter? {
        val from = integer(start)?.takeIf { it >= 0 }?.div(scale) ?: return null
        val to = integer(end)?.takeIf { it > 0 }?.div(scale) ?: return null
        return EpisodeChapter(from, to, kind).takeIf { to > from }
    }

    private fun integer(value: Any?): Long? = when (value) {
        is String -> value.toLongOrNull()
        is Number -> value.toDouble().takeIf { it.isFinite() && it >= 0.0 && it < Long.MAX_VALUE.toDouble() }
            ?.let { number -> number.toLong().takeIf { it.toDouble() == number } }
        else -> null
    }
}
