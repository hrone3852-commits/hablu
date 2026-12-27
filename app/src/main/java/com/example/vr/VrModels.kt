package com.example.vr

import android.net.Uri

data class VrSettings(
    val zoom: Float = DEFAULT_ZOOM,
    val ipd: Float = DEFAULT_IPD,
    val vOffset: Float = DEFAULT_V_OFFSET,
    val vignette: Boolean = false,
    val loop: Boolean = true,
) {
    companion object {
        const val DEFAULT_ZOOM = 1.0f
        const val MIN_ZOOM = 0.01f
        const val MAX_ZOOM = 4.0f

        const val DEFAULT_IPD = 0f
        const val MIN_IPD = -200f
        const val MAX_IPD = 200f

        const val DEFAULT_V_OFFSET = 0f
        const val MIN_V_OFFSET = -200f
        const val MAX_V_OFFSET = 200f
    }
}

data class VideoSlotState(
    val uri: Uri? = null,
    val displayName: String? = null,
    val isReady: Boolean = false,
    val isLoading: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
)

data class VrPlayerUiState(
    val leftVideo: VideoSlotState = VideoSlotState(),
    val rightVideo: VideoSlotState = VideoSlotState(),
    val dualMode: Boolean = false,
    val eyesSwapped: Boolean = false,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isImmersiveLandscape: Boolean = false,
    val settingsExpanded: Boolean = true,
    val settings: VrSettings = VrSettings(),
    val errorMessageRes: Int? = null,
    val statusNoticeRes: Int? = null,
) {
    val isLeftReady: Boolean
        get() = leftVideo.isReady

    val isRightVisible: Boolean
        get() = if (dualMode) rightVideo.isReady else leftVideo.isReady

    val hasAnyVideoLoaded: Boolean
        get() = leftVideo.uri != null || (dualMode && rightVideo.uri != null)

    val displayedLeftLabel: String?
        get() = if (dualMode && eyesSwapped) rightVideo.displayName else leftVideo.displayName

    val displayedRightLabel: String?
        get() = if (dualMode) {
            if (eyesSwapped) leftVideo.displayName else rightVideo.displayName
        } else {
            leftVideo.displayName
        }
}
