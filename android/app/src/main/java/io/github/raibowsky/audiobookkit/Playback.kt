package io.github.raibowsky.audiobookkit

import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ReaderApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Prefs.init(this)
        Playback.init(this)
        Model.start()
    }
}

/** 音檔播放：ExoPlayer、語速、睡眠定時。播放狀態是 Compose 狀態，只有讀它的畫面會重畫。 */
@OptIn(UnstableApi::class)
object Playback {
    const val SKIP_SECONDS = 15.0
    val rates = listOf(0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

    lateinit var exo: ExoPlayer
    lateinit var sessionPlayer: Player
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var isPlaying by mutableStateOf(false)
    var isBuffering by mutableStateOf(false)
    var position by mutableDoubleStateOf(0.0)
    var duration by mutableDoubleStateOf(0.0)
    var hasItem by mutableStateOf(false)
    /** 睡眠定時剩餘秒數；null = 沒開 */
    var sleepRemaining by mutableStateOf<Int?>(null)
    var sleepAtChapterEnd by mutableStateOf(false)
    private var sleepJob: Job? = null
    private var replacingItem = false

    private fun updatePlaybackState() {
        val state = exo.playbackState
        isBuffering = hasItem && state == Player.STATE_BUFFERING
        isPlaying = hasItem && exo.playWhenReady && (state == Player.STATE_READY || isBuffering)
        if (state == Player.STATE_READY && exo.duration > 0) duration = exo.duration / 1000.0
    }

    fun init(context: Context) {
        // 串流時每個請求都帶上當下的登入 cookie；本機檔案走檔案來源
        val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val withCookie = ResolvingDataSource.Factory(http) { spec ->
            val cookie = Api.cookie()
            if (cookie == null) spec else spec.withAdditionalHeaders(mapOf("Cookie" to cookie))
        }
        exo = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, withCookie)))
            .setSeekBackIncrementMs((SKIP_SECONDS * 1000).toLong())
            .setSeekForwardIncrementMs((SKIP_SECONDS * 1000).toLong())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        exo.setPlaybackSpeed(Prefs.rate)
        exo.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                updatePlaybackState()
                // 更換章節時，Model 可能已指向新章，不可再寫入舊音檔的位置。
                if (!playWhenReady && hasItem && !replacingItem && exo.playerError == null &&
                    exo.playbackState != Player.STATE_ENDED) {
                    position = exo.currentPosition / 1000.0
                    Model.saveNow()
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                updatePlaybackState()
                if (state == Player.STATE_ENDED && hasItem && !replacingItem && exo.playWhenReady) {
                    position = exo.currentPosition / 1000.0
                    Model.chapterEnded()
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                if (!hasItem || replacingItem) return
                exo.pause()
                updatePlaybackState()
                Model.playbackFailed()
            }
        })
        sessionPlayer = ChapterPlayer(exo)

        scope.launch {
            while (true) {
                delay(250)
                if (hasItem && exo.isPlaying) {
                    position = exo.currentPosition / 1000.0
                    Model.tick(position)
                }
            }
        }
    }

    fun load(uri: Uri, startAt: Double, autoplay: Boolean, title: String, artist: String, durationHint: Double, artwork: ByteArray?) {
        if (Prefs.textOnly) return
        val meta = MediaMetadata.Builder().setTitle(title).setArtist(artist)
        if (artwork != null) meta.setArtworkData(artwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        replacingItem = true
        try {
            hasItem = true
            duration = durationHint
            position = startAt.coerceAtLeast(0.0)
            exo.setMediaItem(MediaItem.Builder().setUri(uri).setMediaMetadata(meta.build()).build(), (position * 1000).toLong())
            exo.setPlaybackSpeed(Prefs.rate)
            exo.playWhenReady = autoplay
            exo.prepare()
        } finally {
            replacingItem = false
            updatePlaybackState()
        }
    }

    fun play() {
        if (Prefs.textOnly || !hasItem) return
        when (exo.playbackState) {
            Player.STATE_IDLE -> exo.prepare()
            Player.STATE_ENDED -> seek(0.0)
        }
        exo.play()
    }
    fun pause() { exo.pause() }
    fun seek(seconds: Double) {
        val target = clampPosition(seconds, duration)
        position = target
        if (hasItem) exo.seekTo((target * 1000).toLong())
    }
    fun skip(delta: Double) = Model.seekAudio(Model.audioPosition + delta)
    fun stop() {
        setSleep(null)
        hasItem = false
        exo.pause()
        exo.stop()
        exo.clearMediaItems()
        position = 0.0
        duration = 0.0
        updatePlaybackState()
    }

    fun setRate(rate: Float) {
        Prefs.rate = rate
        Prefs.save()
        exo.setPlaybackSpeed(rate)
    }

    fun setSleep(minutes: Int?) {
        sleepJob?.cancel()
        sleepAtChapterEnd = false
        sleepRemaining = minutes?.let { it * 60 }
        if (minutes == null) return
        val deadline = SystemClock.elapsedRealtime() + minutes * 60_000L
        sleepJob = scope.launch {
            while (true) {
                val remaining = deadline - SystemClock.elapsedRealtime()
                if (remaining <= 0) break
                sleepRemaining = ((remaining + 999) / 1000).toInt()
                delay(remaining.coerceAtMost(1000L))
            }
            sleepRemaining = null
            pause()
        }
    }

    fun sleepAfterThisChapter() {
        setSleep(null)
        sleepAtChapterEnd = true
    }

    val sleepLabel: String? get() = if (sleepAtChapterEnd) "本章" else sleepRemaining?.let { formatTime(it.toDouble()) }
}

