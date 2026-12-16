package com.serdarkavri.upchord.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.sources.MediaServers
import com.serdarkavri.upchord.data.sources.SourceConfig
import com.serdarkavri.upchord.data.sources.SourceHealth
import com.serdarkavri.upchord.data.sources.SourceRegistry
import com.serdarkavri.upchord.ui.components.EditorField
import com.serdarkavri.upchord.ui.components.ServerEditorAlert
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Adds or edits the listener's own Jellyfin or Navidrome server: its address,
 * username and password.
 *
 * Test and Save ask the same question, as in [SourceEditorAlert]: what is at
 * this address, and does it accept the sign-in. Save stores the result only
 * once the server has been recognised and signed in to — a wrong password is
 * not worth storing, unlike an addon that is merely asleep.
 *
 * Editing never shows the stored password. Left blank, the stored sign-in is
 * kept, as long as the address and the username are unchanged.
 */
@Composable
internal fun MediaServerEditorAlert(
    hazeState: HazeState,
    config: SourceConfig,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
    onDelete: () -> Unit,
    scope: CoroutineScope,
) {
    val isNew = SourceRegistry.config(config.id) == null
    var baseUrl by remember { mutableStateOf(config.baseUrl) }
    var username by remember { mutableStateOf(config.username) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsGood by remember { mutableStateOf(false) }

    val connected = stringResource(R.string.connected)
    val unreadable = stringResource(R.string.source_unrecognised)
    val alreadyAdded = stringResource(R.string.source_already_added)

    fun run(thenSave: Boolean) {
        busy = true
        status = null
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                MediaServers.connect(baseUrl, username, password, config.takeUnless { isNew })
            }
            val server = found.getOrNull()
            if (server == null) {
                statusIsGood = false
                status = found.exceptionOrNull()?.message ?: unreadable
                busy = false
                return@launch
            }
            SourceRegistry.duplicateOf(server.baseUrl, exceptId = config.id.takeUnless { isNew })
                ?.let { existing ->
                    statusIsGood = false
                    status = String.format(alreadyAdded, existing.displayName)
                    busy = false
                    return@launch
                }
            val health = withContext(Dispatchers.IO) {
                runCatching { SourceRegistry.probeCandidate(server) }
                    .getOrElse { SourceHealth.Unreachable(it.message ?: "Failed") }
            }
            statusIsGood = health.isOk
            status = when (health) {
                is SourceHealth.Ok -> listOfNotNull(connected, server.kind.label, health.detail)
                    .distinct()
                    .joinToString(" · ")
                is SourceHealth.Rejected -> health.reason
                is SourceHealth.Unreachable -> health.reason
            }
            busy = false
            if (thenSave && health.isOk) {
                if (isNew) SourceRegistry.add(server) else SourceRegistry.update(server)
                onSaved()
            }
        }
    }

    ServerEditorAlert(
        hazeState = hazeState,
        title = if (isNew) stringResource(R.string.add_media_server) else config.displayName,
        description = stringResource(R.string.media_server_description),
        fields = listOf(
            // A result describes what was typed when it ran; any edit clears it.
            EditorField(
                value = baseUrl,
                onChange = { baseUrl = it; status = null },
                placeholder = "https://music.example.com",
                keyboardType = KeyboardType.Uri,
            ),
            EditorField(
                value = username,
                onChange = { username = it; status = null },
                placeholder = stringResource(R.string.username),
            ),
            EditorField(
                value = password,
                onChange = { password = it; status = null },
                placeholder = if (isNew) {
                    stringResource(R.string.password)
                } else {
                    stringResource(R.string.media_server_password_unchanged)
                },
                keyboardType = KeyboardType.Password,
                isPassword = true,
            ),
        ),
        status = status,
        statusIsGood = statusIsGood,
        testing = busy,
        canSubmit = baseUrl.isNotBlank() && username.isNotBlank() && (password.isNotEmpty() || !isNew),
        onTest = { run(thenSave = false) },
        onSave = { run(thenSave = true) },
        removeLabel = stringResource(R.string.remove_source),
        onRemove = if (isNew) null else onDelete,
        onDismiss = onDismiss,
    )
}
