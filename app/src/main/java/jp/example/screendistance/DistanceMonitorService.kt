package jp.example.screendistance

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class DistanceMonitorService : LifecycleService() {
    companion object {
        const val ACTION_DISTANCE = "jp.example.screendistance.DISTANCE"
        const val EXTRA_DISTANCE = "distance"
        private const val CHANNEL_ID = "distance_monitor"
        private const val NOTIFICATION_ID = 41
    }

    private lateinit var cameraExecutor: ExecutorService
    private var overlay: DistanceWarningOverlay? = null
    private var tooCloseSince = 0L
    private var alertShowing = false
    private var alertDismissedUntilFar = false
    private var latestDistance: Float? = null
    private val prefs by lazy { getSharedPreferences("distance_settings", MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        cameraExecutor = Executors.newSingleThreadExecutor()
        createNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        startCamera()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return Service.START_STICKY
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val faceAnalyzer = FaceDistanceAnalyzer(this) { cm ->
                    onDistance(cm)
                }
                analyzer.setAnalyzer(cameraExecutor, faceAnalyzer)
                provider.unbindAll()

                val camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    analyzer
                )
                val resolution = analyzer.resolutionInfo?.resolution
                faceAnalyzer.setCameraInfo(
                    camera.cameraInfo,
                    resolution?.width ?: 640,
                    resolution?.height ?: 480
                )
            } catch (e: Exception) {
                android.util.Log.e("DistanceMonitor", "Camera startup failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @Synchronized
    private fun onDistance(cm: Float?) {
        latestDistance = cm
        sendBroadcast(
            Intent(ACTION_DISTANCE).setPackage(packageName)
                .putExtra(EXTRA_DISTANCE, cm ?: -1f)
        )

        val threshold = prefs.getFloat("threshold", 30f)
        val requiredMs = (prefs.getFloat("seconds", 10f).coerceIn(1f, 300f) * 1000f).toLong()
        val now = System.currentTimeMillis()

        if (cm == null) {
            tooCloseSince = 0L
            runOnMain {
                overlay?.updateDistance(null, threshold)
                if (alertShowing) overlay?.setReady(false)
            }
            return
        }

        if (cm >= threshold) {
            tooCloseSince = 0L
            alertDismissedUntilFar = false
            runOnMain {
                overlay?.updateDistance(cm, threshold)
                if (alertShowing) overlay?.setReady(true)
            }
            return
        }

        if (alertShowing) {
            runOnMain {
                overlay?.updateDistance(cm, threshold)
                overlay?.setReady(false)
            }
            return
        }

        if (alertDismissedUntilFar) return

        if (tooCloseSince == 0L) tooCloseSince = now
        if (now - tooCloseSince >= requiredMs) {
            alertShowing = true
            tooCloseSince = 0L
            runOnMain { showOverlay() }
        }
    }

    private fun runOnMain(block: () -> Unit) {
        ContextCompat.getMainExecutor(this).execute(block)
    }

    private fun showOverlay() {
        if (!SettingsPermission.canDrawOverlays(this)) {
            alertShowing = false
            return
        }
        if (overlay == null) {
            overlay = DistanceWarningOverlay(this) {
                alertShowing = false
                alertDismissedUntilFar = true
                overlay?.remove()
                overlay = null
            }
        }
        overlay?.show()
        val threshold = prefs.getFloat("threshold", 30f)
        overlay?.updateDistance(latestDistance, threshold)
        overlay?.setReady((latestDistance ?: 0f) >= threshold)
    }

    override fun onDestroy() {
        overlay?.remove()
        overlay = null
        try {
            ProcessCameraProvider.getInstance(this).get().unbindAll()
        } catch (_: Exception) { }
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID, "画面との距離の監視", NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("画面との距離を監視中")
            .setContentText("前面カメラで距離を推定しています")
            .setOngoing(true)
            .build()
}

private object SettingsPermission {
    fun canDrawOverlays(context: android.content.Context): Boolean =
        Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(context)
}

private class DistanceWarningOverlay(
    private val context: android.content.Context,
    private val onContinue: () -> Unit
) {
    private val windowManager = context.getSystemService(Service.WINDOW_SERVICE) as WindowManager
    private var root: FrameLayout? = null
    private var continueButton: TextView? = null
    private var distanceText: TextView? = null
    private var requirementText: TextView? = null
    private var pulseAnimator: AnimatorSet? = null

    fun show() {
        if (root != null) return

        val frame = FrameLayout(context).apply {
            setBackgroundColor(android.graphics.Color.rgb(246, 247, 250))
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP
            }
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(30), 0, dp(30), 0)
            alpha = 0f
            translationY = dp(18).toFloat()
        }

        val icon = TextView(context).apply {
            text = "↔"
            textSize = 42f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(0, 112, 245))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(android.graphics.Color.rgb(226, 239, 255))
            }
            elevation = dp(3).toFloat()
        }
        val iconParams = LinearLayout.LayoutParams(dp(112), dp(112)).apply {
            bottomMargin = dp(26)
        }
        content.addView(icon, iconParams)

        val title = TextView(context).apply {
            text = "まず画面から離してください"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(25, 28, 33))
            setTypeface(null, Typeface.BOLD)
        }
        content.addView(title, LinearLayout.LayoutParams(-1, -2))

        val message = TextView(context).apply {
            text = "目と画面の距離を十分に取ってください"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(85, 90, 98))
            setPadding(0, dp(14), 0, dp(12))
        }
        content.addView(message, LinearLayout.LayoutParams(-1, -2))

        val distance = TextView(context).apply {
            text = "現在の距離：測定中"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(35, 42, 52))
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(8))
        }
        distanceText = distance
        content.addView(distance, LinearLayout.LayoutParams(-1, -2))

        val requirement = TextView(context).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(android.graphics.Color.rgb(100, 105, 114))
            setPadding(0, dp(4), 0, dp(26))
        }
        requirementText = requirement
        content.addView(requirement, LinearLayout.LayoutParams(-1, -2))

        val button = TextView(context).apply {
            text = "続ける"
            textSize = 17f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(android.graphics.Color.WHITE)
            isEnabled = false
            alpha = 0.48f
            background = roundedBackground(0xFF9ABFEF.toInt())
            setPadding(dp(20), 0, dp(20), 0)
            elevation = dp(2).toFloat()
            setOnClickListener {
                if (isEnabled) onContinue()
            }
        }
        continueButton = button
        content.addView(button, LinearLayout.LayoutParams(-1, dp(58)))

        frame.addView(content, FrameLayout.LayoutParams(-1, -1))

        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
        }

        root = frame
        windowManager.addView(frame, params)
        frame.requestFocus()

        content.animate().alpha(1f).translationY(0f).setDuration(420L).start()

        val scaleX = ObjectAnimator.ofFloat(icon, View.SCALE_X, 1f, 1.07f).apply {
            duration = 950L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
        val scaleY = ObjectAnimator.ofFloat(icon, View.SCALE_Y, 1f, 1.07f).apply {
            duration = 950L
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
        }
        pulseAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY)
            start()
        }
    }

    fun updateDistance(distanceCm: Float?, thresholdCm: Float) {
        distanceText?.text = if (distanceCm == null) {
            "現在の距離：測定中"
        } else {
            "現在の距離：${String.format(Locale.JAPAN, "%.1f", distanceCm)} cm"
        }
        requirementText?.text = "${thresholdCm.toInt()} cm以上離れると続けられます"
    }

    fun setReady(ready: Boolean) {
        continueButton?.isEnabled = ready
        continueButton?.alpha = if (ready) 1f else 0.48f
        continueButton?.background = roundedBackground(
            if (ready) 0xFF087BFF.toInt() else 0xFF9ABFEF.toInt()
        )
    }

    fun remove() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        root?.let {
            try { windowManager.removeView(it) } catch (_: Exception) { }
        }
        root = null
        continueButton = null
        distanceText = null
        requirementText = null
    }

    private fun roundedBackground(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(18).toFloat()
        setColor(color)
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
