package com.hypercharge.island

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class BatteryTelemetry(
    val isCharging: Boolean,
    val isFull: Boolean,
    val integerLevel: Int,
    val exactPercent: Double,
    val liveWatts: Double,
    val peakWatts: Double,
    val currentMa: Double,
    val voltageVolts: Double,
    val temperatureCelsius: Double,
    val estimatedMinutesRemaining: Int?,
    val isFastOrMaxCharging: Boolean,
    val tierLabel: String,
    val statusBadge: String,
    val isPreview: Boolean = false
) {
    fun formattedExactPercent(): String {
        val clamped = exactPercent.coerceIn(0.0, 100.0)
        return String.format(Locale.FRANCE, "%.2f%%", clamped)
    }

    fun formattedLiveWatts(): String {
        return String.format(Locale.FRANCE, "%.1fW", liveWatts.coerceAtLeast(0.0))
    }

    fun formattedPeakWatts(): String {
        return String.format(Locale.FRANCE, "%.1fW", peakWatts.coerceAtLeast(0.0))
    }

    fun formattedVoltage(): String {
        return String.format(Locale.FRANCE, "%.2f V", voltageVolts.coerceAtLeast(0.0))
    }

    fun formattedCurrentMa(): String {
        val rounded = currentMa.toInt()
        val prefix = if (isCharging && rounded > 0) "+" else ""
        return "$prefix$rounded mA"
    }

    fun formattedTemperature(): String {
        return String.format(Locale.FRANCE, "%.1f °C", temperatureCelsius)
    }

    fun formattedTimeRemaining(): String {
        if (isFull || integerLevel >= 100) return "Batterie chargée"
        val mins = estimatedMinutesRemaining ?: return "Calcul en cours..."
        if (mins <= 0) return "Presque terminé"
        val h = mins / 60
        val m = mins % 60
        return when {
            h > 0 && m > 0 -> "~${h}h ${m}min restantes"
            h > 0 -> "~${h}h restantes"
            else -> "~${m} min restantes"
        }
    }
}

