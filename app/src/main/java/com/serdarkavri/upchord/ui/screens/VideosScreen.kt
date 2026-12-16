package com.serdarkavri.upchord.ui.screens

import android.Manifest
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.serdarkavri.upchord.R
import com.serdarkavri.upchord.data.LocalMediaRepository
import com.serdarkavri.upchord.data.model.Song
import com.serdarkavri.upchord.data.model.UiState
import com.serdarkavri.upchord.data.model.playingRowMatcher
import com.serdarkavri.upchord.ui.components.MessageState
import com.serdarkavri.upchord.ui.components.ROW_DIVIDER_INSET
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Local device videos state for UpChord Player.
 * Scans MediaStore.Video.Media with folder filtering and instant local search.
 */
@Stable
class VideosState(private val scope: CoroutineScope) {

    /** Live search text bound to the top search bar. */
    var field by mutableStateOf("")

    /** Selected folder name, or null for all folders. */
    var selectedFolder by mutableStateOf<String?>(null)

    var hasPermission by mutableStateOf(false)
        private set

    var list by mutableStateOf<UiState<List<Song>>>(UiState.Loading)
        private set

    private var scanJob: Job? = null

    /** Keeps MainActivity top search bar onSubmit compatible. */
    fun open(query: String) {
        field = query.trim()
    }

    fun refresh(context: Context) {
        val granted = LocalMediaRepository.hasVideoPermission(context)
        hasPermission = granted
        if (!granted) {
            list = UiState.Success(emptyList())
            return
        }
        scanJob?.cancel()
        list = UiState.Loading
        scanJob = scope.launch {
            val scanned = runCatching { LocalMediaRepository.getLocalVideos(context) }
                .getOrDefault(emptyList())
            list = UiState.Success(scanned)
        }
    }
}

private object LocalVideoThumbCache {
    private val cache = object : LruCache<String, Bitmap>(64) {}

    fun get(uri: String): Bitmap? = cache.get(uri)

    fun put(uri: String, bitmap: Bitmap) {
        cache.put(uri, bitmap)
    }
}

@Composable
private fun LocalVideoThumbnail(
    uri: String,
    durationText: String?,
    isActive: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var bitmap by remember(uri) { mutableStateOf(LocalVideoThumbCache.get(uri)) }

    LaunchedEffect(uri) {
        if (bitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val parsed = Uri.parse(uri)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(parsed, Size(320, 180), null)
                } else {
                    val mmr = MediaMetadataRetriever()
                    try {
                        mmr.setDataSource(context, parsed)
                        mmr.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        runCatching { mmr.release() }
                    }
                }
            }.getOrNull()
        }
        if (loaded != null) {
            LocalVideoThumbCache.put(uri, loaded)
            bitmap = loaded
        }
    }

    Box(
        modifier = modifier
            .size(width = 112.dp, height = 64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.VideoLibrary,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(24.dp),
            )
        }
        if (isActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }
        }
        if (!durationText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color.Black.copy(alpha = 0.74f))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            ) {
                Text(
                    text = durationText,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun VideosScreen(
    state: VideosState,
    listState: LazyListState,
    onSongClick: (List<Song>, Int) -> Unit,
    onSongLongPress: (Song) -> Unit,
    onSongSwipe: (Song) -> Unit,
    contentPadding: PaddingValues,
    currentSong: Song? = null,
    isPlaying: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val permissionName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_VIDEO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        state.refresh(context)
    }

    LaunchedEffect(Unit) {
        state.refresh(context)
    }

    val allVideos = (state.list as? UiState.Success)?.data.orEmpty()
    val folders = remember(allVideos) {
        allVideos.groupBy { it.albumName.orEmpty().ifBlank { "Videolar" } }
            .entries
            .sortedByDescending { it.value.size }
            .map { it.key to it.value.size }
    }
    val query = state.field.trim()
    val filteredVideos = remember(allVideos, state.selectedFolder, query) {
        allVideos.filter { video ->
            val matchesFolder = state.selectedFolder == null ||
                (video.albumName ?: "Videolar") == state.selectedFolder
            val matchesQuery = query.isEmpty() ||
                video.title.contains(query, ignoreCase = true) ||
                video.artist.contains(query, ignoreCase = true) ||
                (video.albumName?.contains(query, ignoreCase = true) == true)
            matchesFolder && matchesQuery
        }
    }
    val isRowPlaying = remember(filteredVideos, currentSong) { playingRowMatcher(filteredVideos, currentSong) }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item(key = "local-video-folders") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "folder:all") {
                    FilterChip(
                        selected = state.selectedFolder == null,
                        onClick = { state.selectedFolder = null },
                        label = { Text("${stringResource(R.string.videos)} (${allVideos.size})") },
                    )
                }
                items(folders, key = { "folder:${it.first}" }) { (folder, count) ->
                    FilterChip(
                        selected = state.selectedFolder == folder,
                        onClick = {
                            state.selectedFolder = if (state.selectedFolder == folder) null else folder
                        },
                        label = { Text("$folder ($count)") },
                    )
                }
                item(key = "folder:refresh") {
                    AssistChip(
                        onClick = { state.refresh(context) },
                        label = { Text(stringResource(R.string.retry)) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
            }
        }

        if (!state.hasPermission) {
            item(key = "video-permission") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 28.dp, vertical = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VideoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(44.dp),
                    )
                    Text(
                        text = stringResource(R.string.storage_required_read),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = { permissionLauncher.launch(permissionName) }) {
                        Text(stringResource(R.string.island_step_permissions_title))
                    }
                }
            }
            return@LazyColumn
        }

        when (state.list) {
            is UiState.Loading -> {
                item(key = "video-loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
            }
            is UiState.Error -> {
                item(key = "video-error") {
                    MessageState(
                        message = (state.list as UiState.Error).message,
                        actionLabel = stringResource(R.string.retry),
                        onAction = { state.refresh(context) },
                    )
                }
            }
            is UiState.Success -> {
                if (filteredVideos.isEmpty()) {
                    item(key = "video-empty") {
                        MessageState(
                            message = stringResource(R.string.no_results),
                            actionLabel = stringResource(R.string.retry),
                            onAction = { state.refresh(context) },
                        )
                    }
                } else {
                    itemsIndexed(
                        items = filteredVideos,
                        key = { _, song -> song.videoId },
                    ) { index, video ->
                        val active = isRowPlaying(video)
                        Column {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = { onSongClick(filteredVideos, index) },
                                        onLongClick = { onSongLongPress(video) },
                                    )
                                    .padding(horizontal = 20.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                LocalVideoThumbnail(
                                    uri = video.localUri ?: video.videoId,
                                    durationText = video.durationText,
                                    isActive = active && isPlaying,
                                )
                                Spacer(Modifier.width(14.dp))
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = video.title,
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (active) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onBackground
                                        },
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (video.artist.isNotBlank()) {
                                        Text(
                                            text = video.artist,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            if (index < filteredVideos.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = ROW_DIVIDER_INSET, end = 20.dp),
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    }
                    item(key = "video-bottom-spacer") {
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }
    }
}
