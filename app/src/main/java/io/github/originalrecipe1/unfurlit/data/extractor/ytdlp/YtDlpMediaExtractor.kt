package io.github.originalrecipe1.unfurlit.data.extractor.ytdlp

import io.github.originalrecipe1.unfurlit.data.extractor.bandcamp.BandcampTrackExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.bandcamp.BandcampTrackParser
import io.github.originalrecipe1.unfurlit.data.extractor.gallerydl.GalleryDlJsonParser
import io.github.originalrecipe1.unfurlit.data.extractor.gallerydl.GalleryDlRunner
import io.github.originalrecipe1.unfurlit.data.extractor.pixiv.PixivArtworkExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.pixiv.PixivArtworkParser
import io.github.originalrecipe1.unfurlit.data.extractor.reddit.RedditLinks
import io.github.originalrecipe1.unfurlit.data.extractor.reddit.RedditPostExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.reddit.RedditPostParser
import io.github.originalrecipe1.unfurlit.data.network.UnsafeNetworkTargetException
import io.github.originalrecipe1.unfurlit.data.extractor.vimeo.VimeoPlayerRoute
import io.github.originalrecipe1.unfurlit.data.extractor.tiktok.TikTokLinks
import io.github.originalrecipe1.unfurlit.data.extractor.tiktok.TikTokPhotoExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.tiktok.TikTokPhotoParser
import io.github.originalrecipe1.unfurlit.data.extractor.tumblr.TumblrPostExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.tumblr.TumblrPostParser
import io.github.originalrecipe1.unfurlit.data.extractor.instagram.InstagramPhotoExtractor
import io.github.originalrecipe1.unfurlit.data.extractor.instagram.InstagramPhotoParser
import android.content.Context
import android.util.Log
import io.github.originalrecipe1.unfurlit.BuildConfig
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import io.github.originalrecipe1.unfurlit.data.network.UrlPreflight
import io.github.originalrecipe1.unfurlit.playback.PlaybackDiagnostics
import io.github.originalrecipe1.unfurlit.domain.extractor.MediaExtractor
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionError
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionException
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionResult
import io.github.originalrecipe1.unfurlit.util.SafeLog
import io.github.originalrecipe1.unfurlit.util.UrlValidator
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resumeWithException

