@file:androidx.annotation.OptIn(UnstableApi::class)

package com.ohrbit.app.media

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.ohrbit.app.DiagLog
import com.ohrbit.app.OhrbitApp
import com.ohrbit.app.MainActivity
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import java.io.FileNotFoundException

/**
 * Hosts the player and its media session: lock screen, notification, Bluetooth buttons, Android
 * Auto/Wear controls and "resume" from the system media panel all come from here.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val scope = MainScope()
    private val container get() = (application as OhrbitApp).container

    override fun onCreate() {
        super.onCreate()
        DiagLog.i("Service", "PlaybackService.onCreate")
        // Updated synchronously by ExoPlayer's own listener (no 500ms ticker lag) and read safely
        // from ExoPlayer's loader thread by PatientLoadErrorPolicy.
        val playerBuffering = java.util.concurrent.atomic.AtomicBoolean(false)
        val playerPlayWhenReady = java.util.concurrent.atomic.AtomicBoolean(false)
        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                // Reads through the shown provider's caches (looked up per file, so a provider switch applies).
                DefaultMediaSourceFactory(DataSource.Factory { container.caches.playerDataSourceFactory.createDataSource() })
                    .setLoadErrorHandlingPolicy(
                        PatientLoadErrorPolicy(
                            isOnline = { container.connectivity.state.value.online },
                            isBuffering = playerBuffering::get,
                            playWhenReady = playerPlayWhenReady::get,
                        ) {
                            container.playback.onStreamLoadFailing()
                        },
                    )
            )
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Audio is ~1 MB/min: a few minutes of RAM buffer smooths over short dropouts;
            // the disk read-ahead covers long ones.
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 5 * 60_000, 1_000, 2_000).build())
            .build()
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playerPlayWhenReady.set(player.playWhenReady)
                playerBuffering.set(player.playbackState == Player.STATE_BUFFERING && player.playWhenReady)
            }
        })

        val coordinator = container.playback
        val player = BookPlayer(exo, coordinator)
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val bitmapLoader = CacheBitmapLoader(
            EmbeddedCoverBitmapLoader(
                DataSourceBitmapLoader.Builder(this).setDataSourceFactory(container.caches.httpFactory).build(),
                container,
            )
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(open)
            .setBitmapLoader(bitmapLoader)
            .setCallback(SessionCallback())
            .build()
            .also { it.setMediaButtonPreferences(buttons()) }
        coordinator.attach(exo)
    }

    private fun buttons(): List<CommandButton> {
        val s = container.settings.current
        return listOf(
            CommandButton.Builder(backIcon(s.skipBackSec))
                .setDisplayName("Back ${s.skipBackSec} seconds")
                .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setSlots(CommandButton.SLOT_BACK)
                .build(),
            CommandButton.Builder(forwardIcon(s.skipForwardSec))
                .setDisplayName("Forward ${s.skipForwardSec} seconds")
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setSlots(CommandButton.SLOT_FORWARD)
                .build(),
        )
    }

    private fun backIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_BACK_5
        10 -> CommandButton.ICON_SKIP_BACK_10
        15 -> CommandButton.ICON_SKIP_BACK_15
        30 -> CommandButton.ICON_SKIP_BACK_30
        else -> CommandButton.ICON_SKIP_BACK
    }

    private fun forwardIcon(sec: Int) = when (sec) {
        5 -> CommandButton.ICON_SKIP_FORWARD_5
        10 -> CommandButton.ICON_SKIP_FORWARD_10
        15 -> CommandButton.ICON_SKIP_FORWARD_15
        30 -> CommandButton.ICON_SKIP_FORWARD_30
        else -> CommandButton.ICON_SKIP_FORWARD
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * The last book is prepared (paused) when the app opens so play starts instantly; that alone
     * shouldn't put a media notification up. Show it once the user has actually played something.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (!(application as OhrbitApp).container.playback.userStartedPlayback) return
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        DiagLog.i("Service", "onTaskRemoved playWhenReady=${player?.playWhenReady} items=${player?.mediaItemCount}")
        // Swiping the app away while paused ends the session; while playing, keep listening.
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            container.playback.saveNow()
            stopSelf()
        }
    }

    override fun onDestroy() {
        DiagLog.i("Service", "PlaybackService.onDestroy")
        container.playback.detach()
        session?.run {
            player.release()
            release()
        }
        session = null
        scope.cancel()
        super.onDestroy()
    }

    private inner class SessionCallback : MediaSession.Callback {
        /** "Resume" from the system media controls after the app was closed or the phone rebooted. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            DiagLog.i("Service", "onPlaybackResumption isForPlayback=$isForPlayback")
            container.playback.resumptionItems() ?: throw UnsupportedOperationException("Nothing to resume")
        }
    }
}

/**
 * The player the session exposes. Skip buttons and headset next/previous move through the whole
 * book's timeline (across files) by the listener's chosen intervals, instead of jumping files.
 */
