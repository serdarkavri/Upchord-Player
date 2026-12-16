package com.serdarkavri.upchord.ui.beam

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Nfc
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.playback.beam.BeamPacket
import com.serdarkavri.upchord.playback.beam.BeamSheetMode
import com.serdarkavri.upchord.playback.beam.UpChordBeamManager
import com.serdarkavri.upchord.playback.beam.UpChordBeamState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NfcBeamSheet(
    currentSong: Song?,
    currentPositionMs: Long,
    onAcceptIncoming: (BeamPacket) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val mode by UpChordBeamState.sheetMode.collectAsStateWithLifecycle()
    val pendingSong by UpChordBeamState.pendingSendSong.collectAsStateWithLifecycle()
    val sendingTrack by UpChordBeamState.sendingTrack.collectAsStateWithLifecycle()
    val sendDelivered by UpChordBeamState.sendDelivered.collectAsStateWithLifecycle()
    val incomingTrack by UpChordBeamState.incomingTrack.collectAsStateWithLifecycle()

    val nfcAvailable = remember { UpChordBeamManager.isNfcAvailable(context) }
    var nfcEnabled by remember { mutableStateOf(UpChordBeamManager.isNfcEnabled(context)) }

    // Refresh NFC hardware state when returning from Android NFC Settings
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                nfcEnabled = UpChordBeamManager.isNfcEnabled(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            UpChordBeamManager.stopSending()
            UpChordBeamState.setReceivingActive(false)
        }
    }

    val targetSong = pendingSong ?: currentSong

    // Automatically switch hardware between HCE Sender and NFC ReaderMode when tab changes
    LaunchedEffect(mode, targetSong?.videoId, targetSong?.localUri, nfcEnabled) {
        if (!nfcAvailable || !nfcEnabled) {
            UpChordBeamManager.stopSending()
            UpChordBeamState.setReceivingActive(false)
            return@LaunchedEffect
        }
        when (mode) {
            BeamSheetMode.SEND -> {
                UpChordBeamState.setReceivingActive(false)
                if (targetSong != null) {
                    val pos = if (pendingSong == null) currentPositionMs else 0L
                    UpChordBeamManager.startSending(context, targetSong, pos)
                } else {
                    UpChordBeamManager.stopSending()
                }
            }
            BeamSheetMode.RECEIVE -> {
                UpChordBeamManager.stopSending()
                UpChordBeamState.dismissIncoming()
                UpChordBeamState.setReceivingActive(true)
            }
        }
    }

    val pulse by rememberInfiniteTransition(label = "nfcPulse").animateFloat(
        initialValue = 0.94f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(1000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "nfcPulseScale",
    )

    ModalBottomSheet(
        onDismissRequest = {
            UpChordBeamManager.stopSending()
            UpChordBeamState.setReceivingActive(false)
            onDismiss()
        },
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = stringResource(R.string.nfc_beam_sheet_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            )

            // Explicit Send / Receive mode switcher
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ModeChip(
                    selected = mode == BeamSheetMode.SEND,
                    icon = Icons.Rounded.Send,
                    label = stringResource(R.string.nfc_beam_mode_send),
                    modifier = Modifier.weight(1f),
                    onClick = { UpChordBeamState.setSheetMode(BeamSheetMode.SEND) },
                )
                ModeChip(
                    selected = mode == BeamSheetMode.RECEIVE,
                    icon = Icons.Rounded.Download,
                    label = stringResource(R.string.nfc_beam_mode_receive),
                    modifier = Modifier.weight(1f),
                    onClick = { UpChordBeamState.setSheetMode(BeamSheetMode.RECEIVE) },
                )
            }

            if (!nfcAvailable) {
                Text(
                    text = stringResource(R.string.nfc_beam_unavailable),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            } else if (!nfcEnabled) {
                Text(
                    text = stringResource(R.string.nfc_beam_disabled_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                Button(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NFC_SETTINGS))
                        }
                    },
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.nfc_beam_open_settings))
                }
            } else {
                val activePulse = (mode == BeamSheetMode.SEND && sendingTrack != null && !sendDelivered) ||
                    (mode == BeamSheetMode.RECEIVE && incomingTrack == null)

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(124.dp),
                ) {
                    if (activePulse) {
                        Box(
                            modifier = Modifier
                                .size(116.dp)
                                .scale(pulse)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(78.dp)
                            .clip(CircleShape)
                            .background(
                                if (sendDelivered || incomingTrack != null) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            ),
                    ) {
                        Icon(
                            imageVector = if (sendDelivered || incomingTrack != null) {
                                Icons.Rounded.CheckCircle
                            } else {
                                Icons.Rounded.Nfc
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(36.dp),
                        )
                    }
                }

                when (mode) {
                    BeamSheetMode.SEND -> {
                        if (targetSong == null) {
                            Text(
                                text = stringResource(R.string.nfc_beam_no_track),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            TrackPreviewCard(
                                title = targetSong.title,
                                artist = targetSong.artist,
                                thumbnailUrl = targetSong.thumbnailUrl,
                            )
                            Text(
                                text = if (sendDelivered) {
                                    stringResource(R.string.nfc_beam_sent)
                                } else {
                                    stringResource(R.string.nfc_beam_touch_hint_send)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (sendDelivered) {
                                    MaterialTheme.colorScheme.tertiary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                textAlign = TextAlign.Center,
                            )
                            if (sendDelivered) {
                                OutlinedButton(
                                    onClick = {
                                        val pos = if (pendingSong == null) currentPositionMs else 0L
                                        UpChordBeamManager.startSending(context, targetSong, pos)
                                    },
                                ) {
                                    Text(stringResource(R.string.nfc_beam_send_again))
                                }
                            }
                        }
                    }

                    BeamSheetMode.RECEIVE -> {
                        val received = incomingTrack
                        if (received != null) {
                            TrackPreviewCard(
                                title = received.title,
                                artist = received.artist,
                                thumbnailUrl = received.artworkUrl.ifBlank { null },
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        UpChordBeamState.dismissIncoming()
                                        UpChordBeamState.setReceivingActive(true)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(stringResource(R.string.nfc_beam_scan_again))
                                }
                                Button(
                                    onClick = {
                                        onAcceptIncoming(received)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(stringResource(R.string.nfc_beam_play_now))
                                }
                            }
                        } else {
                            Text(
                                text = stringResource(R.string.nfc_beam_scanning_title),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = stringResource(R.string.nfc_beam_touch_hint_receive),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeChip(
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent,
            )
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TrackPreviewCard(
    title: String,
    artist: String,
    thumbnailUrl: String?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = thumbnailUrl,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