class YtDlpMediaExtractor(
    context: Context,
) : MediaExtractor {
    private val appContext = context.applicationContext
    private val bundledYtDlpInstaller = BundledYtDlpInstaller(appContext)
    private val urlPreflight = UrlPreflight()
    private val galleryDlRunner = GalleryDlRunner(appContext)

    override suspend fun extract(url: String): ExtractionResult {
        val result = VimeoPlayerRoute.extract(url) { sourceUrl, requestUrl -> extractMedia(sourceUrl, requestUrl) }
        // Reddit post URLs carry the title; use it when no engine reported one.
        return if (result.title == null) {
            result.copy(title = RedditLinks.titleFromPostUrl(url))
        } else {
            result
        }
    }

    /** [tumblrEmbed] runs a link from a Tumblr post, which must never reach the Tumblr adapter again. */
    private suspend fun extractMedia(
        url: String,
        requestUrl: String,
        tumblrEmbed: Boolean = false,
        redditExternal: Boolean = false,
    ): ExtractionResult {
        // Normalize supported wrappers/post links before the usual URL safety preflight.
        val secureInputUrl = UrlValidator.toHttpsUrl(requestUrl)
            ?.let(RedditLinks::normalize)
            ?.let(TikTokLinks::normalize)
            ?.let { PixivArtworkParser.canonicalPage(it) ?: it }
            ?.let(UrlValidator::toHttpsUrl)
        if (secureInputUrl == null) {
            throw ExtractionException(ExtractionError.UnsupportedUrl)
        }

        return try {
            // The optional Tumblr GET performs the same public DNS/redirect checks as
            // preflight. Try it first so failure can fall back to the original URL.
            val tumblrPage = TumblrPostParser.canonicalPage(secureInputUrl)?.takeUnless { tumblrEmbed }
            tumblrPage?.let { pageUrl ->
                tumblrExtractor(url, redditExternal).extract(url, pageUrl)?.let { return it }
            }
            val resolvedUrl = urlPreflight.resolve(secureInputUrl)
            val extractionUrl = RedditLinks.keepPostOverGate(secureInputUrl, resolvedUrl)
            if (extractionUrl != resolvedUrl) {
                Log.i(TAG, "Ignoring a redirect from a Reddit post to a non-post Reddit page")
            }
            if (RedditLinks.useHtmlAdapter(extractionUrl, redditExternal)) {
                RedditPostExtractor(
                    extractManifest = { manifest ->
                        val checked = urlPreflight.resolve(manifest)
                        if (!RedditPostParser.isManifestUrl(checked)) {
                            throw ExtractionException(ExtractionError.UnsupportedUrl, UnsafeNetworkTargetException())
                        }
                        extractWithYtDlp(url, checked)
                    },
                    extractExternal = { external ->
                        VimeoPlayerRoute.extract(external) { _, target ->
                            extractMedia(url, target, tumblrEmbed = tumblrEmbed, redditExternal = true)
                        }
                    },
                ).extract(url, extractionUrl)?.let { return it }
            }
            RedditLinks.galleryUrl(secureInputUrl, extractionUrl)?.let { galleryUrl ->
                return runGalleryDl(url, galleryUrl)
            }
            PixivArtworkParser.canonicalPage(extractionUrl)?.let { pageUrl ->
                return PixivArtworkExtractor().extract(url, pageUrl)
            }
            // A non-Tumblr input can redirect to a post; never repeat a page attempt.
            if (tumblrPage == null && !tumblrEmbed) {
                TumblrPostParser.canonicalPage(extractionUrl)?.let { pageUrl ->
                    tumblrExtractor(url, redditExternal).extract(url, pageUrl)?.let { return it }
                }
            }
            TikTokPhotoParser.canonicalPage(extractionUrl)?.let { pageUrl ->
                return TikTokPhotoExtractor().extract(url, pageUrl)
            }
            BandcampTrackParser.canonicalPage(extractionUrl)?.let { pageUrl ->
                return BandcampTrackExtractor().extract(url, pageUrl)
            }
            InstagramPhotoParser.canonicalPage(extractionUrl)?.let { pageUrl ->
                InstagramPhotoExtractor().extract(url, pageUrl)?.let { return it }
            }
            extractWithGalleryDlFallback(
                extractionUrl,
                extractYtDlp = { extractWithYtDlp(url, extractionUrl) },
                extractGalleryDl = { galleryUrl -> runGalleryDl(url, galleryUrl) },
                onFailure = ::logFailure,
            )
        } catch (error: ExtractionException) {
            logFailure(error)
            throw error
        } catch (error: TimeoutCancellationException) {
            throw ExtractionException(ExtractionError.Timeout, error)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logFailure(error)
            throw ExtractionException(error.toDomainError(), error)
        }
    }

    // An embed takes the same URL checks, preflight and engines as a link the user shared.
    private fun tumblrExtractor(url: String, redditExternal: Boolean = false) = TumblrPostExtractor(extractEmbed = { embedUrl ->
        VimeoPlayerRoute.extract(embedUrl) { _, requestUrl -> extractMedia(url, requestUrl, tumblrEmbed = true, redditExternal = redditExternal) }
    })

    private suspend fun extractWithYtDlp(url: String, extractionUrl: String): ExtractionResult {
        val processId = "unfurlit-${UUID.randomUUID()}"
        val request = YoutubeDLRequest(extractionUrl).apply {
            addCommands(redditExtractorOptions(extractionUrl))
            addOption("--ignore-config")
            addOption("--skip-download")
            addOption("--playlist-end", MAX_MEDIA_ENTRIES.toString())
            addOption("--no-warnings")
            addOption("--format", PlaybackDiagnostics.formatSelector(FORMAT_SELECTOR))
            // Some public videos ask the default clients to sign in but still play
            // through YouTube's embedded player. Retain defaults for non-embeddable videos.
            // Accept an extra player request per YouTube extraction to avoid a full retry.
            // For players with the 8-digit signature timestamp, yt-dlp 2026.12.12 defaults
            // to the "tcl" player build, which the bundled QuickJS takes about 6 s longer
            // to solve than the build used before. The embed build is the smallest one
            // that returns the same formats. "default" keeps yt-dlp's other choices.
            addOption(
                "--extractor-args",
                "youtube:player_client=default,web_embedded;player_js_variant=default,001>embed_tcl",
            )
            addCommands(
                metadataLimits(
                    "title" to SHORT_METADATA_PATTERN,
                    "uploader" to SHORT_METADATA_PATTERN,
                    "channel" to SHORT_METADATA_PATTERN,
                    "creator" to SHORT_METADATA_PATTERN,
                    "description" to DESCRIPTION_PATTERN,
                    "playlist_title" to SHORT_METADATA_PATTERN,
                    "playlist_uploader" to SHORT_METADATA_PATTERN,
                    "playlist_description" to DESCRIPTION_PATTERN,
                ),
            )
            addOption("--print", OUTPUT_TEMPLATE)
        }
        val output = withTimeout(EXTRACTION_TIMEOUT_MILLIS) {
            executeCancellable(request, processId)
        }
        return YtDlpJsonParser.parse(url, output).also { result ->
            if (BuildConfig.DEBUG) {
                Log.d(
                    TAG,
                    "Extracted platform=${result.platform}, mediaCount=${result.media.size}",
                )
            }
        }
    }

    private suspend fun runGalleryDl(url: String, extractionUrl: String): ExtractionResult =
        withTimeout(GALLERY_DL_TIMEOUT_MILLIS) {
            // gallery-dl runs on the Python runtime that yt-dlp's setup installs.
            withContext(Dispatchers.IO) { ensureInitialized() }
            GalleryDlJsonParser.parse(url, galleryDlRunner.run(extractionUrl))
        }.also { result ->
            if (BuildConfig.DEBUG) {
                Log.d(TAG, "gallery-dl extracted platform=${result.platform}, mediaCount=${result.media.size}")
            }
        }

    private suspend fun executeCancellable(
        request: YoutubeDLRequest,
        processId: String,
    ): String = suspendCancellableCoroutine { continuation ->
        val future = executor.submit {
            try {
                ensureInitialized()
                val output = YoutubeDL.getInstance().execute(request, processId).out
                continuation.resumeWith(Result.success(output))
            } catch (error: Throwable) {
                continuation.resumeWithException(error)
            }
        }

        continuation.invokeOnCancellation {
            future.cancel(true)
            runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
        }
    }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(initializationLock) {
            if (!initialized) {
                bundledYtDlpInstaller.ensureCurrent()
                YoutubeDL.getInstance().init(appContext)
                initialized = true
            }
        }
    }

    @Volatile
    private var lastLoggedFailure: Throwable? = null

    private fun logFailure(error: Throwable) {
        val previous = lastLoggedFailure
        lastLoggedFailure = error
        if (repeatsLoggedFailure(error, previous)) return
        val detail = generateSequence(error) { it.cause }
            .mapNotNull(Throwable::message)
            .joinToString(" | ")
        Log.e(
            TAG,
            "Extraction failed (${error::class.java.simpleName}): ${SafeLog.redact(detail)}",
        )
    }

    private fun metadataLimits(vararg limits: Pair<String, String>): List<String> =
        limits.flatMap { (field, pattern) ->
            listOf("--replace-in-metadata", field, pattern, "\\1")
        }

    private companion object {
        const val TAG = "YtDlpExtractor"
        // Prefer lossy audio; FLAC/WAV remain usable when no lossy formats are offered.
        // Every branch excludes ALAC/AIFF and retains unknown codec metadata.
        const val FORMAT_SELECTOR =
            "bestvideo[height<=1080]+bestaudio[acodec!=?alac][acodec!=?aiff][acodec!=?flac][acodec!=?wav]/" +
                "best[height<=1080][acodec!=?alac][acodec!=?aiff][acodec!=?flac][acodec!=?wav]/" +
                "best[acodec!=?alac][acodec!=?aiff][acodec!=?flac][acodec!=?wav]/" +
                "bestvideo[height<=1080]+bestaudio[acodec!=?alac][acodec!=?aiff]/" +
                "best[height<=1080][acodec!=?alac][acodec!=?aiff]/" +
                "best[acodec!=?alac][acodec!=?aiff]"
        const val OUTPUT_TEMPLATE =
            "%(.{extractor_key,extractor,title,uploader,channel,creator,description," +
                "thumbnail,duration,url,protocol,ext,mime_type,vcodec,acodec,width," +
                "height,video_ext,audio_ext,http_headers,cookies,format_id,requested_formats," +
                "requested_downloads,playlist_title,playlist_uploader," +
                "playlist_description})j"
        const val SHORT_METADATA_PATTERN = "(?s)^(.{0,512}).*"
        const val DESCRIPTION_PATTERN = "(?s)^(.{0,16384}).*"
        const val EXTRACTION_TIMEOUT_MILLIS = 120_000L
        const val GALLERY_DL_TIMEOUT_MILLIS = 60_000L
        const val MAX_MEDIA_ENTRIES = 50
        val executor = Executors.newCachedThreadPool { runnable ->
            Thread(runnable, "unfurlit-ytdlp").apply { isDaemon = true }
        }
        val initializationLock = Any()

        @Volatile
        var initialized = false
    }
}

/**
 * True when [error] is, or wraps, the failure logged just before it. A Tumblr embed's
 * failure is logged by its own run and rethrown unchanged or wrapped by the post's run.
 */
internal fun repeatsLoggedFailure(error: Throwable, previous: Throwable?): Boolean =
    previous != null && generateSequence(error) { it.cause }.any { it === previous }