private class BookPlayer(player: ExoPlayer, private val coordinator: PlaybackCoordinator) : ForwardingPlayer(player) {
    // Play requests from the notification, lock screen, headphones or Assistant.
    // PlaybackCoordinator holds the raw ExoPlayer (not BookPlayer), so routing through it runs the
    // same cross-device resume check without recursion.
    override fun play() {
        if (!coordinator.resumePlayback()) {
            coordinator.userStartedPlayback = true
            super.play()
        }
    }

    override fun pause() {
        coordinator.pause()
        super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) {
            if (!coordinator.resumePlayback()) {
                coordinator.userStartedPlayback = true
                super.setPlayWhenReady(true)
            }
        } else {
            coordinator.pause()
            super.setPlayWhenReady(false)
        }
    }

    override fun seekBack() = coordinator.skipBack()
    override fun seekForward() = coordinator.skipForward()
    override fun seekToNext() = coordinator.skipForward()
    override fun seekToPrevious() = coordinator.skipBack()
    override fun seekToNextMediaItem() = coordinator.nextChapter()
    override fun seekToPreviousMediaItem() = coordinator.previousChapter()
    override fun getSeekBackIncrement(): Long = coordinator.skipBackMs
    override fun getSeekForwardIncrement(): Long = coordinator.skipForwardMs

    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .addAll(Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS)
        .build()

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)
}

/**
 * Keeps retrying network loads instead of failing playback: when the connection drops, the
 * player plays whatever is cached and then waits, resuming by itself when the network returns.
 * Once the buffer actually runs dry while offline ([isBuffering] && ![isOnline]), stops retrying
 * so ExoPlayer releases [C.WAKE_MODE_NETWORK] until connectivity returns.
 * Errors that won't fix themselves (missing file, auth) still fail fast.
 */
internal class PatientLoadErrorPolicy(
    private val isOnline: () -> Boolean = { true },
    private val isBuffering: () -> Boolean = { false },
    private val playWhenReady: () -> Boolean = { true },
    private val onRetrying: () -> Unit,
) : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val e = loadErrorInfo.exception
        if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 400..499) return C.TIME_UNSET
        if (e is FileNotFoundException) return C.TIME_UNSET
        if (e is androidx.media3.common.ParserException) return C.TIME_UNSET
        if (!isOnline()) {
            // If buffered audio has run out while offline, fail cleanly so ExoPlayer releases its
            // network wake lock and lets PlaybackCoordinator.onNetworkBack() resume later.
            // If we're still playing buffered audio, back off slowly so we don't abort playback.
            return if (isBuffering()) C.TIME_UNSET else OFFLINE_BUFFERED_RETRY_MS
        }
        // Retried silently, so tell the UI: otherwise an unreachable server looks like a dead play button.
        // Only notify while the listener actually wants playback; background loads while paused must not
        // re-set waitingForNetwork and interfere with tapping Play.
        if (playWhenReady()) onRetrying()
        return minOf(1_000L * loadErrorInfo.errorCount, 5_000L)
    }

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = Int.MAX_VALUE

    companion object {
        const val OFFLINE_BUFFERED_RETRY_MS = 30_000L
    }
}
