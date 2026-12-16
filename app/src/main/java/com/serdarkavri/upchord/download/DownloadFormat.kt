package com.serdarkavri.upchord.download

import androidx.annotation.StringRes
import com.serdarkavri.upchord.R

/**
 * What a finished download is converted to, if anything.
 *
 * [ORIGINAL] keeps whatever container the source served. The other two ask for
 * a transcode after the transfer — see [Transcoder].
 */
enum class DownloadFormat(
    /** File extension the converted download is filed under. */
    val extension: String,
    /** The MIME type a new MediaStore row is created with. */
    val mimeType: String,
    /** What the Downloads list shows in place of the source's own rendition badge. */
    val badge: String?,
    @StringRes val label: Int,
) {
    ORIGINAL("", "", null, R.string.download_format_original),
    M4A("m4a", "audio/mp4", "AAC", R.string.download_format_m4a),
    MP3("mp3", "audio/mpeg", "MP3", R.string.download_format_mp3),
    ;

    /** Whether asking for this format changes anything about the file. */
    val converts: Boolean get() = this != ORIGINAL
}
