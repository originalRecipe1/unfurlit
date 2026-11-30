package io.github.originalrecipe1.unfurlit.data.extractor.bandcamp

import io.github.originalrecipe1.unfurlit.data.network.PublicPageLoader
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionResult
import okhttp3.Request

internal class BandcampTrackExtractor {
    suspend fun extract(sourceUrl: String, pageUrl: String): ExtractionResult =
        BandcampTrackParser.parse(sourceUrl, pageUrl,
            PublicPageLoader.load(Request.Builder().url(pageUrl).build()))
}
