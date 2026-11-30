package io.github.originalrecipe1.unfurlit.data.extractor.bandcamp

import io.github.originalrecipe1.unfurlit.domain.model.ExtractedMedia
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionError
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionException
import io.github.originalrecipe1.unfurlit.domain.model.StreamFormat
import org.junit.Assert.*
import org.junit.Test

class BandcampTrackParserTest {
    private val source = "https://example.bandcamp.com/track/example-track?from=share"
    private val page = "https://example.bandcamp.com/track/example-track"
    private val fixture = javaClass.getResource("/bandcamp/track.html")!!.readText()
    private val stream = "https://t4.bcbits.com/stream/abc/mp3-128/2650410135?p=0&ts=1&t=x&token=1_y"

    @Test fun readsTheTrackStreamAndMetadata() {
        val result = BandcampTrackParser.parse(source, page, fixture)
        assertEquals(source, result.sourceUrl)
        assertEquals("Bandcamp", result.platform)
        assertEquals("Example & Track \"Live\"", result.title)
        assertEquals("Example Artist", result.author)
        assertEquals("https://f4.bcbits.com/img/a1270682128_16.jpg", result.thumbnailUrl)
        val audio = result.media.single() as ExtractedMedia.Audio
        assertEquals(stream, audio.source.url)
        assertEquals(StreamFormat.Progressive, audio.source.format)
        assertEquals(page, audio.source.headers["Referer"])
        assertEquals(260L, audio.durationSeconds)
        assertEquals(result.thumbnailUrl, audio.artworkUrl)
        assertNull(result.backgroundAudio)
    }

    @Test fun prefersTheTrackArtistAndToleratesMissingArtAndDuration() {
        val result = BandcampTrackParser.parse(source, page, fixture
            .replace("&quot;artist&quot;:null", "&quot;artist&quot;:&quot;Guest&quot;")
            .replace("&quot;art_id&quot;:1270682128", "&quot;art_id&quot;:null")
            .replace("&quot;duration&quot;:260.877", "&quot;duration&quot;:null"))
        assertEquals("Guest", result.author)
        assertNull(result.thumbnailUrl)
        val audio = result.media.single() as ExtractedMedia.Audio
        assertNull(audio.artworkUrl)
        assertNull(audio.durationSeconds)
    }

    @Test fun recognizesOnlyArtistTrackPages() {
        assertEquals(page, BandcampTrackParser.canonicalPage(source))
        assertEquals(page, BandcampTrackParser.canonicalPage("https://Example.bandcamp.com/track/example-track/"))
        listOf(
            "http://example.bandcamp.com/track/example-track",
            "https://example.bandcamp.com/album/example-album",
            "https://example.bandcamp.com/track/",
            "https://example.bandcamp.com/track/a/b",
            "https://example.bandcamp.com/",
            "https://bandcamp.com/track/example-track",
            "https://www.bandcamp.com/track/example-track",
            "https://a.b.bandcamp.com/track/example-track",
            "https://example.bandcamp.com.evil.example/track/example-track",
            "https://evil.example/track/example-track",
            "not a url",
        ).forEach { assertNull(it, BandcampTrackParser.canonicalPage(it)) }
    }

    @Test fun reportsTracksWithoutAPublicStreamAsUnavailable() {
        assertError(ExtractionError.MediaUnavailable,
            fixture.replace(Regex("&quot;file&quot;:\\{[^}]*\\}"), "&quot;file&quot;:null"))
        assertError(ExtractionError.MediaUnavailable, fixture.replace("mp3-128&quot;:", "mp3-v0&quot;:"))
    }

    @Test fun rejectsUnsafeStreamUrls() {
        assertError(ExtractionError.UnsupportedUrl, fixture.replace("https://t4.bcbits.com/stream", "http://t4.bcbits.com/stream"))
        assertError(ExtractionError.UnsupportedUrl, fixture.replace("https://t4.bcbits.com/stream", "https://127.0.0.1/stream"))
    }

    @Test fun rejectsPagesThatAreNotASingleTrack() {
        assertError(ExtractionError.ExtractionFailed, "<html><title>Client Challenge</title></html>")
        assertError(ExtractionError.ExtractionFailed, fixture.replace("data-tralbum=\"", "data-tralbum=\"{"))
        assertError(ExtractionError.ExtractionFailed,
            fixture.replace("&quot;item_type&quot;:&quot;track&quot;", "&quot;item_type&quot;:&quot;album&quot;"))
        assertError(ExtractionError.ExtractionFailed, fixture.replace("&quot;trackinfo&quot;:[", "&quot;trackinfo&quot;:[{},"))
        assertError(ExtractionError.ExtractionFailed, "x".repeat(BandcampTrackParser.MAX_PAGE_BYTES + 1))
    }

    private fun assertError(expected: ExtractionError, html: String) {
        val error = assertThrows(ExtractionException::class.java) { BandcampTrackParser.parse(source, page, html) }
        assertEquals(expected, error.error)
    }
}
