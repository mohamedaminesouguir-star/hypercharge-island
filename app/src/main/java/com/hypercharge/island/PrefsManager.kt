package com.hypercharge.island

import android.content.Context
import android.content.SharedPreferences

enum class LabelMode(val key: String) {
    TIER_EXACT("tier_exact"),
    LIVE_WATTS("live_watts"),
    ALTERNATING("alternating");

    companion object {
        fun fromKey(key: String?): LabelMode =
            entries.firstOrNull { it.key == key } ?: TIER_EXACT
    }
}

class PrefsManager(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var serviceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SERVICE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SERVICE_ENABLED, value).apply()

    var maxModeOnly: Boolean
        get() = prefs.getBoolean(KEY_MAX_MODE_ONLY, false)
        set(value) = prefs.edit().putBoolean(KEY_MAX_MODE_ONLY, value).apply()

    var maxModeThresholdWatts: Float
        get() = prefs.getFloat(KEY_MAX_THRESHOLD_WATTS, 20f)
        set(value) = prefs.edit().putFloat(KEY_MAX_THRESHOLD_WATTS, value).apply()

    var labelMode: LabelMode
        get() = LabelMode.fromKey(prefs.getString(KEY_LABEL_MODE, LabelMode.TIER_EXACT.key))
        set(value) = prefs.edit().putString(KEY_LABEL_MODE, value.key).apply()

    /**
     * 0 = Auto detect from measured peak wattage.
     * Non-zero (e.g. 90, 120, 67, 45, 33) = Displays e.g. "90W MAX" whenever fast/max charging is active.
     */
    var nominalMaxWattage: Int
        get() = prefs.getInt(KEY_NOMINAL_MAX_WATTAGE, 90)
        set(value) = prefs.edit().putInt(KEY_NOMINAL_MAX_WATTAGE, value).apply()

    /**
     * Multiplier for dual-cell devices whose BatteryManager reports single-cell voltage or half current.
     * Default 1.0f.
     */
    var powerCalibrationMultiplier: Float
        get() = prefs.getFloat(KEY_POWER_MULTIPLIER, 1.0f)
        set(value) = prefs.edit().putFloat(KEY_POWER_MULTIPLIER, value).apply()

    /**
     * 0 = Auto estimate from CHARGE_COUNTER, fallback 5000 mAh.
     */
    var batteryCapacityMah: Int
        get() = prefs.getInt(KEY_BATTERY_CAPACITY_MAH, 0)
        set(value) = prefs.edit().putInt(KEY_BATTERY_CAPACITY_MAH, value).apply()

    var pillOffsetYDp: Int
        get() = prefs.getInt(KEY_PILL_OFFSET_Y, 7)
        set(value) = prefs.edit().putInt(KEY_PILL_OFFSET_Y, value.coerceIn(0, 64)).apply()

    var pillWidthDp: Int
        get() = prefs.getInt(KEY_PILL_WIDTH, 224)
        set(value) = prefs.edit().putInt(KEY_PILL_WIDTH, value.coerceIn(160, 320)).apply()

    var pillHeightDp: Int
        get() = prefs.getInt(KEY_PILL_HEIGHT, 33)
        set(value) = prefs.edit().putInt(KEY_PILL_HEIGHT, value.coerceIn(24, 48)).apply()

    var centerGapDp: Int
        get() = prefs.getInt(KEY_CENTER_GAP, 26)
        set(value) = prefs.edit().putInt(KEY_CENTER_GAP, value.coerceIn(4, 72)).apply()

    companion object {
        private const val PREFS_NAME = "hypercharge_island_prefs"
        private const val KEY_SERVICE_ENABLED = "service_enabled"
        private const val KEY_MAX_MODE_ONLY = "max_mode_only"
        private const val KEY_MAX_THRESHOLD_WATTS = "max_threshold_watts"
        private const val KEY_LABEL_MODE = "label_mode"
        private const val KEY_NOMINAL_MAX_WATTAGE = "nominal_max_wattage"
        private const val KEY_POWER_MULTIPLIER = "power_multiplier"
        private const val KEY_BATTERY_CAPACITY_MAH = "battery_capacity_mah"
        private const val KEY_PILL_OFFSET_Y = "pill_offset_y"
        private const val KEY_PILL_WIDTH = "pill_width"
        private const val KEY_PILL_HEIGHT = "pill_height"
        private const val KEY_CENTER_GAP = "center_gap"
    }
}
