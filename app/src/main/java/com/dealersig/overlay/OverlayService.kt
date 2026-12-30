package com.dealersig.overlay

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var container: LinearLayout
    private lateinit var webView: WebView
    private lateinit var params: WindowManager.LayoutParams

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private val handler = Handler(Looper.getMainLooper())

    private var lastReadNumber: Int? = null
    private var isScanning = false
    private var isOverlayAdded = false
    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 420
    private var currentHeight = 1050

    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    private var isMinimized = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createNotificationChannel()
        val notification: Notification = NotificationCompat.Builder(this, "overlay_channel")
            .setContentTitle("DealerSig Auto-Read Active")
            .setContentText("Reading Auto-Roulette numbers automatically")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    1,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(1, notification)
            }
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!isOverlayAdded) {
            setupOverlayWindow()
        }

        val resultCode = intent?.getIntExtra("RESULT_CODE", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("DATA", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("DATA")
        }

        if (resultCode == Activity.RESULT_OK && data != null && mediaProjection == null) {
            try {
                val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpManager.getMediaProjection(resultCode, data)
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        handler.post { stopSelf() }
                    }
                }, handler)
                startScreenCapture()
            } catch (_: Exception) {}
        }

        return START_STICKY
    }

    private fun setupOverlayWindow() {
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        windowManager.defaultDisplay.getRealMetrics(metrics)
        screenWidth = metrics.widthPixels
        screenHeight = metrics.heightPixels
        screenDensity = metrics.densityDpi

        params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 120
        }

        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0x00000000)
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(20, 12, 20, 12)
            setBackgroundColor(0xE61E293B.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragTitle = TextView(this).apply {
            text = "☰  DealerSig"
            setTextColor(0xFF38BDF8.toInt())
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnSmaller = TextView(this).apply {
            text = "  H-  "
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 13f
            setOnClickListener { changeHeight(-180) }
        }

        val btnBigger = TextView(this).apply {
            text = "  H+  "
            setTextColor(0xFF38BDF8.toInt())
            textSize = 13f
            setOnClickListener { changeHeight(180) }
        }

        val btnMin = TextView(this).apply {
            text = "  —  "
            setTextColor(0xFFF59E0B.toInt())
            textSize = 16f
            setOnClickListener {
                isMinimized = !isMinimized
                webView.visibility = if (isMinimized) android.view.View.GONE else android.view.View.VISIBLE
                text = if (isMinimized) "  ▢  " else "  —  "
                params.width = if (isMinimized) WindowManager.LayoutParams.WRAP_CONTENT else WindowManager.LayoutParams.MATCH_PARENT
                windowManager.updateViewLayout(container, params)
            }
        }

        val btnClose = TextView(this).apply {
            text = "  ✕  "
            setTextColor(0xFFEF4444.toInt())
            textSize = 16f
            setOnClickListener { stopSelf() }
        }

        topBar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    windowManager.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        topBar.addView(dragTitle)
        topBar.addView(btnSmaller)
        topBar.addView(btnBigger)
        topBar.addView(btnMin)
        topBar.addView(btnClose)

        webView = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                currentHeight
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(0x00000000)
            webViewClient = WebViewClient()
            addJavascriptInterface(AndroidBridge(), "Android")
            loadUrl("file:///android_asset/index.html")
        }

        container.addView(topBar)
        container.addView(webView)
        windowManager.addView(container, params)
        isOverlayAdded = true
    }

    private fun changeHeight(delta: Int) {
        if (isMinimized) return
        val maxH = (screenHeight * 0.85).toInt()
        currentHeight = (currentHeight + delta).coerceIn(480, maxH)
        webView.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            currentHeight
        )
        windowManager.updateViewLayout(container, params)
    }

    private fun startScreenCapture() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "DealerSigCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            handler
        )
        handler.postDelayed(scanRunnable, 1500)
    }

    private val scanRunnable = object : Runnable {
        override fun run() {
            if (!isScanning) {
                captureAndReadTopLeft()
            }
            handler.postDelayed(this, 1500)
        }
    }

    private fun captureAndReadTopLeft() {
        val image = imageReader?.acquireLatestImage() ?: return
        isScanning = true
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val fullBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            fullBitmap.copyPixelsFromBuffer(buffer)

            val cropW = (screenWidth * 0.14).toInt().coerceAtLeast(100).coerceAtMost(fullBitmap.width)
            val cropH = (screenHeight * 0.08).toInt().coerceAtLeast(100).coerceAtMost(fullBitmap.height)
            val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, cropW, cropH)
            fullBitmap.recycle()

            val inputImage = InputImage.fromBitmap(cropped, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val raw = visionText.text.trim()
                    val match = Regex("\\b([0-9]|[1-2][0-9]|3[0-6])\\b").find(raw)
                    val num = match?.groupValues?.get(1)?.toIntOrNull()
                    if (num != null && num != lastReadNumber) {
                        lastReadNumber = num
                        handler.post {
                            webView.evaluateJavascript("if (typeof addSpin === 'function') addSpin($num);", null)
                        }
                    }
                    cropped.recycle()
                    isScanning = false
                }
                .addOnFailureListener {
                    cropped.recycle()
                    isScanning = false
                }
        } catch (_: Exception) {
            isScanning = false
        } finally {
            image.close()
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun closeOverlay() {
            stopSelf()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                "overlay_channel",
                "Overlay Service",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        if (isOverlayAdded && ::container.isInitialized) {
            try {
                windowManager.removeView(container)
            } catch (_: Exception) {}
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
