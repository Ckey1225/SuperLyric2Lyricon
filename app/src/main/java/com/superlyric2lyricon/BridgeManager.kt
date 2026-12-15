/*
 * Copyright 2026 SuperLyric2Lyricon Contributors
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package com.superlyric2lyricon

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.hchen.superlyricapi.LyricListener
import com.hchen.superlyricapi.LyricView
import com.hchen.superlyricapi.Receiver
import com.hchen.superlyricapi.SessionSnapshot
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.model.PlaybackState
import com.hchen.superlyricapi.model.Stop
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.provider.ConnectionListener
import io.github.proify.lyricon.provider.LyriconFactory
import io.github.proify.lyricon.provider.LyriconProvider
import io.github.proify.lyricon.provider.ProviderLogo
import io.github.proify.lyricon.provider.ProviderMetadata
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Bridges SuperLyric 5.0 (SuperLyricApi 5.0 Binder / v4 frame transport) to Lyricon Provider.
 *
 * Every callback from either binder side is posted to a single worker thread, so all state
 * mutations and provider calls are serialized. UI-facing fields are @Volatile for polling.
 */
object BridgeManager {

    private const val TAG = "S2LBridge"
    private const val MAX_LOG_LINES = 500
    private const val HEALTH_INTERVAL_MS = 3_000L
    private const val POSITION_INTERVAL_MS = 750L
    private const val RECONNECT_THROTTLE_MS = 10_000L
    private const val POSITION_MIN_DELTA_MS = 80L

    enum class LyriconState { IDLE, CONNECTING, CONNECTED, DISCONNECTED }

