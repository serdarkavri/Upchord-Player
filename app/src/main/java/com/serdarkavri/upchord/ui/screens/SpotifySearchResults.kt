package com.serdarkavri.upchord.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.model.UiState
import com.serdarkavri.upchord.data.model.isUnresolvedSpotify
import com.serdarkavri.upchord.data.model.playingRowMatcher
import com.serdarkavri.upchord.ui.components.MessageState
import com.serdarkavri.upchord.ui.components.ROW_DIVIDER_INSET
import com.serdarkavri.upchord.ui.components.SongRow
import com.serdarkavri.upchord.ui.components.songListSkeleton

/**
 * The Search tab's Spotify source: Spotify's tracks for the query, each with a
 * small Spotify mark.
 *
 * A row arrives as a match in progress and becomes its YouTube Music song once
 * found — see [com.serdarkavri.upchord.ui.MainViewModel.spotifyResults] — so
 * only a found row plays or opens a menu. Signed out, the page asks for the
 * sign-in rather than for a query, since without it nothing can be searched.
 */
fun LazyListScope.spotifySearchResults(
    query: String,
    results: UiState<List<Song>>?,
    signedIn: Boolean,
    currentSong: Song?,
    isPlaying: Boolean,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    onSignIn: () -> Unit,
) {
    if (!signedIn) {
        item(key = "spotify:signin") {
            MessageState(
                message = stringResource(R.string.search_spotify_signed_out),
                actionLabel = stringResource(R.string.spotify_sign_in),
                onAction = onSignIn,
            )
        }
        return
    }
    when (results) {
        null -> Unit
        is UiState.Loading -> songListSkeleton(count = 10, keyPrefix = "skeleton:spotify")
        is UiState.Error -> item(key = "spotify:error") { MessageState(message = results.message) }
        is UiState.Success -> {
            val songs = results.data
            if (songs.isEmpty()) {
                if (query.isNotEmpty()) {
                    item(key = "spotify:empty") { MessageState(message = stringResource(R.string.no_results)) }
                }
                return
            }
            val isCurrentRow = playingRowMatcher(songs, currentSong)
            items(count = songs.size, key = { "spotify:${songs[it].videoId}:$it" }) { index ->
                val song = songs[index]
                val ready = !song.isUnresolvedSpotify
                SongRow(
                    song = song,
                    onClick = { if (ready) onSongClick(songs, index) },
                    onLongPress = if (ready) ({ onSongLongPress(song) }) else null,
                    onSwipeToQueue = if (ready) ({ onSongSwipe(song) }) else null,
                    isCurrent = isCurrentRow(song),
                    isPlaying = isCurrentRow(song) && isPlaying,
                    searchPlayingStyle = true,
                    trailing = { SpotifyMark() },
                )
                if (index < songs.lastIndex) {
                    HorizontalDivider(
                        modifier = Modifier.padding(start = ROW_DIVIDER_INSET),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    )
                }
            }
        }
    }
}

/** The small Spotify mark on a row that came from Spotify. */
@Composable
fun SpotifyMark(modifier: Modifier = Modifier) {
    Icon(
        painter = painterResource(R.drawable.ic_spotify_badge),
        contentDescription = stringResource(R.string.spotify),
        tint = Color.Unspecified,
        modifier = modifier.size(16.dp),
    )
}
