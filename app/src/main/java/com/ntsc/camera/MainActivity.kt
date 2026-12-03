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
import androidx.camera.effects.OverlayEffect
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

    @Volatile private var outputOsdEnabled = true
    @Volatile private var outputOsdStyle = 1
    @Volatile private var outputDateEnabled = true
    @Volatile private var videoRecording = false
    @Volatile private var videoRecordingStartedAt = 0L
    @Volatile private var osdBatteryPercent = -1
    @Volatile private var outputZoomRatio = 1f
    @Volatile private var ntscRealtimeEnabled = true
    @Volatile private var ntscRealtimeStrength = 55
    @Volatile private var ntscRealtimeVhsPreset = true
    private val overlayFrameNumber = AtomicLong(0L)
    private var overlayThread: HandlerThread? = null
    private var videoOsdEffect: OverlayEffect? = null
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
            val physicalId = if (fisheyeEnabled) fisheyeCandidate?.physicalId else null
            val resolution = resolutionSelector()
            val rotation = previewView.display?.rotation ?: android.view.Surface.ROTATION_0
            val previewBuilder = Preview.Builder().setTargetRotation(rotation).setResolutionSelector(resolution)
            val imageBuilder = ImageCapture.Builder().setTargetRotation(rotation)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(resolution)
            val recorder = Recorder.Builder().setQualitySelector(qualitySelector(qualityIndex)).build()
            val videoBuilder = VideoCapture.Builder(recorder).setTargetRotation(rotation)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !physicalId.isNullOrBlank()) {
                Camera2Interop.Extender(previewBuilder).setPhysicalCameraId(physicalId)
                Camera2Interop.Extender(imageBuilder).setPhysicalCameraId(physicalId)
                Camera2Interop.Extender(videoBuilder).setPhysicalCameraId(physicalId)
            }
            val preview = previewBuilder.build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
            val stillUseCase = imageBuilder.build()
            val videoUseCase = videoBuilder.build()
            imageCapture = stillUseCase
            videoCapture = videoUseCase
            camera = try {
                val group = UseCaseGroup.Builder()
                    .addUseCase(preview)
                    .addUseCase(stillUseCase)
                    .addUseCase(videoUseCase)
                    .addEffect(ensureVideoOsdEffect())
                    .build()
                provider.bindToLifecycle(this, selector, group)
            } catch (effectError: Exception) {
                provider.unbindAll()
                notifyJs("onNativeError", "Video OSD effect unavailable; recording without OSD: ${effectError.message ?: "unsupported"}")
                provider.bindToLifecycle(this, selector, preview, stillUseCase, videoUseCase)
            }
            previewView.visibility = View.VISIBLE
            camera?.cameraControl?.setZoomRatio(1f)
            camera?.cameraInfo?.zoomState?.observe(this) { zoom ->
                if (zoom != null) {
                    maxZoom = min(24f, max(1f, zoom.maxZoomRatio))
                    notifyJs("onNativeZoomInfo", "${maxZoom},${zoom.zoomRatio}")
                }
            }
            updateNightTint()
            sendCameraInfo()
        } catch (error: Exception) {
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
        val q = when (index.coerceIn(0, 2)) { 0 -> Quality.SD; 1 -> Quality.HD; else -> Quality.FHD }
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

    private fun setNightVision(enabled: Boolean) {
        nightVisionEnabled = enabled
        updateNightTint()
        val current = camera
        if (current?.cameraInfo?.hasFlashUnit() == true) {
            try {
                val future = current.cameraControl.enableTorch(enabled)
                future.addListener({
                    try { future.get() }
                    catch (error: Throwable) { Log.w("NTSC-Camera", "Hardware torch unavailable; retaining night tint", error) }
                }, ContextCompat.getMainExecutor(this))
            } catch (error: Throwable) {
                Log.w("NTSC-Camera", "Unable to toggle hardware torch", error)
            }
        }
    }

    private fun updateNightTint() {
        nightTint.setBackgroundColor(Color.rgb(194, 239, 176))
        nightTint.alpha = if (nightVisionEnabled) 0.30f else 0f
        nightTint.visibility = if (nightVisionEnabled) View.VISIBLE else View.GONE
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
        try { videoOsdEffect?.clearOnDrawListener() } catch (_: Throwable) {}
        try { videoOsdEffect?.close() } catch (_: Throwable) {}
        videoOsdEffect = null
        try { overlayThread?.quitSafely() } catch (_: Throwable) {}
        overlayThread = null
    }

    private fun ensureVideoOsdEffect(): OverlayEffect {
        val thread = HandlerThread("NTSC-Video-OSD").apply { start() }
        overlayThread = thread
        val effect = OverlayEffect(
            CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
            4,
            Handler(thread.looper)
        ) { throwable ->
            notifyJs("onNativeError", "Video OSD effect failed: ${throwable.message ?: "unknown error"}")
        }
        effect.setOnDrawListener { frame ->
            val canvas = frame.overlayCanvas
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            if (nightVisionEnabled) canvas.drawColor(Color.argb(58, 192, 239, 176), PorterDuff.Mode.SRC)
            drawRealtimeNtscOverlay(canvas, frame.size.width, frame.size.height)
            if (outputOsdEnabled) drawVideoOsd(canvas, frame.size.width, frame.size.height)
            true
        }
        videoOsdEffect = effect
        return effect
    }

    private fun drawVideoOsd(canvas: Canvas, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        val now = Date()
        val typeface = realVhsTypeface
        val scale = min(width / 640f, height / 480f).coerceAtLeast(0.1f)
        val textSize = max(12f, 42f * scale)
        val margin = min(width * 0.095f, height * 0.145f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            this.typeface = typeface
            setShadowLayer(1.5f * scale, 1f * scale, 1f * scale, Color.BLACK)
            style = Paint.Style.FILL
        }
        if (outputOsdStyle == 1) {
            val topY = margin + textSize
            val cameraWidth = textSize * 1.02f
            val cameraHeight = textSize * 0.68f
            val cameraTop = topY - textSize * 0.78f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, scale)
            canvas.drawRoundRect(margin, cameraTop, margin + cameraWidth, cameraTop + cameraHeight, scale, scale, paint)
            canvas.drawCircle(margin + cameraWidth * 0.52f, cameraTop + cameraHeight * 0.5f, cameraHeight * 0.24f, paint)

            val batteryLeft = margin + cameraWidth + textSize * 0.35f
            val batteryWidth = textSize * 1.5f
            val batteryHeight = textSize * 0.66f
            canvas.drawRect(batteryLeft, topY - batteryHeight, batteryLeft + batteryWidth, topY, paint)
            canvas.drawRect(batteryLeft + batteryWidth, topY - batteryHeight * 0.68f, batteryLeft + batteryWidth + textSize * 0.16f, topY - batteryHeight * 0.32f, paint)
            paint.style = Paint.Style.FILL
            val level = osdBatteryPercent
            val fillWidth = if (level in 0..100) batteryWidth * level / 100f else batteryWidth * 0.5f
            paint.color = Color.WHITE
            canvas.drawRect(batteryLeft + scale, topY - batteryHeight + scale, batteryLeft + fillWidth, topY - scale, paint)
            paint.color = Color.rgb(207, 239, 196)
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("TBC", margin, topY + textSize * 1.08f, paint)

            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(if (videoRecording) "SP" else "LP", width - margin, topY, paint)
            val elapsed = if (videoRecording) {
                ((SystemClock.elapsedRealtime() - videoRecordingStartedAt) / 1000L).coerceAtLeast(0L)
            } else 0L
            val hours = elapsed / 3600L
            val minutes = (elapsed % 3600L) / 60L
            val seconds = elapsed % 60L
            canvas.drawText(String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds), width - margin, topY + textSize * 1.05f, paint)
        } else {
            paint.textAlign = Paint.Align.LEFT
            val y = height * 0.31f
            canvas.drawText("W", margin, y, paint)
            paint.strokeWidth = max(2f, 3f * scale)
            val left = margin + textSize
            val right = width * 0.47f
            canvas.drawLine(left, y - textSize * 0.35f, right, y - textSize * 0.35f, paint)
            canvas.drawCircle(left + (right - left) * 0.58f, y - textSize * 0.35f, max(3f, textSize * 0.19f), paint)
            paint.strokeWidth = 1f
            canvas.drawText("T", right + textSize * 0.45f, y, paint)
        }
        if (outputDateEnabled) {
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.RIGHT
            val date = SimpleDateFormat("MMM d '’'yy", Locale.US).format(now).uppercase(Locale.US)
            val time = SimpleDateFormat("a h:mm", Locale.US).format(now).uppercase(Locale.US)
            canvas.drawText(date, width - margin, height - margin - textSize * 1.2f, paint)
            canvas.drawText(time, width - margin, height - margin, paint)
        }
    }

    private fun updateOutputOsd(enabled: Boolean, style: Int, includeDate: Boolean) {
        outputOsdEnabled = enabled
        outputOsdStyle = if (style == 2) 2 else 1
        outputDateEnabled = includeDate
    }

    private fun updateRealtimeNtsc(enabled: Boolean, strength: Int, vhsPreset: Boolean) {
        ntscRealtimeEnabled = enabled
        ntscRealtimeStrength = strength.coerceIn(0, 100)
        ntscRealtimeVhsPreset = vhsPreset
    }

    private fun drawRealtimeNtscOverlay(canvas: Canvas, width: Int, height: Int) {
        if (!ntscRealtimeEnabled || width <= 0 || height <= 0) return
        val intensity = ntscRealtimeStrength.coerceIn(0, 100) / 100f
        if (intensity <= 0f) return

        val frame = overlayFrameNumber.incrementAndGet()
        val step = max(3, height / 180)
        val lineHeight = max(1f, height / 720f)
        val scanlinePaint = Paint().apply {
            color = Color.argb((12 + 34 * intensity).toInt(), 0, 0, 0)
            style = Paint.Style.FILL
        }
        var y = 0
        while (y < height) {
            canvas.drawRect(0f, y.toFloat(), width.toFloat(), y + lineHeight, scanlinePaint)
            y += step
        }

        if (ntscRealtimeVhsPreset) {
            val bandY = ((frame * 7L) % height).toFloat()
            val redBand = Paint().apply {
                color = Color.argb((18 * intensity).toInt(), 255, 72, 104)
            }
            val blueBand = Paint().apply {
                color = Color.argb((16 * intensity).toInt(), 74, 142, 255)
            }
            canvas.drawRect(0f, bandY, width.toFloat(), bandY + max(2f, height * 0.004f), redBand)
            val secondY = (bandY + height * 0.017f) % height
            canvas.drawRect(0f, secondY, width.toFloat(), secondY + max(2f, height * 0.003f), blueBand)
        }

        val baseCount = if (ntscRealtimeVhsPreset) 25 else 10
        val noiseCount = (6 + intensity * baseCount).toInt()
        val noisePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        for (i in 0 until noiseCount) {
            val seed = (frame * 1103515245L + i * 12345L + 0x4E545343L) and Long.MAX_VALUE
            val x = (seed % width).toFloat()
            val row = ((seed / width) % height).toFloat()
            val streak = max(2f, width * (0.004f + (seed % 17L).toFloat() / 6000f))
            noisePaint.color = when (i % 3) {
                0 -> Color.argb((intensity * 44).toInt(), 245, 245, 238)
                1 -> Color.argb((intensity * 23).toInt(), 255, 62, 96)
                else -> Color.argb((intensity * 21).toInt(), 58, 145, 255)
            }
            canvas.drawRect(x, row, min(width.toFloat(), x + streak), row + lineHeight, noisePaint)
        }
    }

    private fun takePhoto(flags: Int, tapeSpeed: Int, strength: Float, useOsd: Boolean, osdStyle: Int, useDate: Boolean) {
        val capture = imageCapture ?: run { notifyJs("onNativeError", "Camera is not ready"); return }
        val temp = File.createTempFile("ntsc_photo_", ".jpg", cacheDir)
        val options = ImageCapture.OutputFileOptions.Builder(temp).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                cameraExecutor.execute {
                    try {
                        var bitmap = BitmapFactory.decodeFile(temp.absolutePath) ?: throw IllegalStateException("Photo decode failed")
                        if (flags != 0) bitmap = applyNtsc(bitmap, flags, tapeSpeed, strength)
                        if (useOsd) drawOsd(bitmap, osdStyle, useDate)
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
        val canvas = Canvas(bitmap)
        val typeface = realVhsTypeface
        val scale = min(bitmap.width / 640f, bitmap.height / 480f).coerceAtLeast(0.1f)
        val textSize = max(12f, 42f * scale)
        val margin = min(bitmap.width * 0.09f, bitmap.height * 0.15f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            this.textSize = textSize
            this.typeface = typeface
            setShadowLayer(max(1f, 1.5f * scale), scale, scale, Color.BLACK)
            this.style = Paint.Style.FILL
        }
        val date = SimpleDateFormat("MMM d '’'yy", Locale.US).format(Date()).uppercase(Locale.US)
        val time = SimpleDateFormat("a h:mm", Locale.US).format(Date()).uppercase(Locale.US)
        if (style == 1) {
            val topY = margin + textSize
            val cameraLeft = margin
            val cameraTop = topY - textSize * 0.78f
            val cameraWidth = textSize * 1.02f
            val cameraHeight = textSize * 0.68f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1f, scale)
            canvas.drawRoundRect(cameraLeft, cameraTop, cameraLeft + cameraWidth, cameraTop + cameraHeight, 1f * scale, 1f * scale, paint)
            canvas.drawCircle(cameraLeft + cameraWidth * 0.52f, cameraTop + cameraHeight * 0.5f, cameraHeight * 0.24f, paint)

            val batteryLeft = cameraLeft + cameraWidth + textSize * 0.35f
            val batteryWidth = textSize * 1.5f
            val batteryHeight = textSize * 0.66f
            canvas.drawRect(batteryLeft, topY - batteryHeight, batteryLeft + batteryWidth, topY, paint)
            canvas.drawRect(batteryLeft + batteryWidth, topY - batteryHeight * 0.68f, batteryLeft + batteryWidth + textSize * 0.16f, topY - batteryHeight * 0.32f, paint)
            paint.style = Paint.Style.FILL
            val batteryLevel = osdBatteryPercent
            val batteryFill = if (batteryLevel in 0..100) batteryWidth * batteryLevel / 100f else batteryWidth * 0.5f
            canvas.drawRect(batteryLeft + scale, topY - batteryHeight + scale, batteryLeft + batteryFill, topY - scale, paint)

            paint.color = Color.rgb(207, 239, 196)
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("TBC", margin, topY + textSize * 1.08f, paint)

            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText("LP", bitmap.width - margin, topY, paint)
            canvas.drawText("0:00:00", bitmap.width - margin, topY + textSize * 1.08f, paint)
        } else {
            paint.textAlign = Paint.Align.LEFT
            val y = bitmap.height * 0.32f
            val left = margin + textSize
            val right = bitmap.width * 0.82f
            canvas.drawText("W", margin, y, paint)
            paint.strokeWidth = max(2f, 3f * scale)
            canvas.drawLine(left, y - textSize * 0.36f, right, y - textSize * 0.36f, paint)
            canvas.drawCircle(left + (right - left) * 0.58f, y - textSize * 0.36f, max(3f, textSize * 0.19f), paint)
            paint.strokeWidth = 1f
            canvas.drawText("T", min(bitmap.width - margin, right + textSize * 0.45f), y, paint)
        }
        if (includeDate) {
            paint.color = Color.WHITE
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(date, bitmap.width - margin, bitmap.height - margin - textSize * 1.15f, paint)
            canvas.drawText(time, bitmap.width - margin, bitmap.height - margin, paint)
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