class BatteryTelemetryEngine(
    private val context: Context,
    private val prefs: PrefsManager
) {
    private val batteryManager: BatteryManager =
        context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

    private var smoothedCurrentMa: Double = 0.0
    private var smoothedWatts: Double = 0.0
    private var peakSessionWatts: Double = 0.0
    private var lastSampleElapsedMs: Long = 0L

    private var lastIntegerLevel: Int = -1
    private var fractionalPercent: Double = -1.0
    private var lastChargeCounterUah: Long = -1L
    private var learnedCapacityMah: Double = 5000.0

    private var wasCharging: Boolean = false
    private var previewPercent: Double = 44.24

    fun resetSession() {
        peakSessionWatts = 0.0
        smoothedCurrentMa = 0.0
        smoothedWatts = 0.0
        lastSampleElapsedMs = 0L
        lastIntegerLevel = -1
        fractionalPercent = -1.0
        lastChargeCounterUah = -1L
    }

    fun sample(previewMode: Boolean = false): BatteryTelemetry {
        if (previewMode) {
            return samplePreview()
        }

        val nowMs = SystemClock.elapsedRealtime()
        val intent: Intent? = context.registerReceiver(
            null,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        )

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isFull = status == BatteryManager.BATTERY_STATUS_FULL
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            (isFull && plugged != 0)

        if (isCharging && !wasCharging) {
            resetSession()
        }
        wasCharging = isCharging

        val rawLevel = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val rawScale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val integerLevel = if (rawScale > 0) ((rawLevel * 100) / rawScale).coerceIn(0, 100) else 0

        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        val voltageVolts = if (voltageMv > 100) voltageMv / 1000.0 else voltageMv.toDouble()

        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempCelsius = tempTenths / 10.0

        val instantCurrentMa = readNormalizedCurrentMa(isCharging)
        val multiplier = prefs.powerCalibrationMultiplier.toDouble().coerceIn(0.5, 4.0)

        // Try reading USB input power directly if kernel exposes it, else battery V * I
        val rawBatteryWatts = abs(voltageVolts * (instantCurrentMa / 1000.0)) * multiplier
        val usbWatts = readOptionalUsbInputWatts()
        val measuredWatts = when {
            !isCharging -> 0.0
            usbWatts != null && usbWatts > rawBatteryWatts * 1.05 && usbWatts <= 240.0 -> usbWatts
            else -> rawBatteryWatts
        }

        // Smooth current and watts with light EMA so numbers are stable yet responsive
        if (smoothedCurrentMa == 0.0 || !isCharging) {
            smoothedCurrentMa = instantCurrentMa
            smoothedWatts = measuredWatts
        } else {
            smoothedCurrentMa = smoothedCurrentMa * 0.65 + instantCurrentMa * 0.35
            smoothedWatts = smoothedWatts * 0.60 + measuredWatts * 0.40
        }

        if (isCharging && smoothedWatts > peakSessionWatts && smoothedWatts < 250.0) {
            peakSessionWatts = smoothedWatts
        }

        val dtMs = if (lastSampleElapsedMs > 0L) (nowMs - lastSampleElapsedMs).coerceIn(0L, 5000L) else 0L
        lastSampleElapsedMs = nowMs

        val exactPct = computeExactPercentage(
            integerLevel = integerLevel,
            isCharging = isCharging,
            isFull = isFull,
            currentMa = smoothedCurrentMa,
            dtMs = dtMs
        )

        val threshold = prefs.maxModeThresholdWatts.toDouble()
        val xiaomiQuickCharge = readXiaomiQuickChargeType()
        val isFastOrMax = isCharging && (
            smoothedWatts >= threshold ||
                peakSessionWatts >= threshold ||
                xiaomiQuickCharge >= 2
            )

        val tierLabel = resolveTierLabel(
            isCharging = isCharging,
            liveWatts = smoothedWatts,
            peakWatts = peakSessionWatts,
            isFastOrMax = isFastOrMax,
            xiaomiQuickCharge = xiaomiQuickCharge
        )

        val statusBadge = when {
            isFull || integerLevel >= 100 -> "Charge complète"
            !isCharging -> "Débranché"
            peakSessionWatts >= 70.0 || (isFastOrMax && prefs.nominalMaxWattage >= 90) -> "HyperCharge Max"
            isFastOrMax -> "Charge Rapide"
            else -> "Charge Standard"
        }

        val remainingMinutes = computeRemainingMinutes(
            isCharging = isCharging,
            isFull = isFull,
            exactPct = exactPct,
            currentMa = smoothedCurrentMa
        )

        return BatteryTelemetry(
            isCharging = isCharging,
            isFull = isFull,
            integerLevel = integerLevel,
            exactPercent = exactPct,
            liveWatts = smoothedWatts,
            peakWatts = peakSessionWatts,
            currentMa = smoothedCurrentMa,
            voltageVolts = voltageVolts,
            temperatureCelsius = tempCelsius,
            estimatedMinutesRemaining = remainingMinutes,
            isFastOrMaxCharging = isFastOrMax,
            tierLabel = tierLabel,
            statusBadge = statusBadge,
            isPreview = false
        )
    }

    private fun samplePreview(): BatteryTelemetry {
        previewPercent += 0.01
        if (previewPercent >= 99.99) previewPercent = 44.24

        val nominal = prefs.nominalMaxWattage
        val previewLabel = when (prefs.labelMode) {
            LabelMode.LIVE_WATTS -> "74,6W"
            LabelMode.TIER_EXACT, LabelMode.ALTERNATING -> {
                if (nominal > 0) "${nominal}W MAX" else "90W MAX"
            }
        }

        return BatteryTelemetry(
            isCharging = true,
            isFull = false,
            integerLevel = previewPercent.toInt(),
            exactPercent = previewPercent,
            liveWatts = 74.6,
            peakWatts = 86.4,
            currentMa = 8120.0,
            voltageVolts = 9.19,
            temperatureCelsius = 35.8,
            estimatedMinutesRemaining = 16,
            isFastOrMaxCharging = true,
            tierLabel = previewLabel,
            statusBadge = "Aperçu HyperCharge",
            isPreview = true
        )
    }

    private fun readNormalizedCurrentMa(isCharging: Boolean): Double {
        val rawNow = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val rawAvg = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE)

        val chosenRaw = when {
            rawNow != Int.MIN_VALUE && rawNow != 0 -> rawNow
            rawAvg != Int.MIN_VALUE && rawAvg != 0 -> rawAvg
            else -> 0
        }

        val absRaw = abs(chosenRaw).toDouble()
        // Most Android devices report microamperes (µA). Some kernels report milliamperes (mA).
        // Charging current is rarely under 30 mA and never above 25,000 mA (25 A).
        val ma = if (absRaw > 25_000.0) absRaw / 1000.0 else absRaw
        return if (isCharging) ma else -ma
    }

    private fun computeExactPercentage(
        integerLevel: Int,
        isCharging: Boolean,
        isFull: Boolean,
        currentMa: Double,
        dtMs: Long
    ): Double {
        if (isFull || integerLevel >= 100) {
            lastIntegerLevel = 100
            fractionalPercent = 100.0
            return 100.0
        }

        // Read hardware fuel gauge charge counter (µAh)
        val chargeCounterUah = batteryManager
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            .toLong()

        val configuredCap = prefs.batteryCapacityMah
        if (configuredCap in 1500..12000) {
            learnedCapacityMah = configuredCap.toDouble()
        } else if (chargeCounterUah > 100_000L && integerLevel in 5..99) {
            val estimatedCap = (chargeCounterUah / 1000.0) / (integerLevel / 100.0)
            if (estimatedCap in 2000.0..10000.0) {
                learnedCapacityMah = learnedCapacityMah * 0.9 + estimatedCap * 0.1
            }
        }

        val levelChanged = lastIntegerLevel != integerLevel
        val minBound = integerLevel.toDouble()
        val maxBound = (integerLevel + 0.99).coerceAtMost(99.99)

        if (fractionalPercent < 0.0 || abs(fractionalPercent - integerLevel) > 1.5) {
            // Initialize from charge_counter fractional part if plausible, else start at integerLevel.00
            val counterPct = if (chargeCounterUah > 100_000L && learnedCapacityMah > 1000.0) {
                ((chargeCounterUah / 1000.0) / learnedCapacityMah) * 100.0
            } else {
                integerLevel.toDouble()
            }
            fractionalPercent = if (counterPct in minBound..maxBound) counterPct else minBound
        } else if (levelChanged) {
            fractionalPercent = if (integerLevel > lastIntegerLevel) {
                max(minBound, min(fractionalPercent, minBound + 0.05))
            } else {
                min(maxBound, fractionalPercent)
            }
        } else if (isCharging && currentMa > 20.0 && dtMs > 0L) {
            // If charge_counter itself ticked upward, blend toward it; always integrate real Coulomb flow
            val dtHours = dtMs / 3_600_000.0
            val deltaPct = (currentMa * dtHours / learnedCapacityMah.coerceAtLeast(2500.0)) * 100.0
            fractionalPercent += deltaPct

            if (chargeCounterUah > lastChargeCounterUah && lastChargeCounterUah > 0L) {
                val counterPct = ((chargeCounterUah / 1000.0) / learnedCapacityMah) * 100.0
                if (counterPct in fractionalPercent..maxBound) {
                    fractionalPercent = fractionalPercent * 0.6 + counterPct * 0.4
                }
            }
        }

        lastIntegerLevel = integerLevel
        if (chargeCounterUah > 0L) {
            lastChargeCounterUah = chargeCounterUah
        }

        fractionalPercent = fractionalPercent.coerceIn(minBound, maxBound)
        return fractionalPercent
    }

    private fun resolveTierLabel(
        isCharging: Boolean,
        liveWatts: Double,
        peakWatts: Double,
        isFastOrMax: Boolean,
        xiaomiQuickCharge: Int
    ): String {
        if (!isCharging) return "0W"

        val nominal = prefs.nominalMaxWattage
        val effectivePeak = max(liveWatts, peakWatts)

        val tierString = when {
            nominal > 0 && isFastOrMax -> "${nominal}W MAX"
            effectivePeak >= 102.0 -> "120W MAX"
            effectivePeak >= 74.0 -> "90W MAX"
            effectivePeak >= 54.0 -> "67W MAX"
            effectivePeak >= 38.0 -> "45W MAX"
            effectivePeak >= 26.0 -> "33W MAX"
            effectivePeak >= 16.0 -> "18W FAST"
            xiaomiQuickCharge >= 4 -> if (nominal > 0) "${nominal}W MAX" else "90W MAX"
            xiaomiQuickCharge >= 3 -> "67W MAX"
            xiaomiQuickCharge >= 2 -> "33W MAX"
            else -> "${effectivePeak.toInt().coerceAtLeast(1)}W"
        }

        return when (prefs.labelMode) {
            LabelMode.TIER_EXACT -> tierString
            LabelMode.LIVE_WATTS -> String.format(Locale.FRANCE, "%.1fW", liveWatts.coerceAtLeast(0.0))
            LabelMode.ALTERNATING -> {
                val showLive = ((SystemClock.elapsedRealtime() / 4000L) % 2L) == 1L
                if (showLive) {
                    String.format(Locale.FRANCE, "%.1fW", liveWatts.coerceAtLeast(0.0))
                } else {
                    tierString
                }
            }
        }
    }

    private fun computeRemainingMinutes(
        isCharging: Boolean,
        isFull: Boolean,
        exactPct: Double,
        currentMa: Double
    ): Int? {
        if (!isCharging || isFull || exactPct >= 100.0) return 0

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val osMillis = batteryManager.computeChargeTimeRemaining()
            if (osMillis > 0L) {
                return (osMillis / 60_000L).toInt().coerceAtLeast(1)
            }
        }

        if (currentMa < 100.0) return null
        val remainingMah = ((100.0 - exactPct) / 100.0) * learnedCapacityMah.coerceAtLeast(2500.0)
        // Add a modest 15% taper factor for CV phase near 80-100%
        val hours = (remainingMah / currentMa) * 1.15
        return (hours * 60.0).toInt().coerceIn(1, 600)
    }

    private fun readOptionalUsbInputWatts(): Double? {
        val voltageUv = readSysfsLong("/sys/class/power_supply/usb/voltage_now") ?: return null
        val currentUa = readSysfsLong("/sys/class/power_supply/usb/current_now") ?: return null
        if (voltageUv <= 0L || currentUa == 0L) return null
        val volts = if (voltageUv > 100_000L) voltageUv / 1_000_000.0 else voltageUv / 1000.0
        val amps = abs(currentUa).let { if (it > 25_000L) it / 1_000_000.0 else it / 1000.0 }
        val watts = volts * amps
        return if (watts in 1.0..240.0) watts else null
    }

    private fun readXiaomiQuickChargeType(): Int {
        val qc = readSysfsLong("/sys/class/power_supply/usb/quick_charge_type")
            ?: readSysfsLong("/sys/class/power_supply/battery/quick_charge_type")
        return qc?.toInt() ?: 0
    }

    private fun readSysfsLong(path: String): Long? {
        return try {
            val file = File(path)
            if (file.canRead()) {
                file.readText().trim().toLongOrNull()
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }
}
