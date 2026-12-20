package com.vulture.cam

data class CameraLensInfo(
    val cameraId: String,
    val label: String,
    val isFront: Boolean,
    val focalLength: Float,
    val zoomRatio: Float = 1.0f,
    val isDigitalZoom: Boolean = false
)
