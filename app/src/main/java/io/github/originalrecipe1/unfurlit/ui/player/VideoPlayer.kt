package io.github.originalrecipe1.unfurlit.ui.player

import android.graphics.Color
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.C
import androidx.media3.ui.PlayerView
import io.github.originalrecipe1.unfurlit.domain.model.ExtractedMedia
import io.github.originalrecipe1.unfurlit.playback.ActivePlayback
import io.github.originalrecipe1.unfurlit.playback.PlaybackDiagnostics
import io.github.originalrecipe1.unfurlit.domain.model.ExtractionResult
import io.github.originalrecipe1.unfurlit.R

@UnstableApi
@Composable
fun VideoPlayer(
    extraction: ExtractionResult,
    video: ExtractedMedia.Video,
    onRetry: () -> Unit,
    onViewed: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    autoShowControls: Boolean = true,
    fullscreen: Boolean = false,
    onFullscreenChange: (Boolean) -> Unit = {},
    resume: PlaybackResume? = null,
    refreshing: Boolean = false,
    onPlaybackForbidden: (Long, Boolean) -> Boolean = { _, _ -> false },
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val playbackClient = LocalPlaybackHttpClient.current
    val player = remember(video, extraction.title, extraction.author, resume, playbackClient) {
        buildMediaPlayer(context, C.AUDIO_CONTENT_TYPE_MOVIE).apply {
            val timing = PlaybackDiagnostics.watch(this)
            setMediaSource(
                Media3PlaybackMapper(context, playbackClient, timing).map(extraction, video),
                resume?.positionMs ?: 0L,
            )
            playWhenReady = active && (resume?.playWhenReady ?: true)
            prepare()
        }
    }
    // Follows the PlayerView controller. It starts hidden: an autoplaying video never
    // shows the controller, so the visibility listener alone would never report it.
    var controlsVisible by remember(video) { mutableStateOf(false) }
    var playbackFailed by remember(player) { mutableStateOf(false) }
    var viewReported by remember(video) { mutableStateOf(false) }
    var displayAspectRatio by remember(video) { mutableStateOf<Float?>(null) }
    val currentOnViewed by rememberUpdatedState(onViewed)
    val currentOnPlaybackForbidden by rememberUpdatedState(onPlaybackForbidden)
    val currentActive by rememberUpdatedState(active)
    val pictureInPicture = LocalPictureInPicture.current
    val inPictureInPicture = pictureInPicture?.inPictureInPicture == true

    var wasActive by remember(player) { mutableStateOf(active) }
    LaunchedEffect(player, active) {
        if (!active) player.pause()
        else if (!wasActive) player.play()
        wasActive = active
    }

    // Playback continues in the background; closing the picture-in-picture window
    // pauses it (see PictureInPictureController).
    DisposableEffect(player) {
        val playerListener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val recovering = currentActive && error.isHttpForbidden() &&
                    currentOnPlaybackForbidden(player.currentPosition, player.playWhenReady)
                playbackFailed = !recovering
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && !viewReported) {
                    viewReported = true
                    currentOnViewed()
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                displayAspectRatio = calculateDisplayAspectRatio(
                    width = videoSize.width,
                    height = videoSize.height,
                    pixelWidthHeightRatio = videoSize.pixelWidthHeightRatio,
                )
            }
        }
        player.addListener(playerListener)
        onDispose {
            player.removeListener(playerListener)
            player.release()
        }
    }

    // In the background only the sound is heard, so stop decoding video (and, for
    // separate streams, downloading it) until the app is visible again.
    DisposableEffect(player, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> player.setVideoTrackDisabled(true)
                Lifecycle.Event.ON_START -> player.setVideoTrackDisabled(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Declared after the effect above so the player is detached before it is released.
    DisposableEffect(pictureInPicture, player, active) {
        if (active) {
            pictureInPicture?.attach(player)
            ActivePlayback.attach(context, player)
        }
        onDispose {
            pictureInPicture?.detach(player)
            ActivePlayback.detach(player)
        }
    }

    Box(
        modifier = modifier
            .then(
                if (fullscreen) {
                    Modifier.fillMaxSize()
                } else {
                    Modifier.aspectRatio(
                        displayAspectRatio ?: DEFAULT_VIDEO_ASPECT_RATIO,
                    )
                },
            )
            .background(androidx.compose.ui.graphics.Color.Black),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { viewContext ->
                (LayoutInflater.from(viewContext).inflate(
                    R.layout.video_player, FrameLayout(viewContext), false,
                ) as PlayerView).apply {
                    setBackgroundColor(Color.BLACK)
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    useController = true
                    controllerAutoShow = autoShowControls
                    controllerShowTimeoutMs = 3_000
                    controllerHideOnTouch = true
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                        controlsVisible = visibility == View.VISIBLE
                    })
                    keepScreenOn = true
                    this.player = player
                    if (!autoShowControls) hideController()
                }
            },
            update = {
                it.controllerAutoShow = autoShowControls
                it.player = player
                // The PiP window shows only the video; it has its own play/pause action.
                it.useController = !inPictureInPicture
                // Clear controls on the outgoing page so swiping back stays unobstructed.
                if (!active && !autoShowControls) it.hideController()
                // The listener only reports changes; a new player or video may leave the
                // controller as it was.
                controlsVisible = it.isControllerFullyVisible
            },
            onRelease = {
                it.visibility = View.INVISIBLE
                it.keepScreenOn = false
                it.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?)
                it.player = null
            },
        )

        if (controlsVisible && !inPictureInPicture) Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(8.dp),
            color = androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.58f),
            contentColor = androidx.compose.ui.graphics.Color.White,
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Row {
                if (pictureInPicture?.supported == true) {
                    IconButton(onClick = pictureInPicture::enter) {
                        Icon(
                            painter = painterResource(R.drawable.ic_picture_in_picture),
                            contentDescription = stringResource(R.string.enter_picture_in_picture),
                        )
                    }
                }
                IconButton(onClick = { onFullscreenChange(!fullscreen) }) {
                    Icon(
                        painter = painterResource(
                            if (fullscreen) {
                                R.drawable.ic_fullscreen_exit
                            } else {
                                R.drawable.ic_fullscreen
                            },
                        ),
                        contentDescription = if (fullscreen) {
                            stringResource(R.string.exit_fullscreen)
                        } else {
                            stringResource(R.string.enter_fullscreen)
                        },
                    )
                }
            }
        }

        if (refreshing) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else if (playbackFailed) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.errorContainer)
                    .padding(20.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(
                    12.dp,
                    Alignment.CenterVertically,
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.playback_video_failed),
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.titleMedium,
                )
                Button(
                    onClick = onRetry,
                    modifier = Modifier.sizeIn(minHeight = 48.dp),
                ) {
                    Text(stringResource(R.string.action_extract_again))
                }
            }
        }
    }
}

private fun Player.setVideoTrackDisabled(disabled: Boolean) {
    if (trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO) == disabled) return
    trackSelectionParameters = trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, disabled)
        .build()
}

internal fun calculateDisplayAspectRatio(
    width: Int,
    height: Int,
    pixelWidthHeightRatio: Float,
): Float? {
    if (width <= 0 || height <= 0 || pixelWidthHeightRatio <= 0f) return null

    val displayRatio = width.toFloat() * pixelWidthHeightRatio / height.toFloat()
    return displayRatio.takeIf {
        it.isFinite() && it in MIN_VIDEO_ASPECT_RATIO..MAX_VIDEO_ASPECT_RATIO
    }
}

private const val DEFAULT_VIDEO_ASPECT_RATIO = 16f / 9f
private const val MIN_VIDEO_ASPECT_RATIO = 0.1f
private const val MAX_VIDEO_ASPECT_RATIO = 10f
