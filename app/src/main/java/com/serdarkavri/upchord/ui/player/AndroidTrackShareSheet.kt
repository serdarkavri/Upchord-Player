package com.serdarkavri.upchord.ui.player

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.playback.beam.BeamSheetMode
import com.serdarkavri.upchord.playback.beam.UpChordBeamState
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.settings.AppSettings
import com.serdarkavri.upchord.ui.components.IosSwitch
import com.serdarkavri.upchord.ui.haptics.Haptic
import com.serdarkavri.upchord.ui.haptics.rememberHaptics
import com.serdarkavri.upchord.ui.replay.ShareAction
import com.serdarkavri.upchord.ui.replay.cacheForSharing
import com.serdarkavri.upchord.ui.replay.saveToGallery
import com.serdarkavri.upchord.ui.replay.sendIntent
import com.serdarkavri.upchord.ui.screens.SegmentedControl
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AndroidTrackShareSheet(
    song: Song,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var style by remember(song.videoId) { mutableStateOf(TrackShareStyle.GRADIENT) }
    var story by remember(song.videoId) { mutableStateOf(true) }
    val showLogo by AppSettings.lyricsCardLogo.collectAsStateWithLifecycle()

    var image by remember(song.videoId) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(song.videoId) { mutableStateOf(false) }
    var saved by remember(song.videoId) { mutableStateOf(false) }
    var saving by remember(song.videoId) { mutableStateOf(false) }

    LaunchedEffect(song.videoId, style, story, showLogo) {
        image = null
        failed = false
        saved = false
        runCatching {
            image = renderTrackShareCard(
                context = context,
                song = song,
                style = style,
                story = story,
                showLogo = showLogo,
            )
        }.onFailure { failed = true }
    }

    val shareUrl = remember(song.videoId, song.isVideo) {
        if (song.isVideo) {
            "https://youtu.be/${song.videoId}"
        } else {
            "https://music.youtube.com/watch?v=${song.videoId}"
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF1B1B1F),
        contentColor = Color.White,
        dragHandle = null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(width = 38.dp, height = 4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.25f)),
            )

            Text(
                text = stringResource(
                    if (song.isVideo) R.string.track_share_title_video else R.string.track_share_title_song,
                ),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = Color.White,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )

            Text(
                text = stringResource(R.string.track_share_description),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )

            SegmentedControl(
                options = listOf(
                    stringResource(R.string.lyrics_share_gradient),
                    stringResource(R.string.lyrics_share_apple_canvas),
                    stringResource(R.string.lyrics_share_spotify_canvas),
                ),
                selectedIndex = TrackShareStyle.entries.indexOf(style),
                onSelect = {
                    haptics.play(Haptic.Tap)
                    style = TrackShareStyle.entries[it]
                },
            )

            val bitmap = image
            val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: if (story) 9f / 16f else 4f / 5f
            val previewH = (LocalConfiguration.current.screenHeightDp * 0.30f).dp
            val previewModifier = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentWidth()
                .height(previewH)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(18.dp))

            if (bitmap == null) {
                Box(
                    modifier = previewModifier.background(Color.White.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            } else {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = song.title,
                    modifier = previewModifier,
                )
            }

            ShareAction(
                label = stringResource(if (story) R.string.lyrics_share_story_revert else R.string.lyrics_share_story),
                icon = if (story) Icons.Rounded.Image else ImageVector.vectorResource(R.drawable.ic_instagram),
                accent = false,
                enabled = image != null,
                plainFill = TrackSharePlainFill,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.play(Haptic.Tap)
                    story = !story
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(TrackSharePlainFill)
                    .toggleable(
                        value = showLogo,
                        role = Role.Switch,
                        onValueChange = {
                            haptics.play(Haptic.Tap)
                            AppSettings.setLyricsCardLogo(it)
                        },
                    )
                    .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lyrics_share_show_logo),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                IosSwitch(checked = showLogo, onCheckedChange = null)
            }

            if (song.videoId.isNotBlank()) {
                ShareAction(
                    label = stringResource(R.string.track_share_link),
                    icon = Icons.Rounded.Link,
                    accent = false,
                    enabled = true,
                    plainFill = TrackSharePlainFill,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        haptics.play(Haptic.Tap)
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareUrl)
                        }
                        context.startActivity(Intent.createChooser(send, song.title))
                    },
                )
            }

            if (failed) {
                Text(
                    text = stringResource(R.string.couldnt_draw_picture),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShareAction(
                    label = stringResource(R.string.save),
                    icon = Icons.Rounded.Download,
                    accent = false,
                    enabled = image != null && !saving,
                    plainFill = TrackSharePlainFill,
                    modifier = Modifier.weight(1f),
                    saved = saved,
                    savedLabel = stringResource(R.string.saved_bang),
                    busy = saving,
                    busyLabel = stringResource(R.string.lyrics_share_saving),
                    onClick = {
                        val drawn = image ?: return@ShareAction
                        haptics.play(Haptic.Tap)
                        saved = false
                        saving = true
                        scope.launch {
                            val done = try {
                                saveToGallery(context, drawn, song.title, TRACK_FILE_PREFIX)
                            } finally {
                                saving = false
                            }
                            if (!done) failed = true
                            saved = done
                        }
                    },
                )
                ShareAction(
                    label = stringResource(R.string.share),
                    icon = Icons.Rounded.IosShare,
                    accent = true,
                    enabled = image != null && !saving,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val drawn = image ?: return@ShareAction
                        haptics.play(Haptic.Tap)
                        scope.launch {
                            val send = cacheForSharing(context, drawn, TRACK_FILE_NAME)?.let { uri ->
                                sendIntent(uri).apply {
                                    if (song.videoId.isNotBlank()) {
                                        putExtra(Intent.EXTRA_TEXT, "${song.title} — ${song.artist}\n$shareUrl")
                                    }
                                }
                            }
                            if (send == null) {
                                failed = true
                                saved = false
                            } else {
                                context.startActivity(Intent.createChooser(send, song.title))
                            }
                        }
                    },
                )
            }

            ShareAction(
                label = stringResource(R.string.nfc_beam_share_button),
                icon = Icons.Rounded.Nfc,
                accent = false,
                enabled = true,
                plainFill = TrackSharePlainFill,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.play(Haptic.Tap)
                    onDismiss()
                    UpChordBeamState.openBeamSheet(BeamSheetMode.SEND, song)
                },
            )
        }
    }
}

private val TrackSharePlainFill = Color.White.copy(alpha = 0.10f)
private const val TRACK_FILE_NAME = "track-share.png"
private const val TRACK_FILE_PREFIX = "upchord-share"
