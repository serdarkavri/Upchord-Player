package com.serdarkavri.upchord.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * Media3's retry budget, less the retries that cannot work: a URL googlevideo
 * has refused (403, 404, 410) is refused again a second later, so Media3's
 * default three more tries at a 1s/2s/3s backoff only delayed the re-resolve
 * that can fix it. Those fail at once; anything else keeps the default.
 */
@OptIn(UnstableApi::class)
object RefusalFailsFast : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (isUrlRefusal(loadErrorInfo.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

/** HTTP answers that say this URL will not be served, however often it is asked. */
private val REFUSALS = setOf(401, 403, 404, 410)

/** Whether [error], or anything it wraps, is googlevideo refusing the URL. */
fun isUrlRefusal(error: Throwable?): Boolean =
    generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }
        .take(8)
        .any { it is HttpDataSource.InvalidResponseCodeException && it.responseCode in REFUSALS }
