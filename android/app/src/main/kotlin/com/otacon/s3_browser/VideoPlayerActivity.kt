package com.otacon.s3_browser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * Fullscreen native video player: the Android equivalent of the
 * AVPlayerViewController that AppDelegate.presentVideoPlayer shows on iOS.
 * Streams the presigned S3 URL directly and plays with sound regardless of
 * other apps (requests audio focus, like the iOS .playback session category).
 */
class VideoPlayerActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private var resumePositionMs = 0L
    private var playWhenReady = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        playerView = PlayerView(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            setShowNextButton(false)
            setShowPreviousButton(false)
            keepScreenOn = true
        }
        setContentView(playerView)
        @Suppress("DEPRECATION")
        playerView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)

        savedInstanceState?.let {
            resumePositionMs = it.getLong(KEY_POSITION)
            playWhenReady = it.getBoolean(KEY_PLAY_WHEN_READY, true)
        }
    }

    override fun onStart() {
        super.onStart()
        val url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        player = ExoPlayer.Builder(this).build().also { exo ->
            exo.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            exo.setMediaItem(MediaItem.fromUri(url))
            exo.seekTo(resumePositionMs)
            exo.playWhenReady = playWhenReady
            exo.prepare()
            playerView.player = exo
        }
    }

    override fun onStop() {
        super.onStop()
        player?.let {
            resumePositionMs = it.currentPosition
            playWhenReady = it.playWhenReady
            it.release()
        }
        player = null
        playerView.player = null
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong(KEY_POSITION, player?.currentPosition ?: resumePositionMs)
        outState.putBoolean(KEY_PLAY_WHEN_READY, player?.playWhenReady ?: playWhenReady)
    }

    companion object {
        private const val EXTRA_URL = "url"
        private const val KEY_POSITION = "position"
        private const val KEY_PLAY_WHEN_READY = "playWhenReady"

        fun intent(context: Context, url: String) =
            Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_URL, url)
    }
}
