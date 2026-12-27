package com.example.ui.components

import android.graphics.PixelFormat
import android.opengl.GLSurfaceView
import android.view.Surface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import com.example.R
import com.example.vr.VrPlayerUiState
import com.example.vr.VrVideoRenderer

@Composable
fun VrViewport(
    uiState: VrPlayerUiState,
    onLeftSurfaceReady: (surfaceL: Surface) -> Unit,
    onRightSurfaceReady: (surfaceR: Surface) -> Unit,
    onRegisterResetFrames: (((Boolean, Boolean) -> Unit) -> Unit),
    onTapEmpty: () -> Unit,
    onTapVideo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val lifecycleOwner = LocalLifecycleOwner.current
    val isInspection = LocalInspectionMode.current

    var glViewRef by remember { mutableStateOf<GLSurfaceView?>(null) }
    var isGlPaused by remember { mutableStateOf(false) }

    val renderer = remember(density) {
        VrVideoRenderer(
            displayDensity = density,
            onRequestRender = { glViewRef?.requestRender() },
            onLeftSurfaceReady = onLeftSurfaceReady,
            onRightSurfaceReady = onRightSurfaceReady,
        )
    }

    LaunchedEffect(renderer) {
        onRegisterResetFrames { clearL, clearR ->
            glViewRef?.queueEvent {
                renderer.resetFrameFlags(clearL, clearR)
            } ?: renderer.resetFrameFlags(clearL, clearR)
        }
    }

    LaunchedEffect(
        uiState.settings.zoom,
        uiState.settings.ipd,
        uiState.settings.vOffset,
        uiState.dualMode,
        uiState.eyesSwapped,
        uiState.leftVideo,
        uiState.rightVideo,
    ) {
        renderer.updateState(
            settings = uiState.settings,
            dualMode = uiState.dualMode,
            eyesSwapped = uiState.eyesSwapped,
            leftVideo = uiState.leftVideo,
            rightVideo = uiState.rightVideo,
        )
    }

    DisposableEffect(lifecycleOwner, glViewRef) {
        val view = glViewRef
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (view != null && isGlPaused) {
                        view.onResume()
                        isGlPaused = false
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    if (view != null && !isGlPaused) {
                        view.onPause()
                        isGlPaused = true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(renderer) {
        onDispose {
            val view = glViewRef
            if (view != null) {
                view.queueEvent { renderer.releaseSurfaces() }
            } else {
                renderer.releaseSurfaces()
            }
        }
    }

    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(Color.Black)
            .testTag("vr_viewport")
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    if (uiState.isLeftReady || (uiState.dualMode && uiState.rightVideo.isReady)) {
                        onTapVideo()
                    } else {
                        onTapEmpty()
                    }
                },
            ),
    ) {
        // Defer creating GLSurfaceView/EGL context until a video is actually loaded
        if (!isInspection && uiState.hasAnyVideoLoaded) {
            AndroidView(
                factory = { ctx ->
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(2)
                        setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                        holder.setFormat(PixelFormat.OPAQUE)
                        preserveEGLContextOnPause = true
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                        isGlPaused = false
                        glViewRef = this
                    }
                },
                update = { view ->
                    glViewRef = view
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Empty-state optical artwork before a video is loaded
        AnimatedVisibility(
            visible = !uiState.hasAnyVideoLoaded,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            val previewPainter = if (isInspection) {
                painterResource(R.drawable.img_vr_empty_1798365593473)
            } else {
                null
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                AsyncImage(
                    model = R.drawable.img_vr_empty_1798365593473,
                    contentDescription = stringResource(R.string.empty_art_desc),
                    placeholder = previewPainter,
                    error = previewPainter,
                    contentScale = ContentScale.Crop,
                    alpha = 0.65f,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.25f),
                                    Color.Black.copy(alpha = 0.55f),
                                ),
                            ),
                        ),
                )
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                    modifier = Modifier.padding(horizontal = 24.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.size(52.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.VideoFile,
                                contentDescription = stringResource(R.string.pick_video),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(26.dp),
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.empty_viewport_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(R.string.empty_viewport_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Per-eye overlays: radial lens vignette, loading indicator, subtle বাম/ডান badges
        Row(modifier = Modifier.fillMaxSize()) {
            EyeOverlayPanel(
                label = stringResource(R.string.eye_left),
                showVignette = uiState.settings.vignette,
                isLoading = if (uiState.dualMode && uiState.eyesSwapped) {
                    uiState.rightVideo.isLoading
                } else {
                    uiState.leftVideo.isLoading
                },
                showBadge = !uiState.isImmersiveLandscape,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )

            // Crisp optical septum divider line between lenses
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .fillMaxHeight()
                    .background(Color.White.copy(alpha = 0.14f)),
            )

            EyeOverlayPanel(
                label = stringResource(R.string.eye_right),
                showVignette = uiState.settings.vignette,
                isLoading = if (uiState.dualMode) {
                    if (uiState.eyesSwapped) uiState.leftVideo.isLoading else uiState.rightVideo.isLoading
                } else {
                    uiState.leftVideo.isLoading
                },
                showBadge = !uiState.isImmersiveLandscape,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun EyeOverlayPanel(
    label: String,
    showVignette: Boolean,
    isLoading: Boolean,
    showBadge: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        if (showVignette) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            0.38f to Color.Transparent,
                            0.96f to Color.Black,
                        ),
                    ),
            )
        }

        if (isLoading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier.size(30.dp),
                )
            }
        }

        if (showBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.58f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }
        }
    }
}
