package com.cpumaster.monitor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.webkit.JavascriptInterface

class NativeBridge(
    private val activity: MainActivity,
    private val monitor: HardwareMonitor
) {
    private val prefs = activity.getSharedPreferences("cpu_master_prefs", Context.MODE_PRIVATE)

    @JavascriptInterface
    fun getSnapshot(): String {
        return monitor.collectTelemetry().toString()
    }

    @JavascriptInterface
    fun boostMemory(): String {
        return monitor.cleanBackgroundMemory().toString()
    }

    @JavascriptInterface
    fun openUsageAccessSettings() {
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } catch (_: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    @JavascriptInterface
    fun openAppDetails(packageName: String) {
        activity.runOnUiThread {
            try {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:$packageName")
                }
                activity.startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    @JavascriptInterface
    fun openBatterySaverSettings() {
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))
            } catch (_: Exception) {
                activity.startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        }
    }

    @JavascriptInterface
    fun getAlertThreshold(): Int {
        return prefs.getInt("temp_threshold", 44)
    }

    @JavascriptInterface
    fun setAlertThreshold(tempC: Int) {
        prefs.edit().putInt("temp_threshold", tempC.coerceIn(36, 60)).apply()
    }

    @JavascriptInterface
    fun setThemeBars(isDark: Boolean) {
        activity.runOnUiThread {
            activity.applySystemBars(isDark)
        }
    }

    @JavascriptInterface
    fun vibrateAlert() {
        activity.runOnUiThread {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                    vm.defaultVibrator.vibrate(
                        VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    val v = activity.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v.vibrate(VibrationEffect.createOneShot(180, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        v.vibrate(180)
                    }
                }
            } catch (_: Exception) {
            }
        }
    }
}
