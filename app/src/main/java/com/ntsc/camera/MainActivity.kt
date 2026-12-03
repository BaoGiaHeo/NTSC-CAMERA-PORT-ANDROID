package com.ntsc.camera

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.util.Base64
import android.util.Log
import android.util.Size
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.DynamicRange
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {
    private lateinit var root: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var nightTint: View
    private lateinit var webView: WebView
    private lateinit var cameraManager: CameraManager
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: androidx.camera.video.Recording? = null
    private val recentMediaPrefs by lazy { getSharedPreferences("recent_media", Context.MODE_PRIVATE) }

    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var fisheyeCandidate: UltraWideCandidate? = null
    private var fisheyeEnabled = false
    private var fisheyeEquivalent = 0.5
    private var maxZoom = 1f
    private var aspectRatio = AspectRatio.RATIO_4_3
    private var qualityIndex = 0
    private var nightVisionEnabled = false
    private var flashEnabled = false

    @Volatile private var outputOsdEnabled = true
    @Volatile private var outputOsdStyle = 1
    @Volatile private var outputDateEnabled = true
    @Volatile private var videoRecording = false
    @Volatile private var videoRecordingStartedAt = 0L
    @Volatile private var osdBatteryPercent = -1
    @Volatile private var outputZoomRatio = 1f
    @Volatile private var ntscRealtimeEnabled = true
    @Volatile private var ntscRealtimeStrength = 55
    @Volatile private var ntscRealtimePreset = 1 // Tracking=0, Original=1, 90s=2
    @Volatile private var ntscRealtimeTuning = floatArrayOf(0.42f, 0.30f, 0.35f, 0.15f, 0.45f, 0.45f, 0.50f, 0.45f)
    @Volatile private var zoomBarVisible = false
    private val zoomHideHandler = Handler(android.os.Looper.getMainLooper())
    private val hideZoomBarRunnable = Runnable { zoomBarVisible = false }
    private var vhsProcessor: VhsSurfaceProcessor? = null
    private val realVhsTypeface: Typeface by lazy {
        try { Typeface.createFromAsset(assets, "fonts/RealVhsFontRegular.ttf") } catch (_: Exception) { Typeface.MONOSPACE }
    }

    private data class UltraWideCandidate(val logicalId: String, val physicalId: String?, val equivalent35mm: Double)

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        if (grants[Manifest.permission.CAMERA] == true) startCameraProvider()
        else notifyJs("onNativeError", "Camera permission is required to use the camera")
    }
    private val audioPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        beginRecording(withAudio = granted)
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        cameraManager = getSystemService(Context.CAMERA_SERVICE) as CameraManager
        cameraExecutor = Executors.newSingleThreadExecutor()
        buildCameraSurface()
        val needed = mutableListOf(Manifest.permission.CAMERA)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) needed += Manifest.permission.RECORD_AUDIO
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCameraProvider()
        else permissionLauncher.launch(needed.toTypedArray())
    }

    private fun buildCameraSurface() {
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = 8f * resources.displayMetrics.density
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, 8f * resources.displayMetrics.density)
                }
            }
        }
        nightTint = View(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.rgb(198, 239, 181))
            alpha = 0.22f
            isClickable = false
        }
        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                allowFileAccessFromFileURLs = false
                allowUniversalAccessFromFileURLs = false
            }
            addJavascriptInterface(AndroidCameraBridge(), "AndroidCameraBridge")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return request?.url?.scheme != "file" && request?.url?.scheme != "about"
                }
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    sendCameraInfo()
                    view?.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null)
                }
            }
        }
        root.addView(previewView, FrameLayout.LayoutParams(1, 1))
        root.addView(webView, FrameLayout.LayoutParams(-1, -1))
        root.addView(nightTint, FrameLayout.LayoutParams(1, 1))
        setContentView(root)
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun discoverCameraIds() {
        try {
            val candidates = mutableListOf<UltraWideCandidate>()
            for (id in cameraManager.cameraIdList) {
                val chars = cameraManager.getCameraCharacteristics(id)
                if (chars.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) continue
                val physicalIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) chars.physicalCameraIds else emptySet()
                if (physicalIds.isNotEmpty()) {
                    for (physicalId in physicalIds) {
                        val physicalChars = cameraManager.getCameraCharacteristics(physicalId)
                        equivalentFocalLength(physicalChars)?.let { if (it <= 19.0) candidates += UltraWideCandidate(id, physicalId, it) }
                    }
                } else {
                    equivalentFocalLength(chars)?.let { if (it <= 19.0) candidates += UltraWideCandidate(id, null, it) }
                }
            }
            fisheyeCandidate = candidates.minByOrNull { it.equivalent35mm }
            fisheyeEquivalent = fisheyeCandidate?.equivalent35mm?.let { if (it <= 15.0) 0.5 else 0.6 } ?: 0.5
        } catch (_: Exception) {
            fisheyeCandidate = null
        }
    }

    private fun equivalentFocalLength(chars: CameraCharacteristics): Double? {
        val focal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.minOrNull()?.toDouble() ?: return null
        val sensor = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val diagonal = hypot(sensor.width.toDouble(), sensor.height.toDouble())
        if (diagonal <= 0.0) return null
        return focal * 43.27 / diagonal
    }

    private fun startCameraProvider() {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        discoverCameraIds()
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCamera()
            } catch (error: Exception) {
                notifyJs("onNativeError", "Camera initialization failed: ${error.message ?: "unknown error"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun resolutionSelector(): ResolutionSelector {
        val strategy = if (aspectRatio == AspectRatio.RATIO_16_9)
            AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
        else AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
        return ResolutionSelector.Builder().setAspectRatioStrategy(strategy).build()
    }

    private fun selectedCameraSelector(): CameraSelector {
        val id = if (fisheyeEnabled) fisheyeCandidate?.logicalId else null
        if (id != null) {
            return CameraSelector.Builder().addCameraFilter { infos ->
                infos.filter { Camera2CameraInfo.from(it).cameraId == id }
            }.build()
        }
        return if (lensFacing == CameraSelector.LENS_FACING_FRONT) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    }

        @OptIn(ExperimentalCamera2Interop::class)
    private fun bindCamera() {
        val provider = cameraProvider ?: return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            provider.unbindAll()
            camera = null
            imageCapture = null
            videoCapture = null
            releaseVideoOsdEffect()
            val selector = selectedCameraSelector()
            if (!provider.hasCamera(selector)) throw IllegalStateException("Selected camera is unavailable")
            val physicalId = if (fisheyeEnabled) fisheyeCandidate?.physicalId else null
            val selectedInfo = provider.availableCameraInfos.firstOrNull { info ->
                if (fisheyeEnabled && fisheyeCandidate != null)
                    Camera2CameraInfo.from(info).cameraId == fisheyeCandidate!!.logicalId
                else info.lensFacing == lensFacing
            }
            val supported = try {
                selectedInfo?.let { Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR) }.orEmpty()
            } catch (_: Throwable) { emptyList() }
            val requested = when (qualityIndex.coerceIn(0, 2)) {
                0 -> listOf(Quality.SD, Quality.HD, Quality.FHD)
                1 -> listOf(Quality.HD, Quality.SD, Quality.FHD)
                else -> listOf(Quality.FHD, Quality.HD, Quality.SD)
            }
            val resolvedQuality = requested.firstOrNull { supported.isEmpty() || it in supported } ?: Quality.SD
            qualityIndex = when (resolvedQuality) {
                Quality.SD -> 0
                Quality.HD -> 1
                else -> 2
            }
            val qualityFlags = if (supported.isEmpty()) "true,true,true" else
                "${Quality.SD in supported},${Quality.HD in supported},${Quality.FHD in supported}"
            notifyJs("onNativeQualityInfo", "$qualityFlags,$qualityIndex")
            val recorderQuality = QualitySelector.from(
                resolvedQuality,
                FallbackStrategy.lowerQualityOrHigherThan(resolvedQuality)
            )
            val resolution = resolutionSelector()
            val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
            val previewBuilder = Preview.Builder().setTargetRotation(rotation).setResolutionSelector(resolution)
            val imageBuilder = ImageCapture.Builder().setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                .setResolutionSelector(resolution)
            val recorder = Recorder.Builder().setQualitySelector(recorderQuality).build()
            val videoBuilder = VideoCapture.Builder(recorder).setTargetRotation(rotation)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !physicalId.isNullOrBlank()) {
                Camera2Interop.Extender(previewBuilder).setPhysicalCameraId(physicalId)
                Camera2Interop.Extender(imageBuilder).setPhysicalCameraId(physicalId)
                Camera2Interop.Extender(videoBuilder).setPhysicalCameraId(physicalId)
            }
            val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val stillUseCase = imageBuilder.build()
            val videoUseCase = videoBuilder.build()
            var bound: Camera? = null
            try {
                val group = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(stillUseCase)
                    .addUseCase(videoUseCase)
                    .addEffect(ensureVideoOsdEffect())
                    .build()
                bound = provider.bindToLifecycle(this, selector, group)
                imageCapture = stillUseCase
                videoCapture = videoUseCase
            } catch (_: Throwable) {
                releaseVideoOsdEffect()
                provider.unbindAll()
                try {
                    bound = provider.bindToLifecycle(this, selector, preview, stillUseCase, videoUseCase)
                    imageCapture = stillUseCase
                    videoCapture = videoUseCase
                } catch (_: Throwable) {
                    provider.unbindAll()
                    try {
                        val videoGroup = UseCaseGroup.Builder()
                            .addUseCase(preview)
                            .addUseCase(videoUseCase)
                            .addEffect(ensureVideoOsdEffect())
                            .build()
                        bound = provider.bindToLifecycle(this, selector, videoGroup)
                        imageCapture = null
                        videoCapture = videoUseCase
                    } catch (_: Throwable) {
                        releaseVideoOsdEffect()
                        provider.unbindAll()
                        try {
                            bound = provider.bindToLifecycle(this, selector, preview, videoUseCase)
                            imageCapture = null
                            videoCapture = videoUseCase
                        } catch (videoError: Throwable) {
                            provider.unbindAll()
                            try {
                                bound = provider.bindToLifecycle(this, selector, preview, stillUseCase)
                                imageCapture = stillUseCase
                                videoCapture = null
                            } catch (stillError: Throwable) {
                                provider.unbindAll()
                                imageCapture = null
                                videoCapture = null
                                bound = provider.bindToLifecycle(this, selector, preview)
                            }
                        }
                    }
                }
            }
            camera = bound
            previewView.visibility = View.VISIBLE
            camera?.cameraControl?.setZoomRatio(1f)
            camera?.cameraInfo?.zoomState?.observe(this) { zoom ->
                if (zoom != null) {
                    maxZoom = min(24f, max(1f, zoom.maxZoomRatio))
                    notifyJs("onNativeZoomInfo", "${maxZoom},${zoom.zoomRatio}")
                }
            }
            if (camera?.cameraInfo?.hasFlashUnit() != true) flashEnabled = false
            notifyJs("onNativeFlashChanged", flashEnabled.toString())
            updateNightTint()
            sendCameraInfo()
        } catch (error: Exception) {
            camera = null
            imageCapture = null
            videoCapture = null
            if (fisheyeEnabled) {
                fisheyeEnabled = false
                notifyJs("onNativeError", "Ultra-wide lens could not be bound; returning to main camera")
                bindCamera()
            } else {
                previewView.visibility = View.GONE
                notifyJs("onNativeError", "Camera bind failed: ${error.message ?: "unsupported combination"}")
            }
        }
    }

    private fun qualitySelector(index: Int): QualitySelector {
        val q = when (index.coerceIn(0, 2)) {
            0 -> Quality.SD
            1 -> Quality.HD
            else -> Quality.FHD
        }
        return QualitySelector.from(q, FallbackStrategy.lowerQualityOrHigherThan(q))
    }

    private fun sendCameraInfo() {
        val infos = cameraProvider?.availableCameraInfos.orEmpty()
        val rear = infos.count { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        val front = infos.count { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        val available = fisheyeCandidate != null
        notifyJs("onNativeCameraInfo", "${rear},${front},${available},${String.format(Locale.US, "%.2f", fisheyeEquivalent)}")
        notifyJs("onNativeFisheyeChanged", "${fisheyeEnabled},${String.format(Locale.US, "%.2f", fisheyeEquivalent)}")
    }

    private fun notifyJs(function: String, value: String) {
        if (!::webView.isInitialized) return
        val quoted = JSONObject.quote(value)
        runOnUiThread {
            try { webView.evaluateJavascript("window.$function && window.$function($quoted);", null) }
            catch (error: Throwable) { Log.e("NTSC-Camera", "JavaScript callback failed: $function", error) }
        }
    }

    private fun updatePreviewBounds(x: Float, y: Float, width: Float, height: Float) {
        val density = resources.displayMetrics.density
        val w = max(1, (width * density).toInt())
        val h = max(1, (height * density).toInt())
        val left = (x * density).toInt()
        val top = (y * density).toInt()
        previewView.layoutParams = FrameLayout.LayoutParams(w, h).also { it.leftMargin = left; it.topMargin = top }
        nightTint.layoutParams = FrameLayout.LayoutParams(w, h).also { it.leftMargin = left; it.topMargin = top }
    }

    private fun setZoom(value: Float) {
        val control = camera?.cameraControl ?: run {
            notifyJs("onNativeError", "Camera is not ready for zoom")
            return
        }
        val actual = value.coerceIn(1f, if (fisheyeEnabled) 1f else maxZoom)
        outputZoomRatio = actual
        zoomBarVisible = true
        zoomHideHandler.removeCallbacks(hideZoomBarRunnable)
        zoomHideHandler.postDelayed(hideZoomBarRunnable, 1500L)
        try {
            val future = control.setZoomRatio(actual)
            future.addListener({
                try { future.get() }
                catch (error: Throwable) {
                    notifyJs("onNativeError", "Zoom failed: " + (error.cause?.message ?: error.message ?: "unsupported"))
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (error: Throwable) {
            notifyJs("onNativeError", "Zoom failed: " + (error.message ?: "unsupported"))
        }
    }

    private fun switchCamera() {
        if (activeRecording != null) {
            notifyJs("onNativeError", "Stop recording before switching cameras")
            return
        }
        val previous = lensFacing
        val previousFisheye = fisheyeEnabled
        if (fisheyeEnabled) fisheyeEnabled = false
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        bindCamera()
        if (camera == null) {
            lensFacing = previous
            fisheyeEnabled = previousFisheye
            bindCamera()
            notifyJs("onNativeError", "Camera switch failed; previous camera restored")
            return
        }
        notifyJs("onNativeCameraSwitched", if (lensFacing == CameraSelector.LENS_FACING_FRONT) "front" else "back")
    }

    private fun setFisheye(enabled: Boolean): Boolean {
        if (activeRecording != null) {
            notifyJs("onNativeError", "Stop recording before changing lens")
            return false
        }
        if (enabled && (fisheyeCandidate == null || lensFacing != CameraSelector.LENS_FACING_BACK)) return false
        val previous = fisheyeEnabled
        fisheyeEnabled = enabled
        bindCamera()
        if (camera == null) {
            fisheyeEnabled = previous
            bindCamera()
            notifyJs("onNativeError", "Ultra-wide lens unavailable; restored previous camera")
            return false
        }
        return true
    }

    private fun setFlash(enabled: Boolean) {
        val current = camera
        if (current?.cameraInfo?.hasFlashUnit() != true) {
            flashEnabled = false
            notifyJs("onNativeFlashChanged", "false")
            notifyJs("onNativeError", "Flash is not available on this camera")
            return
        }
        try {
            val future = current.cameraControl.enableTorch(enabled)
            future.addListener({
                try {
                    future.get()
                    flashEnabled = enabled
                    imageCapture?.flashMode = if (enabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                    notifyJs("onNativeFlashChanged", flashEnabled.toString())
                } catch (error: Throwable) {
                    flashEnabled = false
                    imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
                    notifyJs("onNativeFlashChanged", "false")
                    notifyJs("onNativeError", "Flash could not be enabled on this camera")
                    Log.w("NTSC-Camera", "Flash toggle failed", error)
                }
            }, ContextCompat.getMainExecutor(this))
        } catch (error: Throwable) {
            flashEnabled = false
            notifyJs("onNativeFlashChanged", "false")
            notifyJs("onNativeError", "Flash could not be enabled on this camera")
            Log.w("NTSC-Camera", "Flash toggle failed", error)
        }
    }

    private fun setNightVision(enabled: Boolean) {
        nightVisionEnabled = enabled
        updateNightTint()
    }

    private fun updateNightTint() {
        // Night vision is applied in the GPU frame processor, not over the UI.
        nightTint.alpha = 0f
        nightTint.visibility = View.GONE
    }

    private fun setAspect(ratio: String) {
        if (activeRecording != null) {
            notifyJs("onNativeError", "Stop recording before changing aspect ratio")
            return
        }
        val previous = aspectRatio
        aspectRatio = if (ratio == "16:9") AspectRatio.RATIO_16_9 else AspectRatio.RATIO_4_3
        try { bindCamera() }
        catch (error: Throwable) {
            aspectRatio = previous
            notifyJs("onNativeError", "Aspect ratio change failed: " + (error.message ?: "unsupported"))
        }
    }
    private fun setQuality(index: Int) {
        if (activeRecording != null) {
            notifyJs("onNativeError", "Video quality applies to the next recording")
            return
        }
        qualityIndex = index.coerceIn(0, 2)
        try { bindCamera() }
        catch (error: Throwable) { notifyJs("onNativeError", "Video quality update failed: " + (error.message ?: "unsupported")) }
    }

    private fun releaseVideoOsdEffect() {
        try { vhsProcessor?.release() } catch (_: Throwable) {}
        vhsProcessor = null
    }

    /** GPU VHS pass (see VhsSurfaceProcessor): applied to the live preview and to the recorded MP4, OSD included. */
    private fun ensureVideoOsdEffect(): CameraEffect {
        val processor = VhsSurfaceProcessor(
            strength = { if (ntscRealtimeEnabled) ntscRealtimeStrength / 100f else 0f },
            heavy = { ntscRealtimePreset == 0 },
            night = { nightVisionEnabled },
            osdKey = { osdKey() },
            drawOsd = { canvas, w, h -> drawLiveOsd(canvas, w, h) },
            tuning = { ntscRealtimeTuning },
            onError = { t -> notifyJs("onNativeError", "VHS effect failed: ${t.message ?: t.javaClass.simpleName}") }
        )
        vhsProcessor = processor
        return object : CameraEffect(
            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
            processor.executor,
            processor,
            androidx.core.util.Consumer { t: Throwable ->
                notifyJs("onNativeError", "VHS effect failed: ${t.message ?: t.javaClass.simpleName}")
            }
        ) {}
    }

    /** Changes whenever the OSD picture must be redrawn; -1 when OSD is off. */
    private fun osdKey(): Long {
        if (!outputOsdEnabled) return -1L
        val elapsed = if (videoRecording) (SystemClock.elapsedRealtime() - videoRecordingStartedAt) / 1000L else 0L
        var k = System.currentTimeMillis() / 60000L
        k = k * 31L + elapsed
        k = k * 3L + (if (videoRecording) 1L else 0L)
        k = k * 7L + outputOsdStyle.toLong()
        k = k * 3L + (if (outputDateEnabled) 1L else 0L)
        k = k * 101L + (osdBatteryPercent + 1).toLong()
        return k and Long.MAX_VALUE
    }

    private fun drawLiveOsd(canvas: Canvas, width: Int, height: Int) {
        val elapsed = if (videoRecording) ((SystemClock.elapsedRealtime() - videoRecordingStartedAt) / 1000L).coerceAtLeast(0L) else 0L
        renderOsd(canvas, width, height, outputOsdStyle, outputDateEnabled, videoRecording, elapsed, Date())
    }

    private fun updateOutputOsd(enabled: Boolean, style: Int, includeDate: Boolean) {
        outputOsdEnabled = enabled
        outputOsdStyle = if (style == 2) 2 else 1
        outputDateEnabled = includeDate
    }

    private fun updateRealtimeNtsc(
        enabled: Boolean, strength: Int, preset: Int,
        tracking: Int, compositeNoise: Int, chromaNoise: Int, snow: Int,
        headSwitching: Int, ringing: Int, chromaSmear: Int, edgeWave: Int
    ) {
        ntscRealtimeEnabled = enabled
        ntscRealtimeStrength = strength.coerceIn(0, 100)
        ntscRealtimePreset = preset.coerceIn(0, 2)
        ntscRealtimeTuning = floatArrayOf(
            tracking, compositeNoise, chromaNoise, snow, headSwitching, ringing, chromaSmear, edgeWave
        ).map { it.coerceIn(0, 100) / 100f }.toFloatArray()
    }

    private fun takePhoto(flags: Int, tapeSpeed: Int, strength: Float, useOsd: Boolean, osdStyle: Int, useDate: Boolean) {
        val capture = imageCapture ?: run { notifyJs("onNativeError", "Camera is not ready"); return }
        val temp = File.createTempFile("ntsc_photo_", ".jpg", cacheDir)
        val options = ImageCapture.OutputFileOptions.Builder(temp).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                cameraExecutor.execute {
                    try {
                        val decodeOptions = BitmapFactory.Options().apply { inMutable = true }
                        var bitmap = BitmapFactory.decodeFile(temp.absolutePath, decodeOptions) ?: throw IllegalStateException("Photo decode failed")
                        // OSD first, so the NTSC pass smears it like real tape
                        if (useOsd) drawOsd(bitmap, osdStyle, useDate)
                        if (flags != 0) bitmap = applyNtsc(bitmap, flags, tapeSpeed, strength)
                        val savedUri = savePhoto(bitmap)
                        rememberRecentMedia(savedUri, displayName(savedUri), "image/jpeg", bitmap)
                        bitmap.recycle()
                        temp.delete()
                        notifyJs("onNativePhotoSaved", savedUri.toString())
                    } catch (error: Throwable) {
                        temp.delete()
                        notifyJs("onNativeError", "Photo processing failed: ${error.message ?: "unknown error"}")
                    }
                }
            }
            override fun onError(exception: ImageCaptureException) {
                temp.delete()
                notifyJs("onNativeError", "Photo capture failed: ${exception.message ?: "unknown error"}")
            }
        })
    }

    private fun applyNtsc(original: Bitmap, flags: Int, tapeSpeed: Int, strength: Float): Bitmap {
        val scaled = if (original.width > 1920) {
            Bitmap.createScaledBitmap(original, 1920, (original.height * 1920f / original.width).toInt(), true)
        } else original
        val pixels = IntArray(scaled.width * scaled.height)
        scaled.getPixels(pixels, 0, scaled.width, 0, 0, scaled.width, scaled.height)
        val rgba = ByteArray(pixels.size * 4)
        var p = 0
        for (color in pixels) {
            rgba[p++] = Color.red(color).toByte()
            rgba[p++] = Color.green(color).toByte()
            rgba[p++] = Color.blue(color).toByte()
            rgba[p++] = 0xFF.toByte()
        }
        val processed = NativeNtsc.processRgba(rgba, scaled.width, scaled.height, 0, flags, tapeSpeed, strength)
            ?: throw IllegalStateException("NTSC engine returned no frame")
        if (processed.size != rgba.size) throw IllegalStateException("NTSC engine returned an incomplete frame")
        val outputPixels = IntArray(pixels.size)
        p = 0
        for (i in outputPixels.indices) {
            val r = processed[p++].toInt() and 0xFF
            val g = processed[p++].toInt() and 0xFF
            val b = processed[p++].toInt() and 0xFF
            p++
            outputPixels[i] = Color.rgb(r, g, b)
        }
        val filtered = Bitmap.createBitmap(outputPixels, scaled.width, scaled.height, Bitmap.Config.ARGB_8888)
        if (scaled !== original) {
            val full = Bitmap.createScaledBitmap(filtered, original.width, original.height, true)
            filtered.recycle()
            scaled.recycle()
            return full
        }
        return filtered
    }

    private fun drawOsd(bitmap: Bitmap, style: Int, includeDate: Boolean) {
        renderOsd(Canvas(bitmap), bitmap.width, bitmap.height, style, includeDate, false, 0L, Date())
    }

    /**
     * Camcorder OSD, laid out like the reference footage (proportions are fractions of the frame):
     * tape + battery icon and TBC top-left, tape speed + counter top-right,
     * date and time bottom-right with the year fixed to '89. Bold white text with a thin black outline.
     */
    private fun renderOsd(
        canvas: Canvas, width: Int, height: Int, style: Int, includeDate: Boolean,
        recording: Boolean, elapsedSec: Long, now: Date
    ) {
        if (width <= 0 || height <= 0) return
        val h = height.toFloat()
        val textSize = h * 0.12f
        val capH = textSize * 0.40f
        val marginX = min(width * 0.10f, h * 0.14f)
        val right = width - marginX
        val outline = max(1f, h * 0.0045f)
        val boldStroke = textSize * 0.03f
        val line1 = h * 0.162f
        val line2 = h * 0.231f
        val dateY = h * 0.835f
        val timeY = h * 0.903f
        val white = Color.WHITE
        val green = Color.rgb(170, 238, 160)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = realVhsTypeface
            this.textSize = textSize
            letterSpacing = 0.04f
            strokeJoin = Paint.Join.ROUND
        }

        fun text(str: String, x: Float, y: Float, align: Paint.Align, fill: Int) {
            paint.textAlign = align
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = outline * 2f + boldStroke
            paint.color = Color.BLACK
            canvas.drawText(str, x, y, paint)
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = boldStroke
            paint.color = fill
            canvas.drawText(str, x, y, paint)
        }

        fun rectShape(l: Float, t: Float, r: Float, b: Float, filled: Boolean, line: Float) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = line + outline * 2f
            paint.color = Color.BLACK
            canvas.drawRect(l, t, r, b, paint)
            paint.color = white
            if (filled) {
                paint.style = Paint.Style.FILL
                canvas.drawRect(l, t, r, b, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = line
            canvas.drawRect(l, t, r, b, paint)
        }

        if (style == 1) {
            // cassette icon
            val tapeL = marginX
            val tapeT = h * 0.123f
            val tapeW = h * 0.069f
            val tapeH = h * 0.041f
            rectShape(tapeL, tapeT, tapeL + tapeW, tapeT + tapeH, true, h * 0.004f)
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            val reel = tapeH * 0.23f
            canvas.drawCircle(tapeL + tapeW * 0.30f, tapeT + tapeH * 0.52f, reel, paint)
            canvas.drawCircle(tapeL + tapeW * 0.70f, tapeT + tapeH * 0.52f, reel, paint)

            // battery icon: nub on the left, three segments filled from the right
            val batL = tapeL + tapeW + h * 0.022f
            val batT = h * 0.124f
            val batW = h * 0.086f
            val batH = h * 0.040f
            val line = h * 0.005f
            rectShape(batL - h * 0.009f, batT + batH * 0.30f, batL, batT + batH * 0.70f, true, h * 0.002f)
            rectShape(batL, batT, batL + batW, batT + batH, false, line)
            val level = osdBatteryPercent
            val filled = if (level in 0..100) ((level + 32) / 33).coerceIn(0, 3) else 2
            val inset = line * 1.7f
            val gap = h * 0.004f
            val segW = (batW - inset * 2f - gap * 2f) / 3f
            paint.style = Paint.Style.FILL
            paint.color = white
            for (i in 0 until filled) {
                val segRight = batL + batW - inset - i * (segW + gap)
                canvas.drawRect(segRight - segW, batT + inset, segRight, batT + batH - inset, paint)
            }

            text("TBC", marginX, line2, Paint.Align.LEFT, green)
            text(if (recording) "SP" else "LP", right, line1, Paint.Align.RIGHT, white)
            val hours = elapsedSec / 3600L
            val minutes = (elapsedSec % 3600L) / 60L
            val seconds = elapsedSec % 60L
            text(String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds), right, line2, Paint.Align.RIGHT, white)
        } else {
            val y = h * 0.31f
            text("W", marginX, y, Paint.Align.LEFT, white)
            val left = marginX + textSize * 0.9f
            val rightEnd = width * 0.47f
            val lineY = y - capH * 0.5f
            val cx = left + (rightEnd - left) * 0.58f
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = h * 0.010f + outline * 2f
            paint.color = Color.BLACK
            canvas.drawLine(left, lineY, rightEnd, lineY, paint)
            paint.strokeWidth = h * 0.010f
            paint.color = white
            canvas.drawLine(left, lineY, rightEnd, lineY, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            canvas.drawCircle(cx, lineY, h * 0.020f + outline, paint)
            paint.color = white
            canvas.drawCircle(cx, lineY, h * 0.020f, paint)
            paint.strokeCap = Paint.Cap.BUTT
            text("T", rightEnd + textSize * 0.45f, y, Paint.Align.LEFT, white)
        }

        if (includeDate) {
            val month = SimpleDateFormat("MMM", Locale.US).format(now).uppercase(Locale.US)
            val day = SimpleDateFormat("d", Locale.US).format(now).toInt()
            val hour12 = SimpleDateFormat("h", Locale.US).format(now).toInt()
            val minute = SimpleDateFormat("mm", Locale.US).format(now)
            val ampm = SimpleDateFormat("a", Locale.US).format(now).uppercase(Locale.US)

            // "DEC  3 '89": the font has no apostrophe glyph, so the tick is drawn as a slanted bar.
            val year = "89"
            paint.textAlign = Paint.Align.LEFT
            paint.style = Paint.Style.FILL
            val yearW = paint.measureText(year)
            val apoW = textSize * 0.22f
            val spaceW = textSize * 0.26f
            val yearX = right - yearW
            text(year, yearX, dateY, Paint.Align.LEFT, white)
            val apoH = capH * 0.46f
            val apoTh = textSize * 0.075f
            val skew = apoH * 0.38f
            val apoX = yearX - apoW * 0.70f
            val apoTop = dateY - capH
            val apo = android.graphics.Path().apply {
                moveTo(apoX + skew, apoTop)
                lineTo(apoX + skew + apoTh, apoTop)
                lineTo(apoX + apoTh, apoTop + apoH)
                lineTo(apoX, apoTop + apoH)
                close()
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = outline * 2f
            paint.color = Color.BLACK
            canvas.drawPath(apo, paint)
            paint.style = Paint.Style.FILL
            paint.color = white
            canvas.drawPath(apo, paint)
            text(String.format(Locale.US, "%s %2d", month, day), yearX - apoW - spaceW, dateY, Paint.Align.RIGHT, white)
            text(String.format(Locale.US, "%s %2d:%s", ampm, hour12, minute), right, timeY, Paint.Align.RIGHT, white)
        }
    }

    private fun savePhoto(bitmap: Bitmap): Uri {
        val name = "NTSC_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/NTSC Camera")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create photo in MediaStore")
            contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                ?: throw IllegalStateException("Could not open image destination")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            return uri
        } else {
            val directory = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val file = File(directory, name)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
            return Uri.fromFile(file)
        }
    }

    private fun startVideo(index: Int) {
        if (activeRecording != null) return
        qualityIndex = index.coerceIn(0, 2)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        else beginRecording(withAudio = true)
    }

    private fun beginRecording(withAudio: Boolean) {
        val capture = videoCapture ?: run { notifyJs("onNativeError", "Video recorder is not ready"); return }
        try {
            val name = "NTSC_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/NTSC Camera")
            }
            val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(values).build()
            var pending = capture.output.prepareRecording(this, output)
            if (withAudio && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                pending = pending.withAudioEnabled()
            activeRecording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        videoRecording = true
                        videoRecordingStartedAt = SystemClock.elapsedRealtime()
                        notifyJs("onNativeRecordingStarted", if (withAudio) "audio" else "silent")
                    }
                    is VideoRecordEvent.Finalize -> {
                        videoRecording = false
                        activeRecording = null
                        if (event.hasError()) notifyJs("onNativeError", "Video recording failed: ${event.error}")
                        else {
                            val savedUri = event.outputResults.outputUri
                            if (savedUri != Uri.EMPTY) rememberRecentMedia(savedUri, displayName(savedUri), "video/mp4", null)
                            notifyJs("onNativeRecordingFinished", savedUri.toString())
                        }
                    }
                }
            }
        } catch (error: Exception) {
            notifyJs("onNativeError", "Could not start video: ${error.message ?: "unknown error"}")
        }
    }

    private fun stopVideo() { activeRecording?.stop() }

    private fun batteryPercent(): Int {
        return try {
            val manager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            val property = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (property in 0..100) property else {
                @Suppress("DEPRECATION")
                val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
                if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else -1
            }
        } catch (_: Exception) { -1 }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index) ?: "NTSC media"
                }
            }
        } catch (_: Exception) {}
        return uri.lastPathSegment?.substringAfterLast('/') ?: "NTSC media"
    }

    private fun rememberRecentMedia(uri: Uri, title: String, mimeType: String, sourceBitmap: Bitmap?) {
        try {
            val thumbnail = try {
                if (sourceBitmap != null) {
                    val targetWidth = 200
                    val targetHeight = max(1, sourceBitmap.height * targetWidth / sourceBitmap.width)
                    Bitmap.createScaledBitmap(sourceBitmap, targetWidth, targetHeight, true)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(uri, Size(200, 150), null)
                } else null
            } catch (error: Exception) {
                Log.w("NTSC-Camera", "Album thumbnail unavailable", error)
                null
            }
            val thumbnail64 = thumbnail?.let { bitmap ->
                val output = ByteArrayOutputStream()
                bitmap.compress(Bitmap.CompressFormat.JPEG, 72, output)
                if (bitmap !== sourceBitmap) bitmap.recycle()
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            } ?: ""
            val entry = JSONObject()
                .put("uri", uri.toString())
                .put("title", title)
                .put("mime", mimeType)
                .put("date", System.currentTimeMillis())
                .put("thumbnail", thumbnail64)
            val old = JSONArray(recentMediaPrefs.getString("items", "[]") ?: "[]")
            val updated = JSONArray()
            updated.put(entry)
            var count = 1
            for (index in 0 until old.length()) {
                val previous = old.optJSONObject(index) ?: continue
                if (previous.optString("uri") == uri.toString()) continue
                if (count >= 24) break
                updated.put(previous)
                count++
            }
            recentMediaPrefs.edit().putString("items", updated.toString()).apply()
            notifyJs("onNativeAlbumChanged", "updated")
        } catch (error: Throwable) {
            Log.e("NTSC-Camera", "Unable to store album entry", error)
        }
    }

    private fun recentMediaJson(): String {
        val value = recentMediaPrefs.getString("items", "[]") ?: "[]"
        return if (value.startsWith("[")) value else "[]"
    }

    private fun openRecentMedia(uriText: String, mimeType: String): Boolean {
        return try {
            val uri = Uri.parse(uriText)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mimeType)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(intent, "Open media"))
            true
        } catch (error: Throwable) {
            notifyJs("onNativeError", "Cannot open media: " + (error.message ?: "no compatible app"))
            false
        }
    }

    private fun safeUi(actionName: String, action: () -> Unit) {
        try {
            runOnUiThread {
                try { action() }
                catch (error: Throwable) {
                    Log.e("NTSC-Camera", actionName + " failed", error)
                    notifyJs("onNativeError", actionName + " failed: " + (error.message ?: "unsupported"))
                }
            }
        } catch (error: Throwable) {
            Log.e("NTSC-Camera", actionName + " dispatch failed", error)
            notifyJs("onNativeError", actionName + " failed: " + (error.message ?: "unsupported"))
        }
    }

    inner class AndroidCameraBridge {
        @JavascriptInterface fun getBatteryPercent(): Int = batteryPercent().also { osdBatteryPercent = it }
        @JavascriptInterface fun getRecentMediaJson(): String = recentMediaJson()
        @JavascriptInterface fun openMedia(uri: String, mime: String): Boolean {
            safeUi("Open media") { openRecentMedia(uri, mime) }
            return true
        }

        @JavascriptInterface fun setPreviewBounds(x: Float, y: Float, width: Float, height: Float) {
            safeUi("Preview layout") { updatePreviewBounds(x, y, width, height) }
        }
        @JavascriptInterface fun setZoom(value: Float) { safeUi("Zoom") { setZoom(value) } }
        @JavascriptInterface fun switchCamera() { safeUi("Camera switch") { switchCamera() } }
        @JavascriptInterface fun setNightVision(enabled: Boolean) { safeUi("Night vision") { setNightVision(enabled) } }
        @JavascriptInterface fun setFisheye(enabled: Boolean): Boolean {
            if (enabled && (fisheyeCandidate == null || lensFacing != CameraSelector.LENS_FACING_BACK)) return false
            safeUi("Fisheye") { setFisheye(enabled) }
            return true
        }
        @JavascriptInterface fun setAspectRatio(ratio: String) { safeUi("Aspect ratio") { setAspect(ratio) } }
        @JavascriptInterface fun setVideoQuality(index: Int) { safeUi("Video quality") { setQuality(index) } }

        @JavascriptInterface fun setOsdSettings(enabled: Boolean, style: Int, includeDate: Boolean) {
            updateOutputOsd(enabled, style, includeDate)
        }
        @JavascriptInterface fun setNtscSettings(enabled: Boolean, strength: Int, vhsPreset: Boolean) {
            updateRealtimeNtsc(enabled, strength, vhsPreset)
        }

        @JavascriptInterface fun takePhoto(flags: Int, tapeSpeed: Int, strength: Float, useOsd: Boolean, osdStyle: Int, useDate: Boolean) {
            safeUi("Photo capture") { takePhoto(flags, tapeSpeed, strength, useOsd, osdStyle, useDate) }
        }
        @JavascriptInterface fun startRecording(index: Int) { safeUi("Video recording") { startVideo(index) } }
        @JavascriptInterface fun stopRecording() { safeUi("Stop recording") { stopVideo() } }
    }

    override fun onDestroy() {
        activeRecording?.stop()
        cameraProvider?.unbindAll()
        releaseVideoOsdEffect()
        cameraExecutor.shutdown()
        if (::webView.isInitialized) {
            webView.removeJavascriptInterface("AndroidCameraBridge")
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        }
        super.onDestroy()
    }
}
