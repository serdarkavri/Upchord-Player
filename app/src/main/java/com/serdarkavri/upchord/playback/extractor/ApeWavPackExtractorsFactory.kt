package com.serdarkavri.upchord.playback.extractor

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory

/**
 * The stock extractors plus the two lossless containers Media3 cannot open.
 * Both sniff their own magic, so order only decides who looks first.
 */
@UnstableApi
class ApeWavPackExtractorsFactory(
    private val delegate: ExtractorsFactory = DefaultExtractorsFactory(),
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> =
        arrayOf(ApeExtractor(), WavPackExtractor(), *delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        arrayOf(ApeExtractor(), WavPackExtractor(), *delegate.createExtractors(uri, responseHeaders))
}
