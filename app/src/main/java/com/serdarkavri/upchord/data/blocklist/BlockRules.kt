package com.serdarkavri.upchord.data.blocklist

import com.serdarkavri.upchord.data.model.HomeShelf
import com.serdarkavri.upchord.data.model.ShelfItem
import com.serdarkavri.upchord.data.model.Song
import java.text.Normalizer
import java.util.Locale

/** A song kept out of recommendations, with what is needed to list it again in Settings. */
data class BlockedSong(val videoId: String, val title: String, val artist: String)

/**
 * An artist kept out of recommendations: by channel id when one was known,
 * and always by name, because most rows a feed or a radio returns carry no
 * per-artist id at all.
 */
data class BlockedArtist(val id: String?, val name: String)

/**
 * What [Blocklist] holds, and the whole of how it decides. Pure, so it can be
 * tested without a device.
 *
 * Names are compared folded: accents stripped, case ignored, only letters and
 * digits kept, so "Beyoncé" and "beyonce" are the same artist. A byline is
 * split into its credits on commas, "&", "•", "feat." and " x ", and an artist
 * is matched against each credit and against the byline whole. Splitting on
 * "and" is deliberately left out: it would turn "Florence and the Machine"
 * into "Florence", and hiding someone called Florence would hide them too.
 */
data class BlockRules(
    val songs: List<BlockedSong> = emptyList(),
    val artists: List<BlockedArtist> = emptyList(),
) {
    private val songIds: Set<String> = songs.mapTo(HashSet()) { it.videoId }
    private val artistIds: Set<String> = artists.mapNotNullTo(HashSet()) { it.id }
    private val artistNames: Set<String> = artists.mapNotNullTo(HashSet()) { fold(it.name).ifEmpty { null } }

    val isEmpty: Boolean get() = songs.isEmpty() && artists.isEmpty()

    fun blocksSong(videoId: String): Boolean = videoId in songIds

    fun blocksArtist(id: String?, name: String): Boolean =
        (id != null && id in artistIds) || fold(name).let { it.isNotEmpty() && it in artistNames }

    /** Whether [song] is hidden: the song itself, or any artist credited on it. */
    fun blocks(song: Song): Boolean {
        if (isEmpty) return false
        // Locals rather than the properties: Song comes from another module,
        // where Kotlin will not smart-cast its nullable fields.
        if (song.videoId in songIds) return true
        val leadId = song.artistId
        if (leadId != null && leadId in artistIds) return true
        for (credit in song.artists) {
            val id = credit.browseId
            if (id != null && id in artistIds) return true
            if (fold(credit.name) in artistNames) return true
        }
        return namesIn(song.artist).any { it in artistNames }
    }

    /** Whether a feed card is hidden: a hidden song, a hidden artist's page, or a card bylined by one. */
    fun blocks(item: ShelfItem): Boolean {
        if (isEmpty) return false
        val videoId = item.videoId
        val browseId = item.browseId
        if (videoId != null && videoId in songIds) return true
        if (browseId != null && browseId in artistIds) return true
        // An artist's own card, hidden by name: its title is the artist.
        if (videoId == null && browseId != null && browseId.startsWith("UC") && fold(item.title) in artistNames) {
            return true
        }
        return namesIn(item.subtitle).any { it in artistNames }
    }

    companion object {
        val EMPTY = BlockRules()

        private val CREDIT_SEPARATORS = Regex("""\s*(?:,|&|•|·|\s[xX]\s|\s(?:feat|ft)\.?\s)\s*""")

        /** The first credit in a byline, as written, or null for a blank one. */
        fun leadName(byline: String): String? =
            byline.split(CREDIT_SEPARATORS).firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

        /** Every credit in a byline, folded, plus the byline whole. */
        internal fun namesIn(byline: String): Set<String> {
            if (byline.isBlank()) return emptySet()
            val names = HashSet<String>()
            fold(byline).takeIf { it.isNotEmpty() }?.let(names::add)
            byline.split(CREDIT_SEPARATORS).forEach { part ->
                fold(part).takeIf { it.isNotEmpty() }?.let(names::add)
            }
            return names
        }

        fun fold(name: String): String =
            Normalizer.normalize(name, Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "")
                .lowercase(Locale.ROOT)
                .filter { it.isLetterOrDigit() }
    }
}

/** These shelves without their hidden cards, and without any shelf that leaves empty. */
fun List<HomeShelf>.withoutBlocked(rules: BlockRules): List<HomeShelf> {
    if (rules.isEmpty) return this
    return mapNotNull { shelf ->
        val items = shelf.items.filterNot(rules::blocks)
        when {
            items.size == shelf.items.size -> shelf
            items.isEmpty() -> null
            else -> shelf.copy(items = items)
        }
    }
}
