package io.github.originalrecipe1.unfurlit.data.extractor.bandcamp

import io.github.originalrecipe1.unfurlit.domain.model.ExtractedMedia
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionError
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionException
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionResult
import io.github.originalrecipe1.unfurlit.domain.model.PlaybackSource
import io.github.originalrecipe1.unfurlit.domain.model.StreamFormat
import io.github.originalrecipe1.unfurlit.util.UrlValidator
import org.json.JSONObject
import java.net.URI

/**
 * Reads a track page's own player data (`data-tralbum`) for its 128 kbit/s MP3 stream.
 * Bandcamp answers the bundled Python runtime with a client challenge that yt-dlp can
 * only pass with browser impersonation, which the app doesn't ship.
 */
internal object BandcampTrackParser {
    /** A track on an artist's `*.bandcamp.com` page; albums and custom domains are left to the engines. */
    fun canonicalPage(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        if (!UrlValidator.isAllowedHttps(url)) return null
        val host = uri.host?.lowercase() ?: return null
        if (!ARTIST_HOST.matches(host) || host == "www.bandcamp.com") return null
        val slug = TRACK_PATH.matchEntire(uri.rawPath.orEmpty())?.groupValues?.get(1) ?: return null
        return "https://$host/track/$slug"
    }

    fun parse(sourceUrl: String, pageUrl: String, html: String): ExtractionResult {
        if (html.length > MAX_PAGE_BYTES) fail(ExtractionError.ExtractionFailed)
        val attribute = TRALBUM.find(html)?.groupValues?.get(1) ?: fail(ExtractionError.ExtractionFailed)
        val tralbum = runCatching { JSONObject(unescape(attribute)) }
            .getOrElse { fail(ExtractionError.ExtractionFailed) }
        if (tralbum.optString("item_type") != "track") fail(ExtractionError.ExtractionFailed)
        val tracks = tralbum.optJSONArray("trackinfo") ?: fail(ExtractionError.ExtractionFailed)
        if (tracks.length() != 1) fail(ExtractionError.ExtractionFailed)
        val track = tracks.optJSONObject(0) ?: fail(ExtractionError.ExtractionFailed)
        // Tracks without a public stream (unreleased, or streaming turned off) carry no file.
        val stream = track.optJSONObject("file")?.text(STREAM_KEY) ?: fail(ExtractionError.MediaUnavailable)
        if (!UrlValidator.isAllowedHttps(stream)) fail(ExtractionError.UnsupportedUrl)
        val artwork = tralbum.optLong("art_id", 0).takeIf { it > 0 }
            ?.let { "https://f4.bcbits.com/img/a${it}_16.jpg" }
        val duration = track.optDouble("duration", -1.0).takeIf { it.isFinite() && it >= 0 }?.toLong()
        return ExtractionResult(
            sourceUrl = sourceUrl,
            platform = "Bandcamp",
            title = track.text("title")?.take(512),
            author = (track.text("artist") ?: tralbum.text("artist"))?.take(512),
            description = null,
            thumbnailUrl = artwork,
            media = listOf(
                ExtractedMedia.Audio(
                    source = PlaybackSource(
                        url = stream, headers = mapOf("Referer" to pageUrl), format = StreamFormat.Progressive,
                        mediaMimeType = null, formatId = STREAM_KEY,
                    ),
                    durationSeconds = duration,
                    artworkUrl = artwork,
                ),
            ),
        )
    }

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        val code = when {
            name.startsWith("#x", true) -> name.substring(2).toIntOrNull(16)
            name.startsWith('#') -> name.substring(1).toIntOrNull()
            else -> null
        }
        if (code != null && Character.isValidCodePoint(code) && code !in 0xD800..0xDFFF) String(Character.toChars(code))
        else ENTITIES[name] ?: match.value
    }

    private fun JSONObject.text(key: String): String? = optString(key)
        .trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun fail(error: ExtractionError): Nothing = throw ExtractionException(error)

    const val MAX_PAGE_BYTES = 4 * 1024 * 1024
    private const val STREAM_KEY = "mp3-128"
    private val ARTIST_HOST = Regex("[a-z0-9][a-z0-9-]*\\.bandcamp\\.com")
    private val TRACK_PATH = Regex("/track/([A-Za-z0-9_-]+)/?")
    private val TRALBUM = Regex("""\bdata-tralbum\s*=\s*"([^"]*)"""")
    private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);")
    private val ENTITIES = mapOf("quot" to "\"", "amp" to "&", "lt" to "<", "gt" to ">", "apos" to "'")
}