    data class UiState(
        val running: Boolean,
        val superLyricStatus: SuperLyric.ServiceStatus,
        val superLyricRegistered: Boolean,
        val lyriconState: LyriconState,
        val songTitle: String?,
        val songArtist: String?,
        val lineCount: Int,
        val currentLine: String?,
        val positionMs: Long,
        val playing: Boolean,
    )

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "s2l-bridge").apply { isDaemon = true }
    }

    // ---- UI-visible state ----
    @Volatile
    var isRunning: Boolean = false
        private set

    @Volatile
    var loggingEnabled: Boolean = true

    @Volatile
    var superLyricStatus: SuperLyric.ServiceStatus = SuperLyric.ServiceStatus.UNAVAILABLE
        private set

    @Volatile
    var superLyricRegistered: Boolean = false
        private set

    @Volatile
    var lyriconState: LyriconState = LyriconState.IDLE
        private set

    @Volatile
    var songTitle: String? = null
        private set

    @Volatile
    var songArtist: String? = null
        private set

    @Volatile
    var lineCount: Int = 0
        private set

    @Volatile
    var currentLine: String? = null
        private set

    @Volatile
    var positionMs: Long = 0L
        private set

    @Volatile
    var playing: Boolean = false
        private set

    // ---- Logs (guarded by logLock) ----
    private val logLock = Any()
    private val logLines = ArrayDeque<String>()

    // ---- Worker-thread-only state ----
    private var provider: LyriconProvider? = null
    private var currentSong: Song? = null
    private var lastSignature: String? = null
    private var lastView: LyricView? = null
    private var lastPlaying: Boolean = false
    private var lastSentPlaying: Boolean? = null
    private var lastSentPosition: Long = -1L
    private var healthFuture: ScheduledFuture<*>? = null
    private var positionFuture: ScheduledFuture<*>? = null
    private var lastSuperLyricRegisterAttemptAt = 0L
    private var lastLyriconRegisterAttemptAt = 0L

    private val lyricListener = object : LyricListener {
        override fun onLyric(view: LyricView) {
            post { handleLyric(view) }
        }

        override fun onStop(stop: Stop) {
            post { handleStop(stop) }
        }
    }

    fun uiState(): UiState = UiState(
        running = isRunning,
        superLyricStatus = superLyricStatus,
        superLyricRegistered = superLyricRegistered,
        lyriconState = lyriconState,
        songTitle = songTitle,
        songArtist = songArtist,
        lineCount = lineCount,
        currentLine = currentLine,
        positionMs = positionMs,
        playing = playing,
    )

    fun logsSnapshot(): List<String> = synchronized(logLock) { logLines.toList() }

    fun clearLogs() = synchronized(logLock) { logLines.clear() }

    fun start(context: Context) {
        if (isRunning) return
        isRunning = true
        val app = context.applicationContext
        post {
            if (!isRunning) return@post
            log("[Bridge] Starting (SuperLyricApi 5.0 + Lyricon Provider 0.1.70)...")
            try {
                ensureProvider(app)
            } catch (t: Throwable) {
                Log.e(TAG, "createProvider failed", t)
                log("[Bridge] createProvider failed: ${t.message}")
            }
            try {
                registerSuperLyric()
            } catch (t: Throwable) {
                Log.e(TAG, "register receiver failed", t)
                log("[Bridge] register receiver failed: ${t.message}")
            }
            syncLatest()
            startLoops()
        }
    }

    fun stop(context: Context) {
        if (!isRunning && provider == null) return
        isRunning = false
        post {
            log("[Bridge] Stopping...")
            healthFuture?.cancel(false)
            healthFuture = null
            positionFuture?.cancel(false)
            positionFuture = null
            runCatching { SuperLyric.receiver().unregister(lyricListener) }
            superLyricRegistered = false
            val p = provider
            provider = null
            if (p != null) {
                runCatching { p.unregister() }
                runCatching { p.destroy() }
            }
            lyriconState = LyriconState.IDLE
            clearPlaybackCache()
            log("[Bridge] Stopped")
        }
    }

    private fun post(block: () -> Unit) {
        if (worker.isShutdown) return
        worker.execute {
            try {
                block()
            } catch (t: Throwable) {
                Log.e(TAG, "worker task failed", t)
                log("[Bridge] error: ${t.message}")
            }
        }
    }

    private fun startLoops() {
        healthFuture?.cancel(false)
        healthFuture = worker.scheduleWithFixedDelay(
            { post { healthCheck() } },
            HEALTH_INTERVAL_MS,
            HEALTH_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
        positionFuture?.cancel(false)
        positionFuture = worker.scheduleWithFixedDelay(
            { post { tickPosition() } },
            POSITION_INTERVAL_MS,
            POSITION_INTERVAL_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun ensureProvider(context: Context) {
        if (provider != null) return
        val logo = runCatching {
            context.resources.openRawResource(R.raw.lyricon_logo).bufferedReader().use { it.readText() }
                .let { ProviderLogo.fromSvg(it) }
        }.getOrNull()
        val metadata = ProviderMetadata(
            mapOf(
                "name" to "SuperLyric2Lyricon",
                "author" to "SuperLyric2Lyricon",
                "description" to "Bridge SuperLyric 5.0 data to Lyricon",
            )
        )
        val created = LyriconFactory.createProvider(
            context = context,
            providerPackageName = context.packageName,
            playerPackageName = context.packageName,
            logo = logo,
            metadata = metadata,
        )
        created.autoSync = true
        created.service.addConnectionListener(object : ConnectionListener {
            override fun onConnected(provider: LyriconProvider) = onLyriconConnected("Connected")
            override fun onReconnected(provider: LyriconProvider) = onLyriconConnected("Reconnected")
            override fun onDisconnected(provider: LyriconProvider) = onLyriconDisconnected("Disconnected")
            override fun onConnectTimeout(provider: LyriconProvider) = onLyriconDisconnected("Connect timeout")
        })
        provider = created
        lyriconState = LyriconState.CONNECTING
        lastLyriconRegisterAttemptAt = SystemClock.elapsedRealtime()
        val registered = runCatching { created.register() }.getOrDefault(false)
        log("[→ Lyricon] register() = $registered")
    }

    private fun onLyriconConnected(reason: String) {
        post {
            if (!isRunning) return@post
            lyriconState = LyriconState.CONNECTED
            log("[→ Lyricon] $reason")
            replayState()
        }
    }

    private fun onLyriconDisconnected(reason: String) {
        post {
            lyriconState = LyriconState.DISCONNECTED
            log("[→ Lyricon] $reason")
        }
    }

    private fun registerSuperLyric(): Boolean {
        lastSuperLyricRegisterAttemptAt = SystemClock.elapsedRealtime()
        val result = runCatching { SuperLyric.receiver().register(lyricListener) }
            .onFailure { log("[← SuperLyric] register threw: ${it.message}") }
            .getOrNull()
        superLyricRegistered = result == Receiver.RegisterResult.OK ||
            result == Receiver.RegisterResult.UNCONFIRMED
        log("[← SuperLyric] register() = ${result ?: "failed"}")
        refreshSuperLyricStatus()
        return superLyricRegistered
    }

    private fun refreshSuperLyricStatus() {
        superLyricStatus = runCatching { SuperLyric.status() }
            .getOrDefault(SuperLyric.ServiceStatus.UNAVAILABLE)
    }

    private fun syncLatest() {
        val snapshot = runCatching { SuperLyric.receiver().latest() }
            .onFailure { log("[← SuperLyric] latest() threw: ${it.message}") }
            .getOrNull() ?: return
        when (snapshot) {
            is SessionSnapshot.Active -> {
                log("[← SuperLyric] latest = Active (${snapshot.view})")
                handleLyric(snapshot.view)
            }
            is SessionSnapshot.Ended -> {
                log("[← SuperLyric] latest = Ended (${snapshot.stop})")
                handleStop(snapshot.stop)
            }
            SessionSnapshot.Idle -> log("[← SuperLyric] latest = Idle")
            SessionSnapshot.Unavailable -> log("[← SuperLyric] latest = Unavailable")
        }
    }

    private fun healthCheck() {
        if (!isRunning) return
        val now = SystemClock.elapsedRealtime()
        val status = runCatching { SuperLyric.status() }
            .getOrDefault(SuperLyric.ServiceStatus.UNAVAILABLE)
        superLyricStatus = status

        val serviceUp = status == SuperLyric.ServiceStatus.V4 ||
            status == SuperLyric.ServiceStatus.V5 ||
            status == SuperLyric.ServiceStatus.LEGACY
        if (serviceUp) {
            val registered = runCatching { SuperLyric.receiver().isRegistered(lyricListener) }
                .getOrDefault(false)
            superLyricRegistered = registered
            if (!registered && now - lastSuperLyricRegisterAttemptAt >= RECONNECT_THROTTLE_MS) {
                log("[← SuperLyric] subscription lost, re-registering")
                if (registerSuperLyric()) syncLatest()
            }
        } else {
            superLyricRegistered = false
        }

        if (lyriconState != LyriconState.CONNECTED && provider != null &&
            now - lastLyriconRegisterAttemptAt >= RECONNECT_THROTTLE_MS
        ) {
            lastLyriconRegisterAttemptAt = now
            val p = provider
            val ok = runCatching { p?.register() }.getOrDefault(false)
            log("[→ Lyricon] reconnect register() = $ok")
        }
    }

    private fun handleLyric(view: LyricView) {
        if (!isRunning) return
        val now = SystemClock.elapsedRealtime()
        val isPlaying = view.state == PlaybackState.PLAYING
        val position = view.positionAt(now).coerceAtLeast(0L)
        lastView = view
        lastPlaying = isPlaying

        val song = LyricConverter.toSong(view.lyric)
        val signature = LyricConverter.signature(song)
        if (signature != lastSignature) {
            lastSignature = signature
            currentSong = song
            val p = provider
            runCatching { p?.player?.setDisplayTranslation(true) }
            runCatching { p?.player?.setDisplayRoma(true) }
            val ok = runCatching { p?.player?.setSong(song) }.getOrDefault(false)
            log("[→ Lyricon] setSong(\"${song.name}\" - ${song.artist}, lines=${song.lyrics?.size ?: 0}, duration=${song.duration}) = $ok")
            lastSentPosition = -1L
            lastSentPlaying = null
        }

        songTitle = view.lyric.title.takeIf { it.isNotBlank() } ?: song.name
        songArtist = view.lyric.artist.takeIf { it.isNotBlank() }
        lineCount = song.lyrics?.size ?: 0
        currentLine = view.line?.text
        positionMs = position
        playing = isPlaying

        if (lastSentPlaying != isPlaying) {
            val ok = runCatching { provider?.player?.setPlaybackState(isPlaying) }.getOrDefault(false)
            lastSentPlaying = isPlaying
            log("[→ Lyricon] setPlaybackState($isPlaying) = $ok")
        }
        sendPosition(position, force = true)
    }

    private fun handleStop(stop: Stop) {
        if (!isRunning) return
        log("[← SuperLyric] Stop(id=${stop.id}, reason=${stop.reason})")
        val p = provider
        val stateOk = runCatching { p?.player?.setPlaybackState(false) }.getOrDefault(false)
        lastSentPlaying = false
        val clearOk = runCatching { p?.player?.setSong(null) }.getOrDefault(false)
        runCatching { p?.player?.setPosition(0L) }
        log("[→ Lyricon] setPlaybackState(false) = $stateOk, setSong(null) = $clearOk")
        clearPlaybackCache()
    }

    private fun clearPlaybackCache() {
        currentSong = null
        lastSignature = null
        lastView = null
        lastPlaying = false
        lastSentPlaying = null
        lastSentPosition = -1L
        songTitle = null
        songArtist = null
        lineCount = 0
        currentLine = null
        positionMs = 0L
        playing = false
    }

    private fun replayState() {
        val p = provider ?: return
        runCatching { p.player.setDisplayTranslation(true) }
        runCatching { p.player.setDisplayRoma(true) }
        val song = currentSong
        if (song == null) {
            val ok = runCatching { p.player.setPlaybackState(false) }.getOrDefault(false)
            log("[→ Lyricon] replay idle, setPlaybackState(false) = $ok")
            return
        }
        val now = SystemClock.elapsedRealtime()
        val view = lastView
        val pos = if (view != null && view.state == PlaybackState.PLAYING) {
            view.positionAt(now)
        } else {
            view?.position ?: positionMs
        }.coerceAtLeast(0L)
        val songOk = runCatching { p.player.setSong(song) }.getOrDefault(false)
        val posOk = runCatching { p.player.setPosition(pos) }.getOrDefault(false)
        val stateOk = runCatching { p.player.setPlaybackState(lastPlaying) }.getOrDefault(false)
        lastSentPosition = pos
        lastSentPlaying = lastPlaying
        positionMs = pos
        log("[→ Lyricon] replay song=\"${song.name}\" pos=$pos playing=$lastPlaying (song=$songOk pos=$posOk state=$stateOk)")
    }

    private fun tickPosition() {
        if (!isRunning) return
        val view = lastView ?: return
        val now = SystemClock.elapsedRealtime()
        val pos = if (view.state == PlaybackState.PLAYING) {
            view.positionAt(now)
        } else {
            view.position
        }.coerceAtLeast(0L)
        positionMs = pos
        sendPosition(pos, force = false)
    }

    private fun sendPosition(position: Long, force: Boolean) {
        if (!force && lastSentPosition >= 0L && abs(position - lastSentPosition) < POSITION_MIN_DELTA_MS) return
        if (!force && position == lastSentPosition) return
        val ok = runCatching { provider?.player?.setPosition(position) }.getOrDefault(false)
        lastSentPosition = position
        if (force) {
            Log.d(TAG, "setPosition($position) = $ok")
        }
    }

    private fun log(msg: String) {
        Log.d(TAG, msg)
        if (!loggingEnabled) return
        val timestamp = synchronized(logLock) {
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        }
        synchronized(logLock) {
            logLines.addLast("$timestamp $msg")
            while (logLines.size > MAX_LOG_LINES) logLines.removeFirst()
        }
    }
}
