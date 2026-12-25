package com.hypercharge.island

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.hypercharge.island.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrefsManager
    private lateinit var localTelemetryEngine: BatteryTelemetryEngine

    private val uiHandler = Handler(Looper.getMainLooper())
    private var isPreviewActive: Boolean = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            refreshPermissionsUi()
            syncServiceState()
        }

    private val localTelemetryRunnable = object : Runnable {
        override fun run() {
            val telemetry = ChargingOverlayService.latestTelemetry ?: localTelemetryEngine.sample(false)
            updateDashboardTelemetry(telemetry)
            uiHandler.postDelayed(this, 600L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = PrefsManager(this)
        localTelemetryEngine = BatteryTelemetryEngine(this, prefs)

        bindInitialPreferences()
        setupListeners()
        refreshPermissionsUi()
        syncServiceState()
    }

    override fun onResume() {
        super.onResume()
        isPreviewActive = ChargingOverlayService.isPreviewRunning
        binding.btnTogglePreview.text = if (isPreviewActive) {
            "Arrêter l'aperçu en haut de l'écran"
        } else {
            "Tester la pilule en haut de l'écran"
        }
        refreshPermissionsUi()
        syncServiceState()
        ChargingOverlayService.telemetryListener = { telemetry ->
            runOnUiThread { updateDashboardTelemetry(telemetry) }
        }
        uiHandler.removeCallbacks(localTelemetryRunnable)
        uiHandler.post(localTelemetryRunnable)
    }

    override fun onPause() {
        ChargingOverlayService.telemetryListener = null
        uiHandler.removeCallbacks(localTelemetryRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        if (isPreviewActive) {
            ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_STOP_PREVIEW)
        }
        super.onDestroy()
    }

    private fun bindInitialPreferences() {
        binding.switchServiceEnabled.isChecked = prefs.serviceEnabled
        binding.switchMaxModeOnly.isChecked = prefs.maxModeOnly
        binding.layoutThreshold.visibility = if (prefs.maxModeOnly) View.VISIBLE else View.GONE

        val threshold = prefs.maxModeThresholdWatts.coerceIn(10f, 60f)
        binding.sliderThreshold.value = threshold
        binding.tvThresholdValue.text = "Seuil Mode Max : ${threshold.toInt()}W"

        when (prefs.labelMode) {
            LabelMode.TIER_EXACT -> binding.chipModeTier.isChecked = true
            LabelMode.LIVE_WATTS -> binding.chipModeLive.isChecked = true
            LabelMode.ALTERNATING -> binding.chipModeAlt.isChecked = true
        }

        when (prefs.nominalMaxWattage) {
            0 -> binding.chipNomAuto.isChecked = true
            33 -> binding.chipNom33.isChecked = true
            45 -> binding.chipNom45.isChecked = true
            67 -> binding.chipNom67.isChecked = true
            120 -> binding.chipNom120.isChecked = true
            else -> binding.chipNom90.isChecked = true
        }

        if (prefs.powerCalibrationMultiplier >= 1.5f) {
            binding.chipCal2x.isChecked = true
        } else {
            binding.chipCal1x.isChecked = true
        }

        syncGeometrySlidersFromPrefs()
    }

    private fun syncGeometrySlidersFromPrefs() {
        binding.sliderOffsetY.value = prefs.pillOffsetYDp.toFloat().coerceIn(0f, 48f)
        binding.tvOffsetYValue.text = "Décalage vertical (Haut) : ${prefs.pillOffsetYDp} dp"

        binding.sliderWidth.value = prefs.pillWidthDp.toFloat().coerceIn(168f, 300f)
        binding.tvWidthValue.text = "Largeur de la pilule : ${prefs.pillWidthDp} dp"

        binding.sliderHeight.value = prefs.pillHeightDp.toFloat().coerceIn(26f, 44f)
        binding.tvHeightValue.text = "Hauteur de la pilule : ${prefs.pillHeightDp} dp"
    }

    @SuppressLint("BatteryLife")
    private fun setupListeners() {
        binding.btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        binding.btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        binding.btnGrantBatteryOpt.setOnClickListener {
            try {
                val intent = Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }

        binding.btnTogglePreview.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(
                    this,
                    "Autorisez d'abord la superposition d'écran ci-dessous.",
                    Toast.LENGTH_LONG
                ).show()
                binding.btnGrantOverlay.performClick()
                return@setOnClickListener
            }

            isPreviewActive = !isPreviewActive
            if (isPreviewActive) {
                ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_START_PREVIEW)
                binding.btnTogglePreview.text = "Arrêter l'aperçu en haut de l'écran"
            } else {
                ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_STOP_PREVIEW)
                binding.btnTogglePreview.text = "Tester la pilule en haut de l'écran"
            }
        }

        binding.switchServiceEnabled.setOnCheckedChangeListener { _, isChecked ->
            prefs.serviceEnabled = isChecked
            refreshPermissionsUi()
            if (isChecked) {
                syncServiceState()
            } else if (!isPreviewActive) {
                ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_STOP_SERVICE)
            }
        }

        binding.switchMaxModeOnly.setOnCheckedChangeListener { _, isChecked ->
            prefs.maxModeOnly = isChecked
            binding.layoutThreshold.visibility = if (isChecked) View.VISIBLE else View.GONE
            notifyConfigChanged()
        }

        binding.sliderThreshold.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.maxModeThresholdWatts = value
            binding.tvThresholdValue.text = "Seuil Mode Max : ${value.toInt()}W"
            notifyConfigChanged()
        }

        binding.chipGroupLabelMode.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            prefs.labelMode = when (id) {
                R.id.chipModeLive -> LabelMode.LIVE_WATTS
                R.id.chipModeAlt -> LabelMode.ALTERNATING
                else -> LabelMode.TIER_EXACT
            }
            notifyConfigChanged()
        }

        binding.chipGroupNominal.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            prefs.nominalMaxWattage = when (id) {
                R.id.chipNomAuto -> 0
                R.id.chipNom33 -> 33
                R.id.chipNom45 -> 45
                R.id.chipNom67 -> 67
                R.id.chipNom120 -> 120
                else -> 90
            }
            notifyConfigChanged()
        }

        binding.chipGroupCalibration.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            prefs.powerCalibrationMultiplier = if (id == R.id.chipCal2x) 2.0f else 1.0f
            notifyConfigChanged()
        }

        binding.sliderOffsetY.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.pillOffsetYDp = value.toInt()
            binding.tvOffsetYValue.text = "Décalage vertical (Haut) : ${value.toInt()} dp"
            notifyConfigChanged()
        }

        binding.sliderWidth.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.pillWidthDp = value.toInt()
            binding.tvWidthValue.text = "Largeur de la pilule : ${value.toInt()} dp"
            notifyConfigChanged()
        }

        binding.sliderHeight.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            prefs.pillHeightDp = value.toInt()
            binding.tvHeightValue.text = "Hauteur de la pilule : ${value.toInt()} dp"
            notifyConfigChanged()
        }

        binding.btnResetGeometry.setOnClickListener {
            prefs.pillOffsetYDp = 7
            prefs.pillWidthDp = 224
            prefs.pillHeightDp = 33
            syncGeometrySlidersFromPrefs()
            notifyConfigChanged()
        }
    }

    private fun refreshPermissionsUi() {
        val overlayGranted = Settings.canDrawOverlays(this)
        if (overlayGranted) {
            binding.tvOverlayPermStatus.text = "Autorisé"
            binding.tvOverlayPermStatus.setTextColor(Color.parseColor("#FF00E676"))
            binding.btnGrantOverlay.isEnabled = false
            binding.btnGrantOverlay.text = "OK"
        } else {
            binding.tvOverlayPermStatus.text = "Requis pour afficher la pilule"
            binding.tvOverlayPermStatus.setTextColor(Color.parseColor("#FFFFB300"))
            binding.btnGrantOverlay.isEnabled = true
            binding.btnGrantOverlay.text = "Autoriser"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            binding.rowNotificationPerm.visibility = View.VISIBLE
            val notifGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (notifGranted) {
                binding.tvNotifPermStatus.text = "Autorisé"
                binding.tvNotifPermStatus.setTextColor(Color.parseColor("#FF00E676"))
                binding.btnGrantNotif.isEnabled = false
                binding.btnGrantNotif.text = "OK"
            } else {
                binding.tvNotifPermStatus.text = "Recommandé pour Android 13+"
                binding.tvNotifPermStatus.setTextColor(Color.parseColor("#FFFFB300"))
                binding.btnGrantNotif.isEnabled = true
                binding.btnGrantNotif.text = "Autoriser"
            }
        } else {
            binding.rowNotificationPerm.visibility = View.GONE
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBatteryOpt = pm.isIgnoringBatteryOptimizations(packageName)
        if (ignoringBatteryOpt) {
            binding.tvBatteryOptStatus.text = "Aucune restriction (optimal)"
            binding.tvBatteryOptStatus.setTextColor(Color.parseColor("#FF00E676"))
            binding.btnGrantBatteryOpt.isEnabled = false
            binding.btnGrantBatteryOpt.text = "OK"
        } else {
            binding.tvBatteryOptStatus.text = "Recommandé sur Xiaomi HyperOS"
            binding.tvBatteryOptStatus.setTextColor(Color.parseColor("#A6FFFFFF"))
            binding.btnGrantBatteryOpt.isEnabled = true
            binding.btnGrantBatteryOpt.text = "Configurer"
        }

        binding.tvHeaderStatus.text = when {
            !overlayGranted -> "À autoriser"
            !prefs.serviceEnabled -> "En pause"
            else -> "Actif"
        }
        binding.tvHeaderStatus.setTextColor(
            when {
                !overlayGranted -> Color.parseColor("#FFFFB300")
                !prefs.serviceEnabled -> Color.parseColor("#A6FFFFFF")
                else -> Color.parseColor("#FF00E676")
            }
        )
    }

    private fun updateDashboardTelemetry(telemetry: BatteryTelemetry) {
        val nominal = prefs.nominalMaxWattage
        val previewLeft = if (telemetry.isCharging || telemetry.isPreview) {
            telemetry.tierLabel
        } else {
            when (prefs.labelMode) {
                LabelMode.LIVE_WATTS -> "0,0W"
                LabelMode.TIER_EXACT, LabelMode.ALTERNATING ->
                    if (nominal > 0) "${nominal}W MAX" else "90W MAX"
            }
        }

        binding.tvPreviewWatts.text = previewLeft
        binding.tvPreviewPercent.text = telemetry.formattedExactPercent()

        val stateText = when {
            telemetry.isPreview -> "Aperçu actif"
            telemetry.isCharging -> telemetry.statusBadge
            else -> "Chargeur débranché"
        }

        binding.tvLiveTelemetryLine.text =
            "$stateText • ${telemetry.formattedLiveWatts()} • ${telemetry.formattedCurrentMa()} • ${telemetry.formattedVoltage()} • ${telemetry.formattedTemperature()}"
    }

    private fun syncServiceState() {
        if (prefs.serviceEnabled && Settings.canDrawOverlays(this)) {
            ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_SYNC_STATE)
        }
    }

    private fun notifyConfigChanged() {
        if (Settings.canDrawOverlays(this) && (prefs.serviceEnabled || isPreviewActive)) {
            ChargingOverlayService.sendCommand(this, ChargingOverlayService.ACTION_UPDATE_CONFIG)
        }
    }
}
