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
    private var capturePhotoMode = true
    private var pendingCapturePhotoMode: Boolean? = null
    @Volatile private var photoCaptureInProgress = false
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
    @Volatile private var ntscRealtimeTuning = floatArrayOf(0.42f, 0.30f, 0.35f, 0.15f, 0.45f, 0.45f, 0.50f, 0.45f, 0.50f, 0.55f, 0.55f, 0.55f, 0.12f, 0.20f)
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
                val effect = if (capturePhotoMode) ensurePreviewOsdEffect() else ensureVideoOsdEffect()
                val groupBuilder = UseCaseGroup.Builder().addUseCase(preview)
                if (capturePhotoMode) groupBuilder.addUseCase(stillUseCase) else groupBuilder.addUseCase(videoUseCase)
                val group = groupBuilder.addEffect(effect).build()
                bound = provider.bindToLifecycle(this, selector, group)
                imageCapture = if (capturePhotoMode) stillUseCase else null
                videoCapture = if (capturePhotoMode) null else videoUseCase
            } catch (effectError: Throwable) {
                releaseVideoOsdEffect()
                provider.unbindAll()
                try {
                    bound = if (capturePhotoMode)
                        provider.bindToLifecycle(this, selector, preview, stillUseCase)
                    else
                        provider.bindToLifecycle(this, selector, preview, videoUseCase)
                    imageCapture = if (capturePhotoMode) stillUseCase else null
                    videoCapture = if (capturePhotoMode) null else videoUseCase
                } catch (bindError: Throwable) {
                    provider.unbindAll()
                    try {
                        bound = if (capturePhotoMode) provider.bindToLifecycle(this, selector, stillUseCase)
                        else provider.bindToLifecycle(this, selector, videoUseCase)
                        imageCapture = if (capturePhotoMode) stillUseCase else null
                        videoCapture = if (capturePhotoMode) null else videoUseCase
                        notifyJs("onNativeError", if (capturePhotoMode)
                            "Preview unavailable; photo capture is ready"
                        else "Preview unavailable; video recording is ready")
                    } catch (singleUseCaseError: Throwable) {
                        provider.unbindAll()
                        imageCapture = null
                        videoCapture = null
                        bound = provider.bindToLifecycle(this, selector, preview)
                        notifyJs("onNativeError", if (capturePhotoMode)
                            "Photo use case failed: ${singleUseCaseError.message ?: bindError.message ?: "unsupported"}"
                        else "Video use case failed: ${singleUseCaseError.message ?: bindError.message ?: "unsupported"}")
                    }
                }
            }
            val activeCamera = bound ?: throw IllegalStateException("Camera bind returned no camera")
            camera = activeCamera
            previewView.visibility = View.VISIBLE
            maxZoom = resolveMaxZoom(activeCamera)
            outputZoomRatio = 1f
            zoomBarVisible = false
            zoomHideHandler.removeCallbacks(hideZoomBarRunnable)
            activeCamera.cameraControl.setZoomRatio(1f)
            activeCamera.cameraInfo.zoomState.observe(this) { zoom ->
                if (zoom != null) {
                    val camera2Max = resolveMaxZoom(activeCamera)
                    maxZoom = min(24f, max(1f, max(zoom.maxZoomRatio, camera2Max)))
                    notifyJs("onNativeZoomInfo", "${maxZoom},${zoom.zoomRatio}")
                }
            }
            val flashAvailable = cameraHasFlash(activeCamera)
            if (!flashAvailable) flashEnabled = false
            else if (flashEnabled) {
                try {
                    val torchFuture = activeCamera.cameraControl.enableTorch(true)
                    if (torchFuture != null) {
                        torchFuture.addListener({
                            try { torchFuture.get() }
                            catch (error: Throwable) {
                                flashEnabled = false
                                notifyJs("onNativeFlashChanged", "false")
                                Log.w("NTSC-Camera", "Restoring torch after camera bind failed", error)
                            }
                        }, ContextCompat.getMainExecutor(this))
                    }
                } catch (error: Throwable) {
                    flashEnabled = false
                    Log.w("NTSC-Camera", "Restoring torch after camera bind failed", error)
                }
            }
            notifyJs("onNativeFlashChanged", flashEnabled.toString())
            notifyJs("onNativeFlashAvailability", flashAvailable.toString())
            notifyJs("onNativeZoomInfo", "${maxZoom},1.0")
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

    private fun cameraHasFlash(target: Camera?): Boolean {
        if (target == null) return false
        if (target.cameraInfo.hasFlashUnit()) return true
        return try {
            val id = Camera2CameraInfo.from(target.cameraInfo).cameraId
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        } catch (_: Throwable) { false }
    }

    private fun resolveMaxZoom(target: Camera?): Float {
        if (target == null) return 1f
        val cameraXMax = target.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f
        if (cameraXMax > 1.01f) return min(24f, cameraXMax)
        return try {
            val id = Camera2CameraInfo.from(target.cameraInfo).cameraId
            val characteristics = cameraManager.getCameraCharacteristics(id)
            val active = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val crop = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f
            val cropBased = if (active != null && active.width() > 0) crop else 1f
            min(24f, max(1f, cropBased))
        } catch (_: Throwable) { 1f }
    }

    private fun sendCameraInfo() {
        val infos = cameraProvider?.availableCameraInfos.orEmpty()
        val rear = infos.count { it.lensFacing == CameraSelector.LENS_FACING_BACK }
        val front = infos.count { it.lensFacing == CameraSelector.LENS_FACING_FRONT }
        val available = fisheyeCandidate != null
        notifyJs("onNativeCameraInfo", "${rear},${front},${available},${String.format(Locale.US, "%.2f", fisheyeEquivalent)}")
        val selectedInfo = infos.firstOrNull { info ->
            if (fisheyeEnabled && fisheyeCandidate != null)
                Camera2CameraInfo.from(info).cameraId == fisheyeCandidate!!.logicalId
            else info.lensFacing == lensFacing
        }
        val supported = try {
            selectedInfo?.let { Recorder.getVideoCapabilities(it).getSupportedQualities(DynamicRange.SDR) }.orEmpty()
        } catch (_: Throwable) { emptyList() }
        val qualityFlags = if (supported.isEmpty()) "true,true,true" else
            "${Quality.SD in supported},${Quality.HD in supported},${Quality.FHD in supported}"
        notifyJs("onNativeQualityInfo", "$qualityFlags,$qualityIndex")
        notifyJs("onNativeFlashChanged", flashEnabled.toString())
        notifyJs("onNativeFlashAvailability", cameraHasFlash(camera).toString())
        notifyJs("onNativeZoomInfo", "${maxZoom},${camera?.cameraInfo?.zoomState?.value?.zoomRatio ?: 1f}")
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
        val current = camera
        val control = current?.cameraControl ?: run {
            notifyJs("onNativeError", "Camera is not ready for zoom")
            return
        }
        val cameraXMax = current.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f
        val camera2Max = resolveMaxZoom(current)
        maxZoom = min(24f, max(1f, max(cameraXMax, camera2Max)))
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
        try { camera?.cameraControl?.enableTorch(false) } catch (_: Throwable) {}
        flashEnabled = false
        if (fisheyeEnabled) fisheyeEnabled = false
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
        bindCamera()
        val requiredUseCaseReady = if (capturePhotoMode) imageCapture != null else videoCapture != null
        if (camera == null || !requiredUseCaseReady) {
            lensFacing = previous
            fisheyeEnabled = previousFisheye
            bindCamera()
            notifyJs("onNativeError", "Camera switch failed; previous working camera restored")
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
        val current = camera ?: run {
            notifyJs("onNativeFlashChanged", "false")
            notifyJs("onNativeError", "Camera is not ready for flash")
            return
        }
        if (!cameraHasFlash(current)) {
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
    private fun setCaptureMode(photoMode: Boolean) {
        if (capturePhotoMode == photoMode && pendingCapturePhotoMode == null) return
        if (activeRecording != null) {
            pendingCapturePhotoMode = photoMode
            stopVideo()
            return
        }
        pendingCapturePhotoMode = null
        capturePhotoMode = photoMode
        bindCamera()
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
    private fun createVhsEffect(targets: Int): CameraEffect {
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
            targets,
            processor.executor,
            processor,
            androidx.core.util.Consumer { t: Throwable ->
                notifyJs("onNativeError", "VHS effect failed: ${t.message ?: t.javaClass.simpleName}")
            }
        ) {}
    }

    private fun ensureVideoOsdEffect(): CameraEffect =
        createVhsEffect(CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE)

    private fun ensurePreviewOsdEffect(): CameraEffect =
        createVhsEffect(CameraEffect.PREVIEW)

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
        k = k * 31L + (if (zoomBarVisible) 1L else 0L)
        k = k * 101L + (outputZoomRatio * 100f).toInt().toLong()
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
        headSwitching: Int, ringing: Int, chromaSmear: Int, edgeWave: Int,
        brightness: Int, contrast: Int, saturation: Int, scanlines: Int, vignette: Int, rgbShift: Int
    ) {
        ntscRealtimeEnabled = enabled
        ntscRealtimeStrength = strength.coerceIn(0, 100)
        ntscRealtimePreset = preset.coerceIn(0, 2)
        ntscRealtimeTuning = intArrayOf(
            tracking, compositeNoise, chromaNoise, snow, headSwitching, ringing, chromaSmear, edgeWave,
            brightness, contrast, saturation, scanlines, vignette, rgbShift
        ).map { it.coerceIn(0, 100) / 100f }.toFloatArray()
    }

    private fun takePhoto(flags: Int, tapeSpeed: Int, strength: Float, useOsd: Boolean, osdStyle: Int, useDate: Boolean) {
        if (photoCaptureInProgress) {
            notifyJs("onNativeError", "Photo capture is already processing")
            return
        }
        if (activeRecording != null) {
            notifyJs("onNativeError", "Stop recording before taking a photo")
            return
        }
        if (imageCapture == null) {
            capturePhotoMode = true
            pendingCapturePhotoMode = null
            bindCamera()
        }
        val capture = imageCapture ?: run {
            notifyJs("onNativeError", "Photo camera is unavailable. Try switching to PHOTO mode again.")
            return
        }
        photoCaptureInProgress = true
        val temp = try { File.createTempFile("ntsc_photo_", ".jpg", cacheDir) }
        catch (error: Throwable) {
            photoCaptureInProgress = false
            notifyJs("onNativeError", "Cannot create temporary photo: ${error.message ?: "storage error"}")
            return
        }
        val options = ImageCapture.OutputFileOptions.Builder(temp).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                cameraExecutor.execute {
                    try {
                        val decodeOptions = BitmapFactory.Options().apply { inMutable = true }
                        var bitmap = BitmapFactory.decodeFile(temp.absolutePath, decodeOptions) ?: throw IllegalStateException("Photo decode failed")
                        if (nightVisionEnabled) applyNightVision(bitmap)
                        // OSD first, so the NTSC pass smears it like real tape.
                        if (useOsd) drawOsd(bitmap, osdStyle, useDate)
                        if (flags != 0) bitmap = applyNtsc(bitmap, flags, tapeSpeed, strength, ntscRealtimeTuning)
                        bitmap = applyPhotoLook(bitmap, ntscRealtimeTuning)
                        val savedUri = savePhoto(bitmap)
                        rememberRecentMedia(savedUri, displayName(savedUri), "image/jpeg", bitmap)
                        bitmap.recycle()
                        temp.delete()
                        photoCaptureInProgress = false
                        notifyJs("onNativePhotoSaved", savedUri.toString())
                    } catch (error: Throwable) {
                        temp.delete()
                        photoCaptureInProgress = false
                        notifyJs("onNativeError", "Photo processing failed: ${error.message ?: "unknown error"}")
                    }
                }
            }
            override fun onError(exception: ImageCaptureException) {
                temp.delete()
                photoCaptureInProgress = false
                notifyJs("onNativeError", "Photo capture failed: ${exception.message ?: "unknown error"}")
            }
        })
    }

    private fun applyNightVision(bitmap: Bitmap) {
        // Limit per-pixel work and temporary arrays on high-megapixel sensors.
        val working = if (bitmap.width > 1920) {
            Bitmap.createScaledBitmap(bitmap, 1920, max(1, bitmap.height * 1920 / bitmap.width), true)
        } else bitmap
        val width = working.width
        val height = working.height
        val pixels = IntArray(width * height)
        working.getPixels(pixels, 0, width, 0, 0, width, height)
        for (i in pixels.indices) {
            val c = pixels[i]
            val y = (Color.red(c) * 0.299f + Color.green(c) * 0.587f + Color.blue(c) * 0.114f) / 255f
            val enhanced = (kotlin.math.sqrt(y) * 255f).toInt().coerceIn(0, 255)
            pixels[i] = Color.rgb((enhanced * 0.24f).toInt(), enhanced, (enhanced * 0.16f).toInt())
        }
        working.setPixels(pixels, 0, width, 0, 0, width, height)
        if (working !== bitmap) {
            val full = Bitmap.createScaledBitmap(working, bitmap.width, bitmap.height, true)
            working.recycle()
            bitmap.recycle()
            // Copy pixels back into the capture bitmap so the caller retains the same object.
            Canvas(bitmap).drawBitmap(full, 0f, 0f, null)
            full.recycle()
        }
    }

    /** Additional live-look controls are also applied to still photos. */
    private fun applyPhotoLook(bitmap: Bitmap, settings: FloatArray): Bitmap {
        val brightness = ((settings.getOrNull(8) ?: 0.5f) - 0.5f) * 0.55f
        val contrast = 0.55f + (settings.getOrNull(9) ?: 0.5f) * 0.90f
        val saturation = (settings.getOrNull(10) ?: 0.5f) * 2f
        val scanlines = (settings.getOrNull(11) ?: 0f) * 0.20f
        val vignette = (settings.getOrNull(12) ?: 0f) * 0.70f
        val shift = ((settings.getOrNull(13) ?: 0f) * 5f).toInt()
        if (kotlin.math.abs(brightness) < 0.001f && kotlin.math.abs(contrast - 1f) < 0.01f &&
            kotlin.math.abs(saturation - 1f) < 0.01f && scanlines < 0.001f && vignette < 0.001f && shift == 0) return bitmap
        val working = if (bitmap.width > 1920) {
            Bitmap.createScaledBitmap(bitmap, 1920, max(1, bitmap.height * 1920 / bitmap.width), true)
        } else bitmap
        val width = working.width
        val height = working.height
        val source = IntArray(width * height)
        val output = IntArray(source.size)
        working.getPixels(source, 0, width, 0, 0, width, height)
        for (y in 0 until height) {
            val scan = if (y % 2 == 1) 1f - scanlines else 1f
            for (x in 0 until width) {
                val index = y * width + x
                val redX = (x + shift).coerceIn(0, width - 1)
                val blueX = (x - shift).coerceIn(0, width - 1)
                val original = source[index]
                var r = Color.red(source[y * width + redX]).toFloat() / 255f
                var g = Color.green(original).toFloat() / 255f
                var b = Color.blue(source[y * width + blueX]).toFloat() / 255f
                val luma = r * 0.299f + g * 0.587f + b * 0.114f
                r = luma + (r - luma) * saturation
                g = luma + (g - luma) * saturation
                b = luma + (b - luma) * saturation
                r = ((r - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f) * scan
                g = ((g - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f) * scan
                b = ((b - 0.5f) * contrast + 0.5f + brightness).coerceIn(0f, 1f) * scan
                val nx = (x.toFloat() / max(1, width - 1) - 0.5f) * 2f
                val ny = (y.toFloat() / max(1, height - 1) - 0.5f) * 2f
                val edge = (nx * nx + ny * ny).coerceIn(0f, 1f)
                val shade = 1f - vignette * edge * 0.65f
                output[index] = Color.rgb((r * shade * 255f).toInt().coerceIn(0,255),
                    (g * shade * 255f).toInt().coerceIn(0,255), (b * shade * 255f).toInt().coerceIn(0,255))
            }
        }
        working.setPixels(output, 0, width, 0, 0, width, height)
        if (working !== bitmap) {
            val full = Bitmap.createScaledBitmap(working, bitmap.width, bitmap.height, true)
            working.recycle()
            bitmap.recycle()
            return full
        }
        return working
    }

    private fun applyNtsc(original: Bitmap, flags: Int, tapeSpeed: Int, strength: Float, tuning: FloatArray): Bitmap {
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
        val processed = NativeNtsc.processRgba(rgba, scaled.width, scaled.height, 0, flags, tapeSpeed, strength, tuning)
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
        val w = width.toFloat()
        val h = height.toFloat()
        val left = w * 0.103f
        val right = w * 0.897f
        val textSize = h * 0.076f
        val capHeight = textSize * 0.68f
        val outline = max(0.6f, h * 0.0013f)
        val boldStroke = max(0.3f, h * 0.0008f)
        val white = Color.WHITE
        val green = Color.rgb(143, 232, 143)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = realVhsTypeface
            this.textSize = textSize
            letterSpacing = 0f
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        fun text(value: String, x: Float, y: Float, align: Paint.Align, color: Int = white) {
            paint.textAlign = align
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = outline * 2f + boldStroke
            paint.color = Color.BLACK
            canvas.drawText(value, x, y, paint)
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = boldStroke
            paint.color = color
            canvas.drawText(value, x, y, paint)
        }

        fun outlinedRect(l: Float, t: Float, r: Float, b: Float, filled: Boolean, stroke: Float) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke + outline * 2f
            paint.color = Color.BLACK
            canvas.drawRect(l, t, r, b, paint)
            if (filled) {
                paint.style = Paint.Style.FILL
                paint.color = white
                canvas.drawRect(l, t, r, b, paint)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.color = white
            canvas.drawRect(l, t, r, b, paint)
        }

        if (style == 1) {
            // Cassette, 4.7% W by 3.8% H.
            val cassetteX = left
            val cassetteY = h * 0.129f
            val cassetteW = w * 0.047f
            val cassetteH = h * 0.038f
            outlinedRect(cassetteX, cassetteY, cassetteX + cassetteW, cassetteY + cassetteH, true, h * 0.0015f)
            paint.style = Paint.Style.FILL
            paint.color = Color.BLACK
            val reelRadius = cassetteH * 0.22f
            canvas.drawCircle(cassetteX + cassetteW * 0.30f, cassetteY + cassetteH * 0.52f, reelRadius, paint)
            canvas.drawCircle(cassetteX + cassetteW * 0.70f, cassetteY + cassetteH * 0.52f, reelRadius, paint)

            // Battery terminal is on the left; cells are filled from right to left.
            val batteryX = cassetteX + cassetteW + w * 0.020f
            val batteryY = cassetteY
            val batteryW = w * 0.060f
            val batteryH = h * 0.038f
            val border = h * 0.0014f
            outlinedRect(batteryX, batteryY, batteryX + batteryW, batteryY + batteryH, false, border)
            val nubW = w * 0.006f
            val nubH = batteryH * 0.40f
            paint.style = Paint.Style.FILL
            paint.color = white
            canvas.drawRect(batteryX - nubW, batteryY + batteryH * 0.30f, batteryX, batteryY + batteryH * 0.70f, paint)

            val inset = border * 1.7f
            val gap = w * 0.0022f
            val cellW = (batteryW - inset * 2f - gap * 2f) / 3f
            val cellH = batteryH - inset * 2f
            val level = osdBatteryPercent
            val cells = if (level in 0..100) ((level + 32) / 33).coerceIn(0, 3) else 0
            for (index in 0 until cells) {
                val cellIndex = 2 - index
                val x = batteryX + inset + cellIndex * (cellW + gap)
                canvas.drawRect(x, batteryY + inset, x + cellW, batteryY + inset + cellH, paint)
            }

            text("TBC", left, h * 0.233f, Paint.Align.LEFT, green)
            text(if (recording) "SP" else "LP", right, h * 0.167f, Paint.Align.RIGHT)
            val hours = elapsedSec / 3600L
            val minutes = (elapsedSec % 3600L) / 60L
            val seconds = elapsedSec % 60L
            text(String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds), right, h * 0.238f, Paint.Align.RIGHT)
        }

        // OSD 2 keeps its W/T zoom indicator visible; OSD 1 shows it only while zooming.
        if (zoomBarVisible || style == 2) {
            val baseline = h * 0.296f
            text("W", left, baseline, Paint.Align.LEFT)
            paint.textSize = textSize
            paint.textAlign = Paint.Align.LEFT
            val boxX = left + paint.measureText("W") + w * 0.014f
            val boxW = w * 0.125f
            val boxH = h * 0.035f
            val boxY = baseline - capHeight * 0.78f
            outlinedRect(boxX, boxY, boxX + boxW, boxY + boxH, false, h * 0.0013f)
            val ratioMax = max(1f, maxZoom)
            val progress = if (ratioMax <= 1f) 0f else ((outputZoomRatio - 1f) / (ratioMax - 1f)).coerceIn(0f, 1f)
            val thumb = w * 0.025f
            val leftCenter = boxX + thumb * 0.5f
            val rightCenter = boxX + boxW - thumb * 0.5f
            val centerX = leftCenter + (rightCenter - leftCenter) * progress
            paint.style = Paint.Style.FILL
            paint.color = white
            canvas.drawRect(centerX - thumb * 0.5f, boxY + (boxH - thumb) * 0.5f,
                centerX + thumb * 0.5f, boxY + (boxH + thumb) * 0.5f, paint)
            text("T", boxX + boxW + w * 0.012f, baseline, Paint.Align.LEFT)
        }

        if (includeDate) {
            val month = SimpleDateFormat("MMM", Locale.US).format(now).uppercase(Locale.US)
            val day = SimpleDateFormat("d", Locale.US).format(now).toInt()
            val hour12 = SimpleDateFormat("h", Locale.US).format(now).toInt()
            val minute = SimpleDateFormat("mm", Locale.US).format(now)
            val ampm = SimpleDateFormat("a", Locale.US).format(now).uppercase(Locale.US)
            val dateBaseline = h * 0.833f
            val timeBaseline = h * 0.904f
            val year = "89"
            paint.textAlign = Paint.Align.LEFT
            paint.style = Paint.Style.FILL
            val yearWidth = paint.measureText(year)
            val yearLeft = right - yearWidth
            text(year, right, dateBaseline, Paint.Align.RIGHT)

            // Slanted apostrophe substitute before the fixed 1989 year.
            val apostropheWidth = textSize * 0.19f
            val apostropheHeight = capHeight * 0.48f
            val apostropheThickness = max(0.6f, textSize * 0.065f)
            val apostropheLeft = yearLeft - apostropheWidth
            val apostropheTop = dateBaseline - capHeight * 0.88f
            val apostrophe = android.graphics.Path().apply {
                moveTo(apostropheLeft + apostropheWidth * 0.58f, apostropheTop)
                lineTo(apostropheLeft + apostropheWidth * 0.58f + apostropheThickness, apostropheTop)
                lineTo(apostropheLeft + apostropheThickness, apostropheTop + apostropheHeight)
                lineTo(apostropheLeft, apostropheTop + apostropheHeight)
                close()
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = outline * 2f
            paint.color = Color.BLACK
            canvas.drawPath(apostrophe, paint)
            paint.style = Paint.Style.FILL
            paint.color = white
            canvas.drawPath(apostrophe, paint)

            val dateText = String.format(Locale.US, "%s  %d", month, day)
            text(dateText, apostropheLeft - textSize * 0.24f, dateBaseline, Paint.Align.RIGHT)
            text(String.format(Locale.US, "%s  %d:%s", ampm, hour12, minute), right, timeBaseline, Paint.Align.RIGHT)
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
                        pendingCapturePhotoMode?.let { requestedMode ->
                            pendingCapturePhotoMode = null
                            capturePhotoMode = requestedMode
                            bindCamera()
                        }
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
        @JavascriptInterface fun setFlash(enabled: Boolean) { safeUi("Flash") { setFlash(enabled) } }
        @JavascriptInterface fun setFisheye(enabled: Boolean): Boolean {
            if (enabled && (fisheyeCandidate == null || lensFacing != CameraSelector.LENS_FACING_BACK)) return false
            safeUi("Fisheye") { setFisheye(enabled) }
            return true
        }
        @JavascriptInterface fun setAspectRatio(ratio: String) { safeUi("Aspect ratio") { setAspect(ratio) } }
        @JavascriptInterface fun setVideoQuality(index: Int) { safeUi("Video quality") { setQuality(index) } }
        @JavascriptInterface fun setCaptureMode(photoMode: Boolean) { safeUi("Capture mode") { setCaptureMode(photoMode) } }

        @JavascriptInterface fun setOsdSettings(enabled: Boolean, style: Int, includeDate: Boolean) {
            updateOutputOsd(enabled, style, includeDate)
        }
        @JavascriptInterface fun setNtscSettings(
            enabled: Boolean, strength: Int, preset: Int,
            tracking: Int, compositeNoise: Int, chromaNoise: Int, snow: Int,
            headSwitching: Int, ringing: Int, chromaSmear: Int, edgeWave: Int,
            brightness: Int, contrast: Int, saturation: Int, scanlines: Int, vignette: Int, rgbShift: Int
        ) {
            updateRealtimeNtsc(enabled, strength, preset, tracking, compositeNoise, chromaNoise, snow,
                headSwitching, ringing, chromaSmear, edgeWave, brightness, contrast, saturation, scanlines, vignette, rgbShift)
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
        zoomHideHandler.removeCallbacks(hideZoomBarRunnable)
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
