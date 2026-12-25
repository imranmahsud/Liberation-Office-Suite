package com.liberation.office.core

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages persisted Auto-Rotate ON/OFF state across all 4 Liberation Office activities.
 * When ON: follows full device sensor orientation (Portrait, Landscape, Reverse Landscape).
 * When OFF: locks current orientation and allows manual 1-tap Portrait/Landscape flip
 * while seamlessly re-framing the fixed-size document viewport without altering file formatting.
 */
object AutoRotateController {
    private const val PREFS_NAME = "liberation_display_prefs"
    private const val KEY_AUTO_ROTATE = "auto_rotate_enabled"
    private const val KEY_LOCKED_LANDSCAPE = "locked_landscape"

    private val _autoRotateEnabled = MutableStateFlow(true)
    val autoRotateEnabled: StateFlow<Boolean> = _autoRotateEnabled.asStateFlow()

    private val _isLandscapeLocked = MutableStateFlow(false)
    val isLandscapeLocked: StateFlow<Boolean> = _isLandscapeLocked.asStateFlow()

    private var initialized = false

    fun init(context: Context) {
        if (!initialized) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _autoRotateEnabled.value = prefs.getBoolean(KEY_AUTO_ROTATE, true)
            _isLandscapeLocked.value = prefs.getBoolean(KEY_LOCKED_LANDSCAPE, false)
            initialized = true
        }
    }

    fun applyToActivity(activity: Activity) {
        init(activity)
        val enabled = _autoRotateEnabled.value
        activity.requestedOrientation = if (enabled) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else {
            if (_isLandscapeLocked.value) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }
        }
    }

    fun setAutoRotate(activity: Activity, enabled: Boolean) {
        init(activity)
        val currentIsLandscape =
            activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        _autoRotateEnabled.value = enabled
        if (!enabled) {
            _isLandscapeLocked.value = currentIsLandscape
        }
        persist(activity)
        applyToActivity(activity)
    }

    fun toggleAutoRotate(activity: Activity) {
        setAutoRotate(activity, !_autoRotateEnabled.value)
    }

    fun flipLockedOrientation(activity: Activity) {
        init(activity)
        val currentIsLandscape =
            activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        _autoRotateEnabled.value = false
        _isLandscapeLocked.value = !currentIsLandscape
        persist(activity)
        applyToActivity(activity)
    }

    private fun persist(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_ROTATE, _autoRotateEnabled.value)
            .putBoolean(KEY_LOCKED_LANDSCAPE, _isLandscapeLocked.value)
            .apply()
    }
}