/** 給通知列與鎖定畫面用：把「上一首／下一首」對應到上一章／下一章。 */
@OptIn(UnstableApi::class)
private class ChapterPlayer(player: Player) : ForwardingPlayer(player) {
    override fun play() {
        if (Playback.hasItem) Model.togglePlay(forcePlay = true)
    }
    override fun setPlayWhenReady(playWhenReady: Boolean) {
        if (playWhenReady) play() else pause()
    }
    override fun stop() {
        if (Playback.hasItem) Model.endListening()
    }
    override fun seekTo(positionMs: Long) {
        if (!Playback.hasItem) return
        Playback.seek(positionMs.coerceAtLeast(0L) / 1000.0)
        Model.externalSeek(Playback.position)
    }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (mediaItemIndex == currentMediaItemIndex) seekTo(positionMs)
    }
    override fun seekToDefaultPosition() = seekTo(0L)
    override fun seekToDefaultPosition(mediaItemIndex: Int) = seekTo(mediaItemIndex, 0L)
    override fun seekBack() { if (Playback.hasItem) Playback.skip(-Playback.SKIP_SECONDS) }
    override fun seekForward() { if (Playback.hasItem) Playback.skip(Playback.SKIP_SECONDS) }
    override fun getAvailableCommands(): Player.Commands = super.getAvailableCommands().buildUpon()
        .removeAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
        .addIf(Player.COMMAND_SEEK_TO_NEXT, hasNextMediaItem())
        .addIf(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, hasNextMediaItem())
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS, hasPreviousMediaItem())
        .addIf(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM, hasPreviousMediaItem())
        .build()
    override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
    override fun hasNextMediaItem() = Playback.hasItem && Model.hasNextAudio
    override fun hasPreviousMediaItem() = Playback.hasItem && Model.hasPreviousAudio
    override fun seekToNext() { if (hasNextMediaItem()) Model.nextAudioChapter() }
    override fun seekToNextMediaItem() = seekToNext()
    override fun seekToPrevious() { if (hasPreviousMediaItem()) Model.previousAudioChapter() }
    override fun seekToPreviousMediaItem() = seekToPrevious()
}

/** 讓播放在背景與鎖定畫面持續，並提供系統的媒體通知。 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        if (Prefs.textOnly) {
            stopSelf()
            return
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, Playback.sessionPlayer).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = if (Prefs.textOnly) null else session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!Playback.exo.playWhenReady) stopSelf()
    }

    override fun onDestroy() {
        session?.release()   // 播放器是整個 App 共用的，不在這裡釋放
        session = null
        super.onDestroy()
    }
}
