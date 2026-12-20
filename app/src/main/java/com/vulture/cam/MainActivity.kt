package com.vulture.cam

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.TonemapCurve
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Image
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.util.SparseIntArray
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.vulture.cam.databinding.ActivityMainBinding
import com.vulture.cam.databinding.DialogSettingsBinding
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

    private lateinit var cameraManager: CameraManager
    private lateinit var audioManager: AudioManager
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null
    private var imageReader: ImageReader? = null
    private var mediaRecorder: MediaRecorder? = null
    private var videoPfd: ParcelFileDescriptor? = null
    private var currentVideoUri: Uri? = null
    private var lastSavedUri: Uri? = null

    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private val backLenses = mutableListOf<CameraLensInfo>()
    private var frontLens: CameraLensInfo? = null
    private var currentLens: CameraLensInfo? = null
    private var isFrontActive = false

    private var previewSize: Size = Size(1920, 1080)
    private var videoSize: Size = Size(1920, 1080)
    private var photoSize: Size = Size(4000, 3000)

    private var isVideoMode = false
    private var isVlogMode = false
    private var isRecording = false
    @Volatile
    private var isStartingRecording = false
    private var targetFps = 30
    private var isAeLocked = false

    // Per-lens verified hardware capability flags (prevents crashes on MediaTek/MIUI)
    private var supportedFpsRanges: Array<Range<Int>> = emptyArray()
    private var supportsCustomTonemap = false
    private var supportsMinimalNr = false
    private var supportsHqNr = false
    private var supportsEdgeOff = false
    private var supportsEis = false
    private var supportsHqAberration = false
    private var supportsManualSensor = false
    private var isoRange: Range<Int>? = null
    private var exposureTimeRange: Range<Long>? = null

    private var recordStartTime = 0L
    private val timerHandler = Handler(mainLooper)

    private enum class FlashMode { OFF, AUTO, ON }
    private var flashMode = FlashMode.OFF

    private enum class ColorLook(val label: String) {
        CINE("CINE"),
        NATURAL("NATURAL"),
        WARM("WARM")
    }
    private var colorLook = ColorLook.CINE

    private var showGrid = false
    private var currentEvIndex = 0
    private var evRange: Range<Int> = Range(0, 0)
    private var evStep: Float = 0.33f
    private var activeArraySize: Rect? = null
    private var sensorOrientation = 90
    private var maxAfRegions = 0
    private var maxAeRegions = 0
    @Volatile
    private var isClosing = false

    // User tuning preferences
    private var prefSkinGlow = false
    private var prefCineTone = true
    private var prefHevc = true
    private var prefMinimalNr = true
    private var prefSoftEdge = true
    private var prefEis = true
    private var prefHighBitrate = true
    private var prefCamcorderMic = true
    private var prefRawAudio = false
    private var prefHaptics = true
    // 0 = Auto (External Mic First), 1 = Phone Mic Only, 2 = External Mic Only
    private var prefMicMode = 0
    private var manualIso: Int = 0 // 0 = Auto
    private var manualShutterDenom: Int = 0 // 0 = Auto, else 50/60/120/250/500

    // Subtle lifted-midtone warm glow curves (brightens skin & softens minor marks naturally)
    private val glowCurveRed = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.22f,
        0.50f, 0.57f,
        0.82f, 0.88f,
        1.0f, 1.0f
    )
    private val glowCurveGreen = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.21f,
        0.50f, 0.555f,
        0.82f, 0.865f,
        1.0f, 0.995f
    )
    private val glowCurveBlue = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.195f,
        0.50f, 0.53f,
        0.82f, 0.835f,
        1.0f, 0.97f
    )

    // Subtle filmic S-curve for iPhone-like shadow depth & protected highlights
    private val cineCurveRed = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.145f,
        0.50f, 0.51f,
        0.82f, 0.855f,
        1.0f, 1.0f
    )
    private val cineCurveGreen = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.145f,
        0.50f, 0.51f,
        0.82f, 0.855f,
        1.0f, 1.0f
    )
    private val cineCurveBlue = floatArrayOf(
        0.0f, 0.0f,
        0.18f, 0.15f,
        0.50f, 0.505f,
        0.82f, 0.84f,
        1.0f, 0.985f
    )

    private val orientations = SparseIntArray().apply {
        append(Surface.ROTATION_0, 90)
        append(Surface.ROTATION_90, 0)
        append(Surface.ROTATION_180, 270)
        append(Surface.ROTATION_270, 180)
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        val camOk = perms[Manifest.permission.CAMERA] == true ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camOk) {
            binding.permissionOverlay.visibility = View.GONE
            discoverLenses()
            startBackgroundThread()
            if (binding.textureView.isAvailable) {
                openSelectedCamera(binding.textureView.width, binding.textureView.height)
            }
        } else {
            binding.permissionOverlay.visibility = View.VISIBLE
        }
    }

    private val surfaceListener = object : TextureView.SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
            if (hasCameraPermission()) {
                openSelectedCamera(width, height)
            }
        }
        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
            configureTransform(width, height)
        }
        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
    }

    private val timerRunnable = object : Runnable {
        override fun run() {
            if (!isRecording) return
            val elapsed = (SystemClock.elapsedRealtime() - recordStartTime) / 1000
            val mins = elapsed / 60
            val secs = elapsed % 60
            binding.tvRecordTimer.text = String.format(Locale.US, "%02d:%02d", mins, secs)
            try {
                val amp = mediaRecorder?.maxAmplitude ?: 0
                val level = ((amp / 32767f) * 100f).toInt().coerceIn(0, 100)
                binding.audioLevelBar.progress = level
                val barColor = when {
                    level >= 88 -> 0xFFFF3B30.toInt() // clipping warning red
                    level >= 68 -> 0xFFFFD60A.toInt() // loud yellow
                    else -> 0xFF34C759.toInt()        // clean green
                }
                binding.audioLevelBar.progressTintList = android.content.res.ColorStateList.valueOf(barColor)
            } catch (_: Exception) {
            }
            timerHandler.postDelayed(this, 180)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        loadPreferences()
        setupUi()

        registerAudioDeviceCallback()
        updateExternalMicBadge()
        if (hasCameraPermission()) {
            discoverLenses()
        } else {
            requestNeededPermissions()
        }
    }

    override fun onResume() {
        super.onResume()
        startBackgroundThread()
        if (hasCameraPermission()) {
            binding.permissionOverlay.visibility = View.GONE
            if (binding.textureView.isAvailable) {
                openSelectedCamera(binding.textureView.width, binding.textureView.height)
            } else {
                binding.textureView.surfaceTextureListener = surfaceListener
            }
        }
    }

    override fun onPause() {
        if (isRecording) {
            stopVideoRecording(restartPreview = false)
        }
        closeCamera()
        stopBackgroundThread()
        super.onPause()
    }

    private fun loadPreferences() {
        val sp = getSharedPreferences("vulture_cam_prefs", Context.MODE_PRIVATE)
        prefSkinGlow = sp.getBoolean("skin_glow", false)
        prefCineTone = sp.getBoolean("cine_tone", true)
        prefHevc = sp.getBoolean("hevc", true)
        prefMinimalNr = sp.getBoolean("minimal_nr", true)
        prefSoftEdge = sp.getBoolean("soft_edge", true)
        prefEis = sp.getBoolean("eis", true)
        prefHighBitrate = sp.getBoolean("high_bitrate", true)
        prefCamcorderMic = sp.getBoolean("camcorder_mic", true)
        prefRawAudio = sp.getBoolean("raw_audio", false)
        prefHaptics = sp.getBoolean("haptics", true)
        prefMicMode = sp.getInt("mic_mode", 0)
    }

    private fun savePreferences() {
        getSharedPreferences("vulture_cam_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("skin_glow", prefSkinGlow)
            .putBoolean("cine_tone", prefCineTone)
            .putBoolean("hevc", prefHevc)
            .putBoolean("minimal_nr", prefMinimalNr)
            .putBoolean("soft_edge", prefSoftEdge)
            .putBoolean("eis", prefEis)
            .putBoolean("high_bitrate", prefHighBitrate)
            .putBoolean("camcorder_mic", prefCamcorderMic)
            .putBoolean("raw_audio", prefRawAudio)
            .putBoolean("haptics", prefHaptics)
            .putInt("mic_mode", prefMicMode)
            .apply()
    }

    private fun hasCameraPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun hasAudioPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun requestNeededPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUi() {
        binding.btnGrantPermission.setOnClickListener { requestNeededPermissions() }

        binding.btnFlash.setOnClickListener {
            flashMode = when (flashMode) {
                FlashMode.OFF -> FlashMode.AUTO
                FlashMode.AUTO -> FlashMode.ON
                FlashMode.ON -> FlashMode.OFF
            }
            updateFlashIcon()
            applyPreviewSettings()
        }

        binding.btnFps.setOnClickListener {
            if (isRecording) return@setOnClickListener
            targetFps = if (targetFps == 30) 24 else 30
            binding.btnFps.text = "$targetFps FPS"
            if (isVlogMode) binding.tvVlogBadge.text = "VLOG PRO • ${targetFps}FPS"
            binding.btnFps.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (targetFps == 24) R.color.accent_gold else R.color.text_primary
                )
            )
            applyPreviewSettings()
        }

        binding.btnLook.setOnClickListener {
            colorLook = when (colorLook) {
                ColorLook.CINE -> ColorLook.NATURAL
                ColorLook.NATURAL -> ColorLook.WARM
                ColorLook.WARM -> ColorLook.CINE
            }
            binding.btnLook.text = colorLook.label
            applyPreviewSettings()
        }

        binding.btnVlogGlow.setOnClickListener {
            vibrateClick()
            setSkinGlow(!prefSkinGlow)
        }

        binding.btnAeLock.setOnClickListener {
            isAeLocked = !isAeLocked
            updateAeLockUi()
            applyPreviewSettings()
        }

        binding.btnGrid.setOnClickListener {
            showGrid = !showGrid
            binding.gridOverlay.visibility = if (showGrid) View.VISIBLE else View.GONE
            binding.btnGrid.alpha = if (showGrid) 1.0f else 0.55f
        }

        binding.btnSettings.setOnClickListener { showSettingsSheet() }

        binding.tabPhoto.setOnClickListener {
            if (!isRecording && (isVideoMode || isVlogMode)) {
                isVideoMode = false
                isVlogMode = false
                isAeLocked = false
                updateAeLockUi()
                updateModeUi()
                reopenCamera()
            }
        }

        binding.tabVideo.setOnClickListener {
            if (!isRecording && (!isVideoMode || isVlogMode)) {
                isVideoMode = true
                isVlogMode = false
                updateModeUi()
                reopenCamera()
            }
        }

        binding.tabVlog.setOnClickListener {
            if (!isRecording && !isVlogMode) {
                isVideoMode = true
                isVlogMode = true
                targetFps = 30
                colorLook = ColorLook.CINE
                prefCineTone = true
                prefEis = true
                prefHighBitrate = true
                prefCamcorderMic = true
                binding.btnLook.text = colorLook.label
                // Auto-pick widest rear lens (0.6x) when on rear camera for true vlogging FOV
                if (!isFrontActive) {
                    currentLens = backLenses.firstOrNull { it.label == "0.6x" }
                        ?: backLenses.firstOrNull { it.label == "1x" }
                        ?: backLenses.firstOrNull()
                    renderLensButtons()
                }
                updateModeUi()
                reopenCamera()
            }
        }

        binding.btnShutter.setOnClickListener {
            if (isVideoMode) {
                if (isRecording) stopVideoRecording(restartPreview = true) else if (!isStartingRecording) startVideoRecording()
            } else {
                takePhoto()
            }
        }

        binding.btnFlip.setOnClickListener {
            if (isRecording) return@setOnClickListener
            isFrontActive = !isFrontActive
            isAeLocked = false
            updateAeLockUi()
            currentLens = if (isFrontActive) frontLens
            else backLenses.firstOrNull { !it.isDigitalZoom } ?: backLenses.firstOrNull()
            renderLensButtons()
            reopenCamera()
        }

        binding.ivThumbnail.setOnClickListener {
            lastSavedUri?.let { uri ->
                val mime = contentResolver.getType(uri) ?: if (uri.toString().contains("video")) "video/*" else "image/*"
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                try {
                    startActivity(intent)
                } catch (_: Exception) {
                    Toast.makeText(this, "Gallery app not found", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.textureView.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                triggerTapToFocus(event.x, event.y, v.width, v.height)
            }
            true
        }

        binding.evSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val evIndex = evRange.lower + progress
                currentEvIndex = evIndex
                val evValue = evIndex * evStep
                binding.tvEvValue.text = String.format(Locale.US, "%+.1f", evValue)
                applyPreviewSettings()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        updateModeUi()
    }


    private fun updateGlowButtonUi() {
        binding.btnVlogGlow.visibility = if (isVlogMode) View.VISIBLE else View.GONE
        binding.btnVlogGlow.setBackgroundResource(
            if (prefSkinGlow) R.drawable.bg_pill_active else R.drawable.bg_pill
        )
        binding.btnVlogGlow.setTextColor(
            ContextCompat.getColor(
                this,
                if (prefSkinGlow) R.color.accent_gold else R.color.text_secondary
            )
        )
        binding.btnVlogGlow.text = if (prefSkinGlow) "GLOW ON" else "GLOW"
    }

    private fun setSkinGlow(enabled: Boolean) {
        prefSkinGlow = enabled
        if (evStep > 0f) {
            val glowEv = if (enabled) (0.33f / evStep).roundToInt()
            else if (colorLook == ColorLook.CINE) (-0.33f / evStep).roundToInt()
            else 0
            currentEvIndex = glowEv.coerceIn(evRange.lower, evRange.upper)
            binding.evSeekBar.progress = currentEvIndex - evRange.lower
            binding.tvEvValue.text = String.format(Locale.US, "%+.1f", currentEvIndex * evStep)
        }
        savePreferences()
        updateGlowButtonUi()
        applyPreviewSettings()
    }

    private fun updateAeLockUi() {
        binding.btnAeLock.setTextColor(
            ContextCompat.getColor(
                this,
                if (isAeLocked) R.color.accent_gold else R.color.text_secondary
            )
        )
        binding.tvAeLockBadge.visibility = if (isAeLocked) View.VISIBLE else View.GONE
    }

    private fun updateFlashIcon() {
        val iconRes = when (flashMode) {
            FlashMode.OFF -> R.drawable.ic_flash_off
            FlashMode.AUTO -> R.drawable.ic_flash_auto
            FlashMode.ON -> R.drawable.ic_flash_on
        }
        binding.btnFlash.setImageResource(iconRes)
    }

    private fun updateModeUi() {
        val activeColor = ContextCompat.getColor(this, R.color.accent_gold)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)
        when {
            isVlogMode -> {
                binding.tabPhoto.setTextColor(inactiveColor)
                binding.tabVideo.setTextColor(inactiveColor)
                binding.tabVlog.setTextColor(activeColor)
                binding.btnFps.visibility = View.VISIBLE
                binding.btnFps.text = "$targetFps FPS"
                binding.tvVlogBadge.visibility = View.VISIBLE
                updateExternalMicBadge()
                binding.tvVlogBadge.text = "VLOG PRO • ${targetFps}FPS"
                binding.shutterInner.setBackgroundResource(
                    if (isRecording) R.drawable.bg_shutter_video_rec else R.drawable.bg_shutter_video_idle
                )
            }
            isVideoMode -> {
                binding.tabPhoto.setTextColor(inactiveColor)
                binding.tabVideo.setTextColor(activeColor)
                binding.tabVlog.setTextColor(inactiveColor)
                binding.btnFps.visibility = View.VISIBLE
                binding.btnFps.text = "$targetFps FPS"
                binding.tvVlogBadge.visibility = View.GONE
                updateExternalMicBadge()
                binding.shutterInner.setBackgroundResource(
                    if (isRecording) R.drawable.bg_shutter_video_rec else R.drawable.bg_shutter_video_idle
                )
            }
            else -> {
                binding.tabPhoto.setTextColor(activeColor)
                binding.tabVideo.setTextColor(inactiveColor)
                binding.tabVlog.setTextColor(inactiveColor)
                binding.btnFps.visibility = View.GONE
                binding.tvVlogBadge.visibility = View.GONE
                binding.tvExtMicBadge.visibility = View.GONE
                binding.shutterInner.setBackgroundResource(R.drawable.bg_shutter_photo)
            }
        }
        updateGlowButtonUi()
    }

    private fun discoverLenses() {
        backLenses.clear()
        val foundBack = mutableListOf<CameraLensInfo>()
        val candidateIds = linkedSetOf<String>()
        try {
            // 1. Standard camera IDs exposed by Camera2 API
            for (id in cameraManager.cameraIdList) {
                candidateIds.add(id)
                // 2. Physical sub-camera IDs inside logical multi-cameras (Android 9+)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    try {
                        val phys = cameraManager.getCameraCharacteristics(id).physicalCameraIds
                        for (pid in phys) candidateIds.add(pid)
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (_: Exception) {
        }
        // 3. Direct probe for hidden Xiaomi/MIUI auxiliary IDs (2..5)
        for (probeId in listOf("2", "3", "4", "5")) {
            candidateIds.add(probeId)
        }

        val seenBackIds = mutableSetOf<String>()
        for (id in candidateIds) {
            try {
                val chars = cameraManager.getCameraCharacteristics(id)
                val facing = chars.get(CameraCharacteristics.LENS_FACING) ?: continue
                val focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                val focal = focals?.firstOrNull() ?: 4.0f

                if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    if (frontLens == null) {
                        frontLens = CameraLensInfo(id, "1x", true, focal)
                    }
                } else if (facing == CameraCharacteristics.LENS_FACING_BACK && id !in seenBackIds) {
                    seenBackIds.add(id)
                    foundBack.add(CameraLensInfo(id, "", false, focal))
                }
            } catch (_: Exception) {
                // Hidden or unavailable ID — skip silently without crashing
            }
        }

        if (foundBack.isNotEmpty()) {
            val sorted = foundBack.sortedBy { it.focalLength }
            val primary = sorted.firstOrNull { it.focalLength >= 3.5f } ?: sorted.first()
            val addedIds = mutableSetOf<String>()

            sorted.firstOrNull { it.cameraId != primary.cameraId && it.focalLength < primary.focalLength * 0.78f }?.let { uw ->
                backLenses.add(uw.copy(label = "0.6x"))
                addedIds.add(uw.cameraId)
            }

            backLenses.add(primary.copy(label = "1x"))
            addedIds.add(primary.cameraId)

            backLenses.add(primary.copy(label = "2x", zoomRatio = 2.0f, isDigitalZoom = true))

            sorted.firstOrNull { it.cameraId !in addedIds && it.focalLength <= 2.6f }?.let { macro ->
                backLenses.add(macro.copy(label = "M"))
            }
        }

        if (currentLens == null) {
            currentLens = backLenses.firstOrNull { it.label == "1x" } ?: backLenses.firstOrNull() ?: frontLens
        }
        renderLensButtons()
    }

    private fun renderLensButtons() {
        val bar = binding.lensBar
        bar.removeAllViews()
        if (isFrontActive || backLenses.size <= 1) {
            bar.visibility = View.GONE
            return
        }
        bar.visibility = View.VISIBLE

        val sizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 32f, resources.displayMetrics
        ).toInt()
        val marginPx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, 3f, resources.displayMetrics
        ).toInt()

        for (lens in backLenses) {
            val selected = currentLens?.cameraId == lens.cameraId && currentLens?.label == lens.label
            val tv = TextView(this).apply {
                text = lens.label
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (selected) R.color.accent_gold else R.color.text_primary
                    )
                )
                if (selected) setBackgroundResource(R.drawable.bg_lens_selected)
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    marginStart = marginPx
                    marginEnd = marginPx
                }
                setOnClickListener {
                    if (isRecording) return@setOnClickListener
                    val sameHardwareCamera = currentLens?.cameraId == lens.cameraId
                    currentLens = lens
                    renderLensButtons()
                    if (sameHardwareCamera) {
                        applyPreviewSettings()
                    } else {
                        reopenCamera()
                    }
                }
            }
            bar.addView(tv)
        }
    }

    private fun reopenCamera() {
        closeCamera()
        if (binding.textureView.isAvailable) {
            openSelectedCamera(binding.textureView.width, binding.textureView.height)
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSelectedCamera(viewWidth: Int, viewHeight: Int) {
        val lens = currentLens ?: return
        if (!hasCameraPermission()) return
        isClosing = false

        try {
            val chars = cameraManager.getCameraCharacteristics(lens.cameraId)
            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            activeArraySize = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
            maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
            supportedFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()

            // Verify actual hardware support for every advanced Camera2 mode
            val toneModes = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: IntArray(0)
            supportsCustomTonemap = toneModes.contains(CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)

            val nrModes = chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES) ?: IntArray(0)
            supportsMinimalNr = nrModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
            supportsHqNr = nrModes.contains(CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY)

            val edgeModes = chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES) ?: IntArray(0)
            supportsEdgeOff = edgeModes.contains(CaptureRequest.EDGE_MODE_OFF)

            val eisModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES) ?: IntArray(0)
            supportsEis = eisModes.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON)

            val abModes = chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES) ?: IntArray(0)
            supportsHqAberration = abModes.contains(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
            val caps = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
            supportsManualSensor = caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)
            if (!supportsManualSensor) {
                manualIso = 0
                manualShutterDenom = 0
            }
            isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            exposureTimeRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)

            evRange = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE) ?: Range(0, 0)
            val stepRational = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
            evStep = stepRational?.toFloat() ?: 0.33f
            val totalSteps = (evRange.upper - evRange.lower).coerceAtLeast(1)
            binding.evSeekBar.max = totalSteps

            val defaultEvOffset = when {
                prefSkinGlow && evStep > 0f -> (0.33f / evStep).roundToInt()
                colorLook == ColorLook.CINE && evStep > 0f -> (-0.33f / evStep).roundToInt()
                else -> 0
            }
            currentEvIndex = defaultEvOffset.coerceIn(evRange.lower, evRange.upper)
            binding.evSeekBar.progress = currentEvIndex - evRange.lower
            binding.tvEvValue.text = String.format(Locale.US, "%+.1f", currentEvIndex * evStep)

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            if (map != null) {
                val jpegSizes = map.getOutputSizes(ImageFormat.JPEG) ?: emptyArray()
                photoSize = chooseBestSize(jpegSizes, 4096, 3072, 4f / 3f)

                val recSizes = map.getOutputSizes(MediaRecorder::class.java) ?: emptyArray()
                videoSize = chooseBestSize(recSizes, 1920, 1080, 16f / 9f)

                val previewSizes = map.getOutputSizes(SurfaceTexture::class.java) ?: emptyArray()
                val targetRatio = if (isVideoMode) 16f / 9f else 4f / 3f
                previewSize = chooseBestSize(previewSizes, 1920, 1080, targetRatio)
            }

            imageReader?.close()
            imageReader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2).apply {
                setOnImageAvailableListener({ reader ->
                    val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
                    saveJpegImage(image)
                }, backgroundHandler)
            }

            configureTransform(viewWidth, viewHeight)

            cameraManager.openCamera(lens.cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (isClosing) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    startPreviewSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    cameraDevice = null
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    cameraDevice = null
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Lens unavailable on this device ($error)", Toast.LENGTH_SHORT).show()
                        if (lens.label != "1x") {
                            currentLens = backLenses.firstOrNull { it.label == "1x" }
                            renderLensButtons()
                            reopenCamera()
                        }
                    }
                }
            }, backgroundHandler)

        } catch (e: Exception) {
            Toast.makeText(this, "Camera open error: ${e.localizedMessage}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pickLockedFpsRange(desiredFps: Int): Range<Int>? {
        if (supportedFpsRanges.isEmpty()) return null
        supportedFpsRanges.firstOrNull { it.lower == desiredFps && it.upper == desiredFps }?.let { return it }
        return supportedFpsRanges
            .filter { it.upper == desiredFps }
            .maxByOrNull { it.lower }
            ?: supportedFpsRanges.minByOrNull { abs(it.upper - desiredFps) }
    }

    private fun chooseBestSize(sizes: Array<Size>, maxW: Int, maxH: Int, targetRatio: Float): Size {
        if (sizes.isEmpty()) return Size(1920, 1080)
        val filtered = sizes.filter { it.width <= maxW && it.height <= maxH }
        val pool = if (filtered.isNotEmpty()) filtered else sizes.toList()
        return pool.minByOrNull { s ->
            val ratio = s.width.toFloat() / s.height.toFloat()
            val ratioDiff = abs(ratio - targetRatio)
            val areaScore = -(s.width.toLong() * s.height.toLong()) / 10_000_000f
            ratioDiff * 10f + areaScore
        } ?: pool.first()
    }

    /**
     * Exact aspect-ratio preserving center-crop transform (prevents squished/stretched preview on 20:9 displays).
     */
    private fun configureTransform(viewWidth: Int, viewHeight: Int) {
        if (viewWidth == 0 || viewHeight == 0) return
        val bufW = previewSize.height.toFloat()
        val bufH = previewSize.width.toFloat()

        val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
        val bufAspect = bufW / bufH

        val scaleX: Float
        val scaleY: Float
        if (bufAspect > viewAspect) {
            scaleX = bufAspect / viewAspect
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewAspect / bufAspect
        }

        val matrix = Matrix()
        matrix.setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
        runOnUiThread {
            binding.textureView.setTransform(matrix)
        }
    }

    private fun startPreviewSession() {
        val camera = cameraDevice ?: return
        val texture = binding.textureView.surfaceTexture ?: return
        texture.setDefaultBufferSize(previewSize.width, previewSize.height)
        val previewSurface = Surface(texture)

        try {
            val template = if (isVideoMode) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW
            val builder = camera.createCaptureRequest(template).apply {
                addTarget(previewSurface)
            }
            previewRequestBuilder = builder

            val outputs = mutableListOf(previewSurface)
            if (!isVideoMode) {
                imageReader?.surface?.let { outputs.add(it) }
            }

            camera.createCaptureSession(outputs, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null || isClosing) return
                    captureSession = session
                    applyPreviewSettings()
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Preview config failed", Toast.LENGTH_SHORT).show()
                    }
                }
            }, backgroundHandler)
        } catch (_: Exception) {
        }
    }

    private fun applyRequestTuning(builder: CaptureRequest.Builder) {
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(
            CaptureRequest.CONTROL_AF_MODE,
            if (isVideoMode) CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
            else CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        )

        if (isVideoMode) {
            pickLockedFpsRange(targetFps)?.let { fpsRange ->
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
            }
        }

        builder.set(CaptureRequest.CONTROL_AE_LOCK, isAeLocked)

        if (evRange.lower != evRange.upper) {
            builder.set(
                CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION,
                currentEvIndex.coerceIn(evRange.lower, evRange.upper)
            )
        }

        // Pro Manual ISO / Shutter (only engages when user sets a manual value and lens supports MANUAL_SENSOR)
        val useManualExposure = supportsManualSensor && (manualIso > 0 || manualShutterDenom > 0) && flashMode == FlashMode.OFF
        if (useManualExposure) {
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            if (manualIso > 0 && isoRange != null) {
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, manualIso.coerceIn(isoRange!!.lower, isoRange!!.upper))
            } else if (isoRange != null) {
                builder.set(CaptureRequest.SENSOR_SENSITIVITY, 400.coerceIn(isoRange!!.lower, isoRange!!.upper))
            }
            if (manualShutterDenom > 0 && exposureTimeRange != null) {
                val expNs = (1_000_000_000L / manualShutterDenom.toLong())
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs.coerceIn(exposureTimeRange!!.lower, exposureTimeRange!!.upper))
            } else if (exposureTimeRange != null) {
                val defaultNs = 1_000_000_000L / targetFps.toLong() / 2L
                builder.set(CaptureRequest.SENSOR_EXPOSURE_TIME, defaultNs.coerceIn(exposureTimeRange!!.lower, exposureTimeRange!!.upper))
            }
            builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
        } else when (flashMode) {
            FlashMode.OFF -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF)
            }
            FlashMode.AUTO -> {
                builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH)
            }
            FlashMode.ON -> {
                if (isVideoMode) {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                    builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH)
                } else {
                    builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH)
                }
            }
        }

        if (supportsHqAberration) {
            builder.set(
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY
            )
        }

        when (colorLook) {
            ColorLook.CINE -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_DAYLIGHT)
                builder.set(CaptureRequest.CONTROL_EFFECT_MODE, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
            }
            ColorLook.NATURAL -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_EFFECT_MODE, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
            }
            ColorLook.WARM -> {
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CaptureRequest.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT)
                builder.set(CaptureRequest.CONTROL_EFFECT_MODE, CaptureRequest.CONTROL_EFFECT_MODE_OFF)
            }
        }

        if (prefSkinGlow && supportsCustomTonemap) {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(
                CaptureRequest.TONEMAP_CURVE,
                TonemapCurve(glowCurveRed, glowCurveGreen, glowCurveBlue)
            )
        } else if (prefCineTone && supportsCustomTonemap && colorLook != ColorLook.NATURAL) {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
            builder.set(
                CaptureRequest.TONEMAP_CURVE,
                TonemapCurve(cineCurveRed, cineCurveGreen, cineCurveBlue)
            )
        } else {
            builder.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_FAST)
        }

        if (prefSkinGlow) {
            // Soft, clean noise reduction helps subtly smooth minor skin marks without plastic blur
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                if (supportsHqNr) CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY
                else CaptureRequest.NOISE_REDUCTION_MODE_FAST
            )
        } else if (prefMinimalNr && supportsMinimalNr) {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL)
        } else {
            builder.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_FAST)
        }

        if ((prefSoftEdge || prefSkinGlow) && supportsEdgeOff) {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_OFF)
        } else {
            builder.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST)
        }

        if (isVideoMode && prefEis && supportsEis) {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            )
        } else {
            builder.set(
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            )
        }

        val zoom = currentLens?.zoomRatio ?: 1.0f
        activeArraySize?.let { rect ->
            if (zoom > 1.01f) {
                val cropW = (rect.width() / zoom).toInt()
                val cropH = (rect.height() / zoom).toInt()
                val left = (rect.width() - cropW) / 2
                val top = (rect.height() - cropH) / 2
                builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropW, top + cropH))
            } else {
                builder.set(CaptureRequest.SCALER_CROP_REGION, rect)
            }
        }
    }

    private fun applyPreviewSettings() {
        if (isClosing) return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return
        try {
            applyRequestTuning(builder)
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {
        }
    }

    private fun triggerTapToFocus(x: Float, y: Float, viewW: Int, viewH: Int) {
        if (viewW == 0 || viewH == 0) return
        val ring = binding.focusRing
        ring.x = (x - ring.width / 2f).coerceIn(0f, (viewW - ring.width).toFloat())
        ring.y = (y - ring.height / 2f).coerceIn(0f, (viewH - ring.height).toFloat())
        ring.visibility = View.VISIBLE
        ring.alpha = 1f
        ring.scaleX = 1.25f
        ring.scaleY = 1.25f
        ring.animate().scaleX(1f).scaleY(1f).setDuration(180).start()

        binding.evContainer.visibility = View.VISIBLE
        ring.removeCallbacks(hideFocusRunnable)
        ring.postDelayed(hideFocusRunnable, 3500)

        val rect = activeArraySize ?: return
        val builder = previewRequestBuilder ?: return
        val session = captureSession ?: return

        val boxSize = 300.coerceAtMost(minOf(rect.width(), rect.height()))
        val normX = (y / viewH).coerceIn(0f, 1f)
        val normY = (1f - x / viewW).coerceIn(0f, 1f)
        val rawLeft = (normX * rect.width() - boxSize / 2f).toInt()
        val rawTop = (normY * rect.height() - boxSize / 2f).toInt()
        val left = rawLeft.coerceIn(0, (rect.width() - boxSize).coerceAtLeast(0))
        val top = rawTop.coerceIn(0, (rect.height() - boxSize).coerceAtLeast(0))

        val meteringRect = MeteringRectangle(left, top, boxSize, boxSize, MeteringRectangle.METERING_WEIGHT_MAX)

        try {
            if (maxAfRegions > 0) {
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(meteringRect))
            }
            if (maxAeRegions > 0) {
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(meteringRect))
            }
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            session.capture(builder.build(), null, backgroundHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            session.setRepeatingRequest(builder.build(), null, backgroundHandler)
        } catch (_: Exception) {
        }
    }

    private val hideFocusRunnable = Runnable {
        binding.focusRing.visibility = View.GONE
        binding.evContainer.visibility = View.GONE
    }

    private fun vibrateClick() {
        if (!prefHaptics) return
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(25)
            }
        } catch (_: Exception) {
        }
    }

    private fun flashScreenFeedback() {
        binding.shutterFlash.alpha = 0.7f
        binding.shutterFlash.animate().alpha(0f).setDuration(140).start()
    }

    private fun takePhoto() {
        val camera = cameraDevice ?: return
        val session = captureSession ?: return
        val readerSurface = imageReader?.surface ?: return

        vibrateClick()
        flashScreenFeedback()

        try {
            val captureBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(readerSurface)
                applyRequestTuning(this)
                set(CaptureRequest.JPEG_QUALITY, 97.toByte())
                set(CaptureRequest.JPEG_ORIENTATION, getJpegOrientation())
            }
            session.capture(captureBuilder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    applyPreviewSettings()
                }
            }, backgroundHandler)
        } catch (_: Exception) {
        }
    }

    private fun getJpegOrientation(): Int {
        val displayRotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display?.rotation ?: Surface.ROTATION_0
        } else {
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.rotation
        }
        val deviceRotation = orientations.get(displayRotation)
        return if (isFrontActive) {
            (sensorOrientation + deviceRotation) % 360
        } else {
            (sensorOrientation - deviceRotation + 360) % 360
        }
    }

    private fun saveJpegImage(image: Image) {
        val buffer = image.planes[0].buffer
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        image.close()

        val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "VCAM_$timeStamp.jpg"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/VultureCam")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(bytes)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            }
            lastSavedUri = uri
            val thumb = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = 8
            })
            runOnUiThread {
                binding.ivThumbnail.setImageBitmap(thumb)
            }
        } catch (_: Exception) {
            contentResolver.delete(uri, null, null)
        }
    }

    private fun configureMediaRecorder(
        useHevc: Boolean,
        useStereo: Boolean = true,
        allowRawAudio: Boolean = prefRawAudio
    ): MediaRecorder {
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(this)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        try {
            if (hasAudioPermission()) {
                val audioSrc = when {
                    allowRawAudio && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N ->
                        MediaRecorder.AudioSource.UNPROCESSED
                    prefCamcorderMic ->
                        MediaRecorder.AudioSource.CAMCORDER
                    else ->
                        MediaRecorder.AudioSource.MIC
                }
                recorder.setAudioSource(audioSrc)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val preferredMic = when (prefMicMode) {
                        1 -> findBuiltInMicDevice()
                        2 -> findExternalMicDevice()
                        else -> findExternalMicDevice() ?: findBuiltInMicDevice()
                    }
                    preferredMic?.let { dev ->
                        try { recorder.setPreferredDevice(dev) } catch (_: Exception) {}
                    }
                }
            }
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setOutputFile(videoPfd!!.fileDescriptor)
            recorder.setVideoEncodingBitRate(if (prefHighBitrate) 30_000_000 else 16_000_000)
            recorder.setVideoFrameRate(targetFps)
            recorder.setVideoSize(videoSize.width, videoSize.height)
            recorder.setVideoEncoder(
                if (useHevc) MediaRecorder.VideoEncoder.HEVC
                else MediaRecorder.VideoEncoder.H264
            )
            if (hasAudioPermission()) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(256_000)
                recorder.setAudioSamplingRate(48_000)
                recorder.setAudioChannels(if (useStereo) 2 else 1)
            }
            recorder.setOrientationHint(getJpegOrientation())
            recorder.prepare()
            return recorder
        } catch (e: Exception) {
            try { recorder.reset() } catch (_: Exception) {}
            try { recorder.release() } catch (_: Exception) {}
            throw e
        }
    }

    private fun cleanupFailedVideo() {
        isStartingRecording = false
        try { mediaRecorder?.reset() } catch (_: Exception) {}
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
        try { videoPfd?.close() } catch (_: Exception) {}
        videoPfd = null
        currentVideoUri?.let {
            try { contentResolver.delete(it, null, null) } catch (_: Exception) {}
        }
        currentVideoUri = null
    }

    private fun startVideoRecording() {
        if (isStartingRecording || isRecording) return
        val camera = cameraDevice ?: return
        val texture = binding.textureView.surfaceTexture ?: return
        isStartingRecording = true

        try {
            captureSession?.close()
            captureSession = null

            val timeStamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val prefix = if (isVlogMode) "VLOG" else "VCAM"
            val fileName = "${prefix}_${targetFps}fps_$timeStamp.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/VultureCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
            currentVideoUri = uri
            videoPfd = contentResolver.openFileDescriptor(uri, "rw") ?: run {
                cleanupFailedVideo()
                return
            }

            mediaRecorder = try {
                configureMediaRecorder(useHevc = prefHevc, useStereo = true, allowRawAudio = prefRawAudio)
            } catch (_: Exception) {
                try {
                    // Fallback 1: drop UNPROCESSED raw audio if Helio G96 rejects it
                    configureMediaRecorder(useHevc = prefHevc, useStereo = true, allowRawAudio = false)
                } catch (_: Exception) {
                    try {
                        // Fallback 2: mono audio + HEVC
                        configureMediaRecorder(useHevc = prefHevc, useStereo = false, allowRawAudio = false)
                    } catch (_: Exception) {
                        // Fallback 3: rock-solid H.264 + mono CAMCORDER/MIC
                        configureMediaRecorder(useHevc = false, useStereo = false, allowRawAudio = false)
                    }
                }
            }

            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val previewSurface = Surface(texture)
            val recorderSurface = mediaRecorder!!.surface

            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(previewSurface)
                addTarget(recorderSurface)
                applyRequestTuning(this)
            }
            previewRequestBuilder = builder

            camera.createCaptureSession(listOf(previewSurface, recorderSurface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (isClosing) return
                    captureSession = session
                    try {
                        session.setRepeatingRequest(builder.build(), null, backgroundHandler)
                        mediaRecorder?.start()
                        isStartingRecording = false
                        isRecording = true
                        recordStartTime = SystemClock.elapsedRealtime()
                        runOnUiThread {
                            vibrateClick()
                            updateModeUi()
                            binding.tvRecordTimer.visibility = View.VISIBLE
                            binding.audioLevelBar.visibility = if (hasAudioPermission()) View.VISIBLE else View.GONE
                            binding.btnFlip.isEnabled = false
                            binding.btnFlip.alpha = 0.4f
                            binding.btnFps.alpha = 0.5f
                            timerHandler.post(timerRunnable)
                        }
                    } catch (_: Exception) {
                        cleanupFailedVideo()
                        runOnUiThread {
                            Toast.makeText(this@MainActivity, "Record start failed", Toast.LENGTH_SHORT).show()
                        }
                        startPreviewSession()
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    cleanupFailedVideo()
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "Video session failed", Toast.LENGTH_SHORT).show()
                    }
                    startPreviewSession()
                }
            }, backgroundHandler)
        } catch (_: Exception) {
            cleanupFailedVideo()
            Toast.makeText(this, "Video setup error", Toast.LENGTH_SHORT).show()
            startPreviewSession()
        }
    }

    private fun stopVideoRecording(restartPreview: Boolean) {
        isRecording = false
        timerHandler.removeCallbacks(timerRunnable)
        var stoppedCleanly = false
        try {
            mediaRecorder?.stop()
            stoppedCleanly = true
        } catch (_: Exception) {
        }
        try { mediaRecorder?.reset() } catch (_: Exception) {}
        try { mediaRecorder?.release() } catch (_: Exception) {}
        mediaRecorder = null
        try { videoPfd?.close() } catch (_: Exception) {}
        videoPfd = null

        val uri = currentVideoUri
        currentVideoUri = null
        if (uri != null) {
            if (stoppedCleanly) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Video.Media.IS_PENDING, 0)
                    }
                    try { contentResolver.update(uri, values, null, null) } catch (_: Exception) {}
                }
                lastSavedUri = uri
                Toast.makeText(this, "Saved in Movies/VultureCam", Toast.LENGTH_SHORT).show()
            } else {
                try { contentResolver.delete(uri, null, null) } catch (_: Exception) {}
            }
        }

        vibrateClick()
        binding.tvRecordTimer.visibility = View.GONE
        binding.audioLevelBar.visibility = View.GONE
        binding.audioLevelBar.progress = 0
        binding.btnFlip.isEnabled = true
        binding.btnFlip.alpha = 1.0f
        binding.btnFps.alpha = 1.0f
        updateModeUi()

        if (restartPreview) {
            startPreviewSession()
        }
    }

    private fun showSettingsSheet() {
        val dialog = BottomSheetDialog(this)
        val sheetBinding = DialogSettingsBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        val lensCount = backLenses.count { !it.isDigitalZoom }
        val toneText = if (supportsCustomTonemap) "S-Curve Ready" else "Standard ISP"
        val eisText = if (supportsEis) "EIS OK" else "No HW EIS"
        sheetBinding.tvDeviceInfo.text = "Device: ${Build.MODEL} • Lenses: $lensCount • $toneText • $eisText"

        sheetBinding.switchSkinGlow.isChecked = prefSkinGlow
        sheetBinding.switchCineTone.isChecked = prefCineTone
        sheetBinding.switchHevc.isChecked = prefHevc
        sheetBinding.switchMinimalNr.isChecked = prefMinimalNr
        sheetBinding.switchSoftEdge.isChecked = prefSoftEdge
        sheetBinding.switchEis.isChecked = prefEis
        sheetBinding.switchHighBitrate.isChecked = prefHighBitrate
        sheetBinding.switchCamcorderMic.isChecked = prefCamcorderMic
        sheetBinding.switchRawAudio.isChecked = prefRawAudio

        sheetBinding.switchSkinGlow.setOnCheckedChangeListener { _, checked ->
            setSkinGlow(checked)
        }
        sheetBinding.switchCineTone.setOnCheckedChangeListener { _, checked ->
            prefCineTone = checked
            savePreferences()
            applyPreviewSettings()
        }
        sheetBinding.switchHevc.setOnCheckedChangeListener { _, checked ->
            prefHevc = checked
            savePreferences()
        }
        sheetBinding.switchMinimalNr.setOnCheckedChangeListener { _, checked ->
            prefMinimalNr = checked
            savePreferences()
            applyPreviewSettings()
        }
        sheetBinding.switchSoftEdge.setOnCheckedChangeListener { _, checked ->
            prefSoftEdge = checked
            savePreferences()
            applyPreviewSettings()
        }
        sheetBinding.switchEis.setOnCheckedChangeListener { _, checked ->
            prefEis = checked
            savePreferences()
            applyPreviewSettings()
        }
        sheetBinding.switchHighBitrate.setOnCheckedChangeListener { _, checked ->
            prefHighBitrate = checked
            savePreferences()
        }
        sheetBinding.switchCamcorderMic.setOnCheckedChangeListener { _, checked ->
            prefCamcorderMic = checked
            savePreferences()
        }
        sheetBinding.switchRawAudio.setOnCheckedChangeListener { _, checked ->
            prefRawAudio = checked
            savePreferences()
        }

        fun refreshMicLabels() {
            sheetBinding.tvMicSource.text = "Mic Input: ${getMicModeLabel()}"
            val ext = findExternalMicDevice()
            sheetBinding.tvMicStatus.text = if (ext != null) {
                "Detected: ${getExternalMicLabel(ext)} (Connected)"
            } else {
                "Detected: Phone Mic (Plug in 3.5mm / USB-C / BT mic)"
            }
        }
        refreshMicLabels()

        sheetBinding.btnMicSourceCycle.setOnClickListener {
            prefMicMode = (prefMicMode + 1) % 3
            savePreferences()
            refreshMicLabels()
            updateExternalMicBadge()
        }
        sheetBinding.switchHaptics.isChecked = prefHaptics
        sheetBinding.switchHaptics.setOnCheckedChangeListener { _, checked ->
            prefHaptics = checked
            savePreferences()
        }

        val isoOptions = listOf(0, 100, 200, 400, 800, 1600)
        val shutterOptions = listOf(0, 50, 60, 120, 250, 500)

        fun refreshManualLabels() {
            sheetBinding.tvIsoLabel.text = if (manualIso == 0) "ISO: Auto" else "ISO: $manualIso"
            sheetBinding.tvShutterLabel.text = if (manualShutterDenom == 0) "Shutter: Auto" else "Shutter: 1/${manualShutterDenom}s"
            sheetBinding.tvManualHint.text = if (supportsManualSensor) {
                "Auto keeps exposure effortless; set 1/50s (24fps) or 1/60s (30fps) for cine blur."
            } else {
                "Manual ISO/Shutter is restricted by this lens on MIUI; Auto mode stays active."
            }
            sheetBinding.btnIsoCycle.isEnabled = supportsManualSensor
            sheetBinding.btnShutterCycle.isEnabled = supportsManualSensor
        }
        refreshManualLabels()

        sheetBinding.btnIsoCycle.setOnClickListener {
            val nextIdx = (isoOptions.indexOf(manualIso) + 1) % isoOptions.size
            manualIso = isoOptions[nextIdx]
            refreshManualLabels()
            refreshMicLabels()
            updateExternalMicBadge()
            updateGlowButtonUi()
            applyPreviewSettings()
        }

        sheetBinding.btnShutterCycle.setOnClickListener {
            val nextIdx = (shutterOptions.indexOf(manualShutterDenom) + 1) % shutterOptions.size
            manualShutterDenom = shutterOptions[nextIdx]
            refreshManualLabels()
            refreshMicLabels()
            updateExternalMicBadge()
            updateGlowButtonUi()
            applyPreviewSettings()
        }

        sheetBinding.btnResetDefaults.setOnClickListener {
            prefSkinGlow = false
            prefCineTone = true
            prefHevc = true
            prefMinimalNr = true
            prefSoftEdge = true
            prefEis = true
            prefHighBitrate = true
            prefCamcorderMic = true
            prefRawAudio = false
            prefHaptics = true
            manualIso = 0
            manualShutterDenom = 0
            prefMicMode = 0
            savePreferences()

            sheetBinding.switchSkinGlow.isChecked = false
            sheetBinding.switchCineTone.isChecked = true
            sheetBinding.switchHevc.isChecked = true
            sheetBinding.switchMinimalNr.isChecked = true
            sheetBinding.switchSoftEdge.isChecked = true
            sheetBinding.switchEis.isChecked = true
            sheetBinding.switchHighBitrate.isChecked = true
            sheetBinding.switchCamcorderMic.isChecked = true
            sheetBinding.switchRawAudio.isChecked = false
            sheetBinding.switchHaptics.isChecked = true
            refreshManualLabels()
            refreshMicLabels()
            updateExternalMicBadge()
            updateGlowButtonUi()
            applyPreviewSettings()
            Toast.makeText(this, "Reset to Best Vlog Defaults", Toast.LENGTH_SHORT).show()
        }

        dialog.show()
    }

    private fun closeCamera() {
        isClosing = true
        try {
            captureSession?.close()
            captureSession = null
            cameraDevice?.close()
            cameraDevice = null
            imageReader?.close()
            imageReader = null
        } catch (_: Exception) {
        }
    }

    private fun startBackgroundThread() {
        if (backgroundThread != null) return
        backgroundThread = HandlerThread("VultureCamBg").also { it.start() }
        backgroundHandler = Handler(backgroundThread!!.looper)
    }


    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            runOnUiThread { updateExternalMicBadge() }
        }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            runOnUiThread { updateExternalMicBadge() }
        }
    }

    private fun registerAudioDeviceCallback() {
        try {
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, Handler(mainLooper))
        } catch (_: Exception) {
        }
    }

    private fun findExternalMicDevice(): AudioDeviceInfo? {
        return try {
            val inputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            // Prefer USB-C mic, then 3.5mm wired headset mic, then Bluetooth SCO/BLE headset
            inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } ?: inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET
            } ?: inputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findBuiltInMicDevice(): AudioDeviceInfo? {
        return try {
            audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        } catch (_: Exception) {
            null
        }
    }

    private fun getExternalMicLabel(dev: AudioDeviceInfo?): String {
        if (dev == null) return "Phone Mic (Internal)"
        return when (dev.type) {
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB-C Mic"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "3.5mm Wired Mic"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Mic"
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                "BLE Wireless Mic" else "External Mic"
        }
    }

    private fun getMicModeLabel(): String = when (prefMicMode) {
        1 -> "Phone Mic Only"
        2 -> "External Mic Only"
        else -> "Auto (External First)"
    }

    private fun updateExternalMicBadge() {
        val extDev = findExternalMicDevice()
        val usingExt = extDev != null && prefMicMode != 1
        binding.tvExtMicBadge.visibility = if (usingExt && isVideoMode) View.VISIBLE else View.GONE
        if (usingExt) {
            binding.tvExtMicBadge.text = getExternalMicLabel(extDev).uppercase(Locale.US)
        }
    }

    override fun onDestroy() {
        try { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun stopBackgroundThread() {
        backgroundThread?.quitSafely()
        try {
            backgroundThread?.join()
            backgroundThread = null
            backgroundHandler = null
        } catch (_: InterruptedException) {
        }
    }
}
