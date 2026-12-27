package com.example.vr

import android.app.Application
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.view.Surface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

class VrPlayerViewModel(application: Application) : AndroidViewModel(application) {

    private val prefsRepository = VrPreferencesRepository(application)

    private val _uiState = MutableStateFlow(VrPlayerUiState())
    val uiState: StateFlow<VrPlayerUiState> = _uiState.asStateFlow()

    private var playerL: MediaPlayer? = null
    private var playerR: MediaPlayer? = null
    private var surfaceL: Surface? = null
    private var surfaceR: Surface? = null

    private var tickerJob: Job? = null
    private var lastSyncCheckMs = 0L
    private var noticeJob: Job? = null

    var onResetRendererFrames: ((clearLeft: Boolean, clearRight: Boolean) -> Unit)? = null

    init {
        viewModelScope.launch {
            val saved = prefsRepository.settingsFlow.first()
            _uiState.update { it.copy(settings = saved) }
        }
        startTickerLoop()
    }

    fun attachLeftSurface(left: Surface) {
        surfaceL = left
        runCatching { playerL?.setSurface(left) }
        val leftUri = _uiState.value.leftVideo.uri
        if (leftUri != null && playerL == null) {
            preparePlayer(leftUri, isRight = false, autoPlay = _uiState.value.isPlaying)
        }
    }

    fun attachRightSurface(right: Surface) {
        surfaceR = right
        runCatching { playerR?.setSurface(right) }
        val rightUri = _uiState.value.rightVideo.uri
        if (_uiState.value.dualMode && rightUri != null && playerR == null) {
            preparePlayer(rightUri, isRight = true, autoPlay = _uiState.value.isPlaying)
        }
    }

    fun onVideoPicked(uri: Uri, isRight: Boolean) {
        val context = getApplication<Application>()
        // Persist read permission if supported by the document provider
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }

        val displayName = resolveDisplayName(uri)
        _uiState.update { state ->
            if (isRight) {
                state.copy(
                    dualMode = true,
                    rightVideo = VideoSlotState(uri = uri, displayName = displayName, isLoading = true),
                    errorMessageRes = null,
                )
            } else {
                state.copy(
                    leftVideo = VideoSlotState(uri = uri, displayName = displayName, isLoading = true),
                    rightVideo = if (!state.dualMode) VideoSlotState() else state.rightVideo,
                    errorMessageRes = null,
                )
            }
        }

        if (!isRight && !_uiState.value.dualMode) {
            releaseRightPlayer()
            onResetRendererFrames?.invoke(true, true)
        } else {
            onResetRendererFrames?.invoke(!isRight, isRight)
        }

