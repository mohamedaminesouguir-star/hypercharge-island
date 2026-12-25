package com.hypercharge.island

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class ChargingOverlayService : Service() {

    private lateinit var prefs: PrefsManager
    private lateinit var telemetryEngine: BatteryTelemetryEngine
    private lateinit var windowManager: WindowManager

    private val handler = Handler(Looper.getMainLooper())

    private var overlayView: View? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var isOverlayAttached: Boolean = false
    private var isExpanded: Boolean = false
    private var isPreviewMode: Boolean = false
    private var isPolling: Boolean = false
    private var boltPulseAnimator: ObjectAnimator? = null

    private var lastNotificationUpdateMs: Long = 0L

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isPolling) return
            updateTelemetryTick()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    private val autoCollapseRunnable = Runnable {
        if (isExpanded) {
            setExpanded(false)
        }
    }

    private val powerStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED -> {
                    telemetryEngine.resetSession()
                    evaluatePollingAndOverlay()
                }
                Intent.ACTION_POWER_DISCONNECTED -> {
                    telemetryEngine.resetSession()
                    if (!isPreviewMode) {
                        setExpanded(false)
                        removeOverlay()
                        stopPolling()
                        updateNotification("En veille — en attente du chargeur")
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = PrefsManager(this)
        telemetryEngine = BatteryTelemetryEngine(this, prefs)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        createNotificationChannel()
        startForegroundWithType(buildNotification("En veille — en attente du chargeur"))

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        ContextCompat.registerReceiver(
            this,
            powerStateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_PREVIEW -> {
                isPreviewMode = true
                isPreviewRunning = true
                evaluatePollingAndOverlay()
            }
            ACTION_STOP_PREVIEW -> {
                isPreviewMode = false
                isPreviewRunning = false
                evaluatePollingAndOverlay()
            }
            ACTION_UPDATE_CONFIG -> {
                applyOverlayGeometry()
                evaluatePollingAndOverlay()
            }
            ACTION_STOP_SERVICE -> {
                isPreviewMode = false
                isPreviewRunning = false
                stopPolling()
                removeOverlay()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                if (!prefs.serviceEnabled && !isPreviewMode) {
                    stopPolling()
                    removeOverlay()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                evaluatePollingAndOverlay()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        isPreviewMode = false
        isPreviewRunning = false
        stopPolling()
        removeOverlay()
        try {
            unregisterReceiver(powerStateReceiver)
        } catch (_: Throwable) {
        }
        latestTelemetry = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isDevicePluggedIn(): Boolean {
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        return plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING
    }

    private fun evaluatePollingAndOverlay() {
        val canDraw = Settings.canDrawOverlays(this)
        val shouldMonitor = isPreviewMode || (prefs.serviceEnabled && isDevicePluggedIn())

        if (!canDraw || !shouldMonitor) {
            stopPolling()
            removeOverlay()
            if (!prefs.serviceEnabled && !isPreviewMode) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } else {
                updateNotification(
                    if (!canDraw) "Autorisation de superposition requise"
                    else "En veille — en attente du chargeur"
                )
            }
            return
        }

        startPolling()
        updateTelemetryTick()
    }

    private fun startPolling() {
        if (isPolling) return
        isPolling = true
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun stopPolling() {
        isPolling = false
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(autoCollapseRunnable)
    }

    private fun updateTelemetryTick() {
        val telemetry = telemetryEngine.sample(previewMode = isPreviewMode)
        latestTelemetry = telemetry
        telemetryListener?.invoke(telemetry)

        val shouldShowPill = when {
            !Settings.canDrawOverlays(this) -> false
            isPreviewMode -> true
            !prefs.serviceEnabled -> false
            !telemetry.isCharging -> false
            prefs.maxModeOnly -> telemetry.isFastOrMaxCharging
            else -> true
        }

        if (shouldShowPill) {
            ensureOverlayAttached()
            bindTelemetryToOverlay(telemetry)

            val now = System.currentTimeMillis()
            if (now - lastNotificationUpdateMs >= 2000L) {
                lastNotificationUpdateMs = now
                val modePrefix = if (isPreviewMode) "Aperçu • " else ""
                updateNotification(
                    "$modePrefix${telemetry.tierLabel} • ${telemetry.formattedExactPercent()} (${telemetry.formattedLiveWatts()})"
                )
            }
        } else {
            removeOverlay()
            if (!isPreviewMode && !telemetry.isCharging) {
                stopPolling()
                updateNotification("En veille — en attente du chargeur")
            }
        }
    }

    private fun ensureOverlayAttached() {
        if (isOverlayAttached && overlayView != null) return
        if (!Settings.canDrawOverlays(this)) return

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_charging_pill, null)
        overlayView = view

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = dpToPx(prefs.pillOffsetYDp)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowParams = params

        val compactPill = view.findViewById<LinearLayout>(R.id.compactPill)
        val expandedCard = view.findViewById<LinearLayout>(R.id.expandedCard)
        val btnSettings = view.findViewById<TextView>(R.id.btnOpenSettings)

        compactPill.setOnClickListener {
            setExpanded(true)
        }
        expandedCard.setOnClickListener {
            setExpanded(false)
        }
        btnSettings.setOnClickListener {
            setExpanded(false)
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(openIntent)
        }

        applyOverlayGeometryInternal(view, params, updateWindow = false)

        try {
            windowManager.addView(view, params)
            isOverlayAttached = true
            isExpanded = false
            startBoltPulseAnimation(view)

            // Smooth pop-in entrance animation
            compactPill.scaleX = 0.72f
            compactPill.scaleY = 0.72f
            compactPill.alpha = 0f
            compactPill.animate()
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(260L)
                .setInterpolator(AccelerateDecelerateInterpolator())
                .start()
        } catch (_: Throwable) {
            overlayView = null
            windowParams = null
            isOverlayAttached = false
        }
    }

    private fun applyOverlayGeometry() {
        val view = overlayView ?: return
        val params = windowParams ?: return
        applyOverlayGeometryInternal(view, params, updateWindow = isOverlayAttached)
    }

    private fun applyOverlayGeometryInternal(
        view: View,
        params: WindowManager.LayoutParams,
        updateWindow: Boolean
    ) {
        val compactPill = view.findViewById<LinearLayout>(R.id.compactPill)
        val lp = compactPill.layoutParams
        lp.width = dpToPx(prefs.pillWidthDp)
        lp.height = dpToPx(prefs.pillHeightDp)
        compactPill.layoutParams = lp

        params.y = dpToPx(prefs.pillOffsetYDp)
        if (updateWindow) {
            try {
                windowManager.updateViewLayout(view, params)
            } catch (_: Throwable) {
            }
        }
    }

    private fun setExpanded(expand: Boolean) {
        val view = overlayView ?: return
        val root = view.findViewById<FrameLayout>(R.id.overlayRoot)
        val compactPill = view.findViewById<LinearLayout>(R.id.compactPill)
        val expandedCard = view.findViewById<LinearLayout>(R.id.expandedCard)

        isExpanded = expand
        handler.removeCallbacks(autoCollapseRunnable)

        val transition = AutoTransition().apply {
            duration = 220L
            interpolator = AccelerateDecelerateInterpolator()
        }
        TransitionManager.beginDelayedTransition(root, transition)

        if (expand) {
            compactPill.visibility = View.GONE
            expandedCard.visibility = View.VISIBLE
            handler.postDelayed(autoCollapseRunnable, AUTO_COLLAPSE_MS)
        } else {
            expandedCard.visibility = View.GONE
            compactPill.visibility = View.VISIBLE
        }
    }

    private fun bindTelemetryToOverlay(telemetry: BatteryTelemetry) {
        val view = overlayView ?: return

        view.findViewById<TextView>(R.id.tvCompactWatts).text = telemetry.tierLabel
        view.findViewById<TextView>(R.id.tvCompactPercent).text = telemetry.formattedExactPercent()

        view.findViewById<TextView>(R.id.tvExpandedTier).text = telemetry.tierLabel
        view.findViewById<TextView>(R.id.tvExpandedBadge).text = telemetry.statusBadge
        view.findViewById<TextView>(R.id.tvExpandedRemaining).text = telemetry.formattedTimeRemaining()
        view.findViewById<TextView>(R.id.tvExpandedPercent).text = telemetry.formattedExactPercent()

        view.findViewById<ProgressBar>(R.id.pbCharge).progress =
            (telemetry.exactPercent * 100.0).toInt().coerceIn(0, 10000)

        view.findViewById<TextView>(R.id.tvStatWatts).text = telemetry.formattedLiveWatts()
        view.findViewById<TextView>(R.id.tvStatPeak).text = "Pic : ${telemetry.formattedPeakWatts()}"
        view.findViewById<TextView>(R.id.tvStatCurrent).text = telemetry.formattedCurrentMa()
        view.findViewById<TextView>(R.id.tvStatVoltage).text = telemetry.formattedVoltage()

        val tempView = view.findViewById<TextView>(R.id.tvStatTemp)
        tempView.text = telemetry.formattedTemperature()
        tempView.setTextColor(
            when {
                telemetry.temperatureCelsius >= 43.5 -> Color.parseColor("#FFFF5252")
                telemetry.temperatureCelsius >= 39.5 -> Color.parseColor("#FFFFB300")
                else -> Color.parseColor("#FF69F0AE")
            }
        )
    }

    private fun startBoltPulseAnimation(view: View) {
        stopBoltPulseAnimation()
        val glowView = view.findViewById<View>(R.id.vCompactBoltGlow)
        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 0.88f, 1.16f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1.16f)
        val alpha = PropertyValuesHolder.ofFloat(View.ALPHA, 0.72f, 1.0f)

        boltPulseAnimator = ObjectAnimator.ofPropertyValuesHolder(glowView, scaleX, scaleY, alpha).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }
    }

    private fun stopBoltPulseAnimation() {
        boltPulseAnimator?.cancel()
        boltPulseAnimator = null
    }

    private fun removeOverlay() {
        stopBoltPulseAnimation()
        handler.removeCallbacks(autoCollapseRunnable)
        isExpanded = false
        val view = overlayView ?: return
        if (isOverlayAttached) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
        }
        overlayView = null
        windowParams = null
        isOverlayAttached = false
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Indicateur de charge HyperCharge",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "Maintient la pilule de charge active au branchement du chargeur."
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_bolt)
            .setContentTitle("HyperCharge Island")
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun updateNotification(contentText: String) {
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.notify(NOTIFICATION_ID, buildNotification(contentText))
        } catch (_: Throwable) {
        }
    }

    private fun startForegroundWithType(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val CHANNEL_ID = "hypercharge_island_channel"
        private const val NOTIFICATION_ID = 9001
        private const val POLL_INTERVAL_MS = 200L
        private const val AUTO_COLLAPSE_MS = 9000L

        const val ACTION_SYNC_STATE = "com.hypercharge.island.ACTION_SYNC_STATE"
        const val ACTION_UPDATE_CONFIG = "com.hypercharge.island.ACTION_UPDATE_CONFIG"
        const val ACTION_START_PREVIEW = "com.hypercharge.island.ACTION_START_PREVIEW"
        const val ACTION_STOP_PREVIEW = "com.hypercharge.island.ACTION_STOP_PREVIEW"
        const val ACTION_STOP_SERVICE = "com.hypercharge.island.ACTION_STOP_SERVICE"

        @Volatile
        var isPreviewRunning: Boolean = false

        @Volatile
        var latestTelemetry: BatteryTelemetry? = null

        @Volatile
        var telemetryListener: ((BatteryTelemetry) -> Unit)? = null

        fun sendCommand(context: Context, action: String) {
            val intent = Intent(context.applicationContext, ChargingOverlayService::class.java).apply {
                this.action = action
            }
            try {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } catch (_: Throwable) {
            }
        }
    }
}
