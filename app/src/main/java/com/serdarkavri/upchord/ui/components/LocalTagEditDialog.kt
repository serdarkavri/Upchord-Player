package com.serdarkavri.upchord.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.LocalTagEdits
import com.serdarkavri.upchord.data.model.Song

/**
 * Title, artist and album for a file on the device, saved as a correction in
 * UpChord and never written into the file — see [LocalTagEdits].
 *
 * Opens on what the library shows now, corrections included. A field left
 * blank keeps the file's own value; Reset drops every correction for the file.
 */
@Composable
internal fun LocalTagEditDialog(song: Song, onDismiss: () -> Unit) {
    val localUri = song.localUri ?: return
    var title by remember(localUri) { mutableStateOf(song.title) }
    var artist by remember(localUri) { mutableStateOf(song.artist) }
    var album by remember(localUri) { mutableStateOf(song.albumName.orEmpty()) }
    val before = remember(localUri) { LocalTagEdits.editFor(localUri) }
    val edited = before != null

    // A field is stored only when it was changed here or was already a
    // correction, so a file whose tags are fixed later still shows them for
    // the fields nobody touched.
    fun pick(now: String, shown: String?, kept: String?): String? =
        now.trim().ifEmpty { null }?.takeIf { it != shown || kept != null }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.edit_song_info)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.tag_title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = artist,
                    onValueChange = { artist = it },
                    label = { Text(stringResource(R.string.tag_artist)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = album,
                    onValueChange = { album = it },
                    label = { Text(stringResource(R.string.tag_album)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.edit_song_info_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Row {
                if (edited) {
                    TextButton(onClick = {
                        LocalTagEdits.set(localUri, LocalTagEdits.Edit(null, null, null))
                        onDismiss()
                    }) {
                        Text(stringResource(R.string.reset_tag_edits))
                    }
                }
                TextButton(onClick = {
                    LocalTagEdits.set(
                        localUri,
                        LocalTagEdits.Edit(
                            title = pick(title, song.title, before?.title),
                            artist = pick(artist, song.artist, before?.artist),
                            album = pick(album, song.albumName, before?.album),
                        ),
                    )
                    onDismiss()
                }) {
                    Text(stringResource(R.string.save))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