        preparePlayer(uri, isRight = isRight, autoPlay = true)
    }

    private fun preparePlayer(uri: Uri, isRight: Boolean, autoPlay: Boolean) {
        val context = getApplication<Application>()
        val targetSurface = if (isRight) surfaceR else surfaceL

        if (isRight) {
            releaseRightPlayer()
        } else {
            releaseLeftPlayer()
        }

        val mp = MediaPlayer()
        var orientedSize: Pair<Int, Int>? = null

        viewModelScope.launch {
            orientedSize = withContext(Dispatchers.IO) { readOrientedVideoSize(uri) }
            if (orientedSize != null) {
                val (w, h) = orientedSize!!
                _uiState.update { state ->
                    if (isRight && state.rightVideo.uri == uri) {
                        state.copy(rightVideo = state.rightVideo.copy(width = w, height = h))
                    } else if (!isRight && state.leftVideo.uri == uri) {
                        state.copy(leftVideo = state.leftVideo.copy(width = w, height = h))
                    } else {
                        state
                    }
                }
            }
        }

        try {
            mp.setDataSource(context, uri)
            if (targetSurface != null && targetSurface.isValid) {
                mp.setSurface(targetSurface)
            }
            mp.isLooping = _uiState.value.settings.loop
            if (isRight) {
                // Mute right-eye decoder in dual mode to prevent double-audio phase echo
                mp.setVolume(0f, 0f)
            }

            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0) {
                    _uiState.update { state ->
                        if (isRight) {
                            val current = state.rightVideo
                            if (current.width == 0 || current.height == 0) {
                                state.copy(rightVideo = current.copy(width = w, height = h))
                            } else {
                                state
                            }
                        } else {
                            val current = state.leftVideo
                            if (current.width == 0 || current.height == 0) {
                                state.copy(leftVideo = current.copy(width = w, height = h))
                            } else {
                                state
                            }
                        }
                    }
                }
            }

            mp.setOnPreparedListener { prepared ->
                val metaSize = orientedSize
                val finalW = metaSize?.first?.takeIf { it > 0 } ?: prepared.videoWidth
                val finalH = metaSize?.second?.takeIf { it > 0 } ?: prepared.videoHeight
                val dur = prepared.duration.coerceAtLeast(0).toLong()

                _uiState.update { state ->
                    if (isRight) {
                        state.copy(
                            rightVideo = state.rightVideo.copy(
                                isReady = true,
                                isLoading = false,
                                width = finalW,
                                height = finalH,
                            ),
                            errorMessageRes = null,
                        )
                    } else {
                        state.copy(
                            leftVideo = state.leftVideo.copy(
                                isReady = true,
                                isLoading = false,
                                width = finalW,
                                height = finalH,
                            ),
                            durationMs = dur,
                            positionMs = 0L,
                            errorMessageRes = null,
                        )
                    }
                }

                // Sync right eye immediately to left eye position when loaded
                if (isRight) {
                    val leftPos = safeCurrentPosition(playerL)
                    if (leftPos > 0) {
                        safeSeekTo(prepared, leftPos)
                    }
                }

                if (autoPlay) {
                    val shouldPlay = if (isRight) {
                        _uiState.value.isPlaying || _uiState.value.isLeftReady.not()
                    } else {
                        true
                    }
                    if (shouldPlay) {
                        runCatching { prepared.start() }
                        if (!isRight && _uiState.value.dualMode) {
                            runCatching {
                                if (_uiState.value.rightVideo.isReady) {
                                    playerR?.start()
                                }
                            }
                        }
                        if (!isRight) {
                            _uiState.update { it.copy(isPlaying = true) }
                        }
                    }
                } else {
                    // Render the first frame even if paused
                    safeSeekTo(prepared, 0)
                }
            }

            mp.setOnCompletionListener {
                if (!_uiState.value.settings.loop && !isRight) {
                    _uiState.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                    runCatching { playerR?.pause() }
                }
            }

            mp.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaPlayer error (isRight=$isRight): what=$what extra=$extra")
                _uiState.update { state ->
                    if (isRight) {
                        state.copy(
                            rightVideo = state.rightVideo.copy(isReady = false, isLoading = false),
                            errorMessageRes = R.string.error_dual_right_video,
                        )
                    } else {
                        state.copy(
                            leftVideo = state.leftVideo.copy(isReady = false, isLoading = false),
                            isPlaying = false,
                            errorMessageRes = R.string.error_open_video,
                        )
                    }
                }
                true
            }

            if (isRight) {
                playerR = mp
            } else {
                playerL = mp
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare MediaPlayer for $uri", e)
            runCatching { mp.release() }
            _uiState.update { state ->
                if (isRight) {
                    state.copy(
                        rightVideo = state.rightVideo.copy(isReady = false, isLoading = false),
                        errorMessageRes = R.string.error_dual_right_video,
                    )
                } else {
                    state.copy(
                        leftVideo = state.leftVideo.copy(isReady = false, isLoading = false),
                        isPlaying = false,
                        errorMessageRes = R.string.error_open_video,
                    )
                }
            }
        }
    }

    fun togglePlayPause() {
        val left = playerL ?: return
        if (!_uiState.value.isLeftReady) return

        val currentlyPlaying = runCatching { left.isPlaying }.getOrDefault(false)
        if (currentlyPlaying) {
            runCatching { left.pause() }
            runCatching { playerR?.pause() }
            _uiState.update { it.copy(isPlaying = false) }
        } else {
            runCatching { left.start() }
            if (_uiState.value.dualMode && _uiState.value.rightVideo.isReady) {
                val leftPos = safeCurrentPosition(left)
                playerR?.let { r ->
                    safeSeekTo(r, leftPos)
                    runCatching { r.start() }
                }
            }
            _uiState.update { it.copy(isPlaying = true) }
        }
    }

    fun seekTo(positionMs: Long) {
        val dur = _uiState.value.durationMs
        val clamped = if (dur > 0) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        playerL?.let { safeSeekTo(it, clamped.toInt()) }
        if (_uiState.value.dualMode) {
            playerR?.let { safeSeekTo(it, clamped.toInt()) }
        }
        _uiState.update { it.copy(positionMs = clamped) }
    }

    fun seekBy(deltaMs: Long) {
        seekTo(_uiState.value.positionMs + deltaMs)
    }

    fun setDualMode(enabled: Boolean) {
        _uiState.update {
            it.copy(
                dualMode = enabled,
                eyesSwapped = if (!enabled) false else it.eyesSwapped,
            )
        }
        if (enabled && _uiState.value.rightVideo.uri != null && playerR == null) {
            preparePlayer(_uiState.value.rightVideo.uri!!, isRight = true, autoPlay = _uiState.value.isPlaying)
        } else if (!enabled) {
            runCatching { playerR?.pause() }
        } else if (enabled && _uiState.value.isPlaying && _uiState.value.rightVideo.isReady) {
            val leftPos = safeCurrentPosition(playerL)
            playerR?.let { r ->
                safeSeekTo(r, leftPos)
                runCatching { r.start() }
            }
        }
    }

    fun setLoop(enabled: Boolean) {
        val updated = _uiState.value.settings.copy(loop = enabled)
        _uiState.update { it.copy(settings = updated) }
        runCatching { playerL?.isLooping = enabled }
        runCatching { playerR?.isLooping = enabled }
        persistSettings(updated)
    }

    fun setZoom(zoom: Float) {
        val clamped = zoom.coerceIn(VrSettings.MIN_ZOOM, VrSettings.MAX_ZOOM)
        val updated = _uiState.value.settings.copy(zoom = clamped)
        _uiState.update { it.copy(settings = updated) }
        persistSettings(updated)
    }

    fun setIpd(ipd: Float) {
        val clamped = ipd.coerceIn(VrSettings.MIN_IPD, VrSettings.MAX_IPD)
        val updated = _uiState.value.settings.copy(ipd = clamped)
        _uiState.update { it.copy(settings = updated) }
        persistSettings(updated)
    }

    fun setVOffset(vOffset: Float) {
        val clamped = vOffset.coerceIn(VrSettings.MIN_V_OFFSET, VrSettings.MAX_V_OFFSET)
        val updated = _uiState.value.settings.copy(vOffset = clamped)
        _uiState.update { it.copy(settings = updated) }
        persistSettings(updated)
    }

    fun setVignette(enabled: Boolean) {
        val updated = _uiState.value.settings.copy(vignette = enabled)
        _uiState.update { it.copy(settings = updated) }
        persistSettings(updated)
    }

    fun swapEyes() {
        val state = _uiState.value
        if (!state.dualMode || !state.leftVideo.isReady || !state.rightVideo.isReady) return
        _uiState.update { it.copy(eyesSwapped = !it.eyesSwapped) }
        showStatusNotice(R.string.swapped_notice)
    }

    fun resetSettings() {
        val reset = VrSettings(
            zoom = VrSettings.DEFAULT_ZOOM,
            ipd = VrSettings.DEFAULT_IPD,
            vOffset = VrSettings.DEFAULT_V_OFFSET,
            vignette = false,
            loop = _uiState.value.settings.loop,
        )
        _uiState.update { it.copy(settings = reset) }
        persistSettings(reset)
    }

    fun setImmersiveLandscape(enabled: Boolean) {
        _uiState.update { it.copy(isImmersiveLandscape = enabled) }
    }

    fun toggleImmersiveLandscape() {
        _uiState.update { it.copy(isImmersiveLandscape = !it.isImmersiveLandscape) }
    }

    fun toggleSettingsExpanded() {
        _uiState.update { it.copy(settingsExpanded = !it.settingsExpanded) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessageRes = null) }
    }

    fun pauseForLifecycle() {
        val left = playerL
        if (left != null && runCatching { left.isPlaying }.getOrDefault(false)) {
            runCatching { left.pause() }
            runCatching { playerR?.pause() }
            _uiState.update { it.copy(isPlaying = false) }
        }
    }

    private fun startTickerLoop() {
        tickerJob?.cancel()
        tickerJob = viewModelScope.launch {
            while (true) {
                delay(250L)
                val state = _uiState.value
                val left = playerL
                if (left != null && state.isLeftReady) {
                    val pos = safeCurrentPosition(left).toLong()
                    if (pos != state.positionMs) {
                        _uiState.update { it.copy(positionMs = pos) }
                    }

                    // Dual-eye sync correction every 1500ms if drift > 250ms
                    val now = System.currentTimeMillis()
                    if (state.dualMode && state.rightVideo.isReady && state.isPlaying &&
                        now - lastSyncCheckMs >= 1500L
                    ) {
                        lastSyncCheckMs = now
                        playerR?.let { right ->
                            val posR = safeCurrentPosition(right).toLong()
                            if (abs(pos - posR) > 250L) {
                                safeSeekTo(right, pos.toInt())
                            }
                        }
                    }
                }
            }
        }
    }

    private fun showStatusNotice(resId: Int) {
        noticeJob?.cancel()
        _uiState.update { it.copy(statusNoticeRes = resId) }
        noticeJob = viewModelScope.launch {
            delay(1800L)
            _uiState.update { it.copy(statusNoticeRes = null) }
        }
    }

    private fun persistSettings(settings: VrSettings) {
        viewModelScope.launch {
            prefsRepository.saveSettings(settings)
        }
    }

    private fun resolveDisplayName(uri: Uri): String {
        val resolver = getApplication<Application>().contentResolver
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        return cursor.getString(idx) ?: uri.lastPathSegment ?: "video"
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "video"
    }

    private fun readOrientedVideoSize(uri: Uri): Pair<Int, Int>? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(getApplication<Application>(), uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (w > 0 && h > 0) {
                if (rot == 90 || rot == 270) h to w else w to h
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun safeCurrentPosition(player: MediaPlayer?): Int {
        return try {
            player?.currentPosition?.coerceAtLeast(0) ?: 0
        } catch (_: Exception) {
            0
        }
    }

    private fun safeSeekTo(player: MediaPlayer, positionMs: Int) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                player.seekTo(positionMs.toLong(), MediaPlayer.SEEK_CLOSEST)
            } else {
                player.seekTo(positionMs)
            }
        }
    }

    private fun releaseLeftPlayer() {
        playerL?.let { mp ->
            runCatching { mp.setSurface(null) }
            runCatching { mp.release() }
        }
        playerL = null
    }

    private fun releaseRightPlayer() {
        playerR?.let { mp ->
            runCatching { mp.setSurface(null) }
            runCatching { mp.release() }
        }
        playerR = null
    }

    override fun onCleared() {
        tickerJob?.cancel()
        noticeJob?.cancel()
        releaseLeftPlayer()
        releaseRightPlayer()
        super.onCleared()
    }

    companion object {
        private const val TAG = "VrPlayerViewModel"
    }
}
