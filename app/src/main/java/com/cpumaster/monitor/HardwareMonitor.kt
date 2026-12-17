package com.cpumaster.monitor

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class HardwareMonitor(private val context: Context) {

    private var prevCpuTotal: Long = -1L
    private var prevCpuIdle: Long = -1L

    private fun round1(v: Double): Double = (v * 10.0).roundToInt() / 10.0
    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    fun collectTelemetry(): JSONObject {
        val root = JSONObject()
        root.put("timestamp", System.currentTimeMillis())
        root.put("cpu", readCpuInfo())
        root.put("battery", readBatteryInfo())
        root.put("memory", readMemoryInfo())
        root.put("storage", readStorageInfo())
        root.put("apps", readRecentApps())
        root.put("device", readDeviceInfo())
        return root
    }

    private fun readCpuInfo(): JSONObject {
        val obj = JSONObject()
        val coreCount = max(1, Runtime.getRuntime().availableProcessors())
        obj.put("coreCount", coreCount)

        val coresArr = JSONArray()
        var freqSumMHz = 0.0
        var activeFreqCount = 0
        var ratioSum = 0.0
        var ratioCount = 0

        for (i in 0 until coreCount) {
            val curKhz = readLongFile("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq")
            val maxKhz = readLongFile("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                ?: readLongFile("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_max_freq")
            val minKhz = readLongFile("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_min_freq")
                ?: readLongFile("/sys/devices/system/cpu/cpu$i/cpufreq/scaling_min_freq")
                ?: 0L
            val online = readLongFile("/sys/devices/system/cpu/cpu$i/online")

            val c = JSONObject()
            c.put("index", i + 1)
            c.put("online", online == null || online == 1L)

            if (curKhz != null && curKhz > 0) {
                val curMhz = (curKhz / 1000.0).roundToInt()
                val maxMhz = if (maxKhz != null && maxKhz > 0) (maxKhz / 1000.0).roundToInt() else curMhz
                val minMhz = (minKhz / 1000.0).roundToInt()
                val denom = max(1, maxMhz - minMhz)
                val pct = if (maxMhz > minMhz) {
                    min(100.0, max(5.0, ((curMhz - minMhz).toDouble() / denom) * 100.0))
                } else {
                    min(100.0, (curMhz.toDouble() / max(1, maxMhz)) * 100.0)
                }

                c.put("curMhz", curMhz)
                c.put("maxMhz", maxMhz)
                c.put("usagePct", pct.roundToInt())
                c.put("readable", true)

                freqSumMHz += curMhz
                activeFreqCount++
                ratioSum += pct
                ratioCount++
            } else {
                c.put("curMhz", JSONObject.NULL)
                c.put("maxMhz", if (maxKhz != null && maxKhz > 0) (maxKhz / 1000.0).roundToInt() else JSONObject.NULL)
                c.put("usagePct", JSONObject.NULL)
                c.put("readable", false)
            }
            coresArr.put(c)
        }

        val procUsage = readProcStatUsage()
        val usagePct: Int?
        val usageSource: String
        when {
            procUsage != null -> {
                usagePct = procUsage.roundToInt()
                usageSource = "/proc/stat"
            }
            ratioCount > 0 -> {
                usagePct = (ratioSum / ratioCount).roundToInt()
                usageSource = "ความถี่แกน CPU จริง"
            }
            else -> {
                usagePct = null
                usageSource = "ระบบจำกัดสิทธิ์อ่าน CPU"
            }
        }

        obj.put("usagePct", usagePct ?: JSONObject.NULL)
        obj.put("usageSource", usageSource)
        obj.put(
            "avgGhz",
            if (activeFreqCount > 0) round2((freqSumMHz / activeFreqCount) / 1000.0)
            else JSONObject.NULL
        )
        obj.put("cores", coresArr)

        val cpuTemp = readCpuThermalTemp()
        obj.put("tempC", cpuTemp ?: JSONObject.NULL)

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val status = pm.currentThermalStatus
            obj.put("thermalStatusCode", status)
            obj.put("thermalStatusText", thermalStatusLabel(status))
        } else {
            obj.put("thermalStatusCode", -1)
            obj.put("thermalStatusText", "ปกติ")
        }

        return obj
    }

    private fun readProcStatUsage(): Double? {
        return try {
            val line = File("/proc/stat").bufferedReader().use { it.readLine() } ?: return null
            if (!line.startsWith("cpu ")) return null
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 5) return null
            val user = parts[1].toLong()
            val nice = parts[2].toLong()
            val system = parts[3].toLong()
            val idle = parts[4].toLong()
            val iowait = parts.getOrNull(5)?.toLongOrNull() ?: 0L
            val irq = parts.getOrNull(6)?.toLongOrNull() ?: 0L
            val softirq = parts.getOrNull(7)?.toLongOrNull() ?: 0L
            val steal = parts.getOrNull(8)?.toLongOrNull() ?: 0L

            val total = user + nice + system + idle + iowait + irq + softirq + steal
            val idleAll = idle + iowait

            val result = if (prevCpuTotal >= 0 && total > prevCpuTotal) {
                val deltaTotal = total - prevCpuTotal
                val deltaIdle = idleAll - prevCpuIdle
                min(100.0, max(0.0, ((deltaTotal - deltaIdle).toDouble() / deltaTotal) * 100.0))
            } else {
                null
            }
            prevCpuTotal = total
            prevCpuIdle = idleAll
            result
        } catch (_: Exception) {
            null
        }
    }

    private fun readCpuThermalTemp(): Double? {
        val preferredKeywords = listOf("cpu", "tsens", "soc", "mtktscpu", "exynos", "ap_therm", "big", "little", "core")
        var fallbackTemp: Double? = null

        try {
            val thermalDir = File("/sys/class/thermal")
            val zones = thermalDir.listFiles { f -> f.name.startsWith("thermal_zone") } ?: return null
            for (zone in zones) {
                val typeStr = try {
                    File(zone, "type").readText().trim().lowercase()
                } catch (_: Exception) {
                    ""
                }
                val raw = readLongFile(File(zone, "temp").absolutePath) ?: continue
                val tempC = when {
                    raw > 1000 -> raw / 1000.0
                    raw > 100 -> raw / 10.0
                    else -> raw.toDouble()
                }
                if (tempC < 15.0 || tempC > 115.0) continue

                if (preferredKeywords.any { typeStr.contains(it) }) {
                    return round1(tempC)
                }
                if (fallbackTemp == null && !typeStr.contains("battery") && !typeStr.contains("bms")) {
                    fallbackTemp = round1(tempC)
                }
            }
        } catch (_: Exception) {
            return null
        }
        return fallbackTemp
    }

    private fun thermalStatusLabel(code: Int): String = when (code) {
        PowerManager.THERMAL_STATUS_NONE -> "ปกติ"
        PowerManager.THERMAL_STATUS_LIGHT -> "อุ่นเล็กน้อย"
        PowerManager.THERMAL_STATUS_MODERATE -> "อุ่นปานกลาง"
        PowerManager.THERMAL_STATUS_SEVERE -> "ร้อน (เริ่มลดความเร็ว)"
        PowerManager.THERMAL_STATUS_CRITICAL -> "ร้อนจัด"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "วิกฤต"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "เสี่ยงดับเครื่อง"
        else -> "ปกติ"
    }

    private fun readBatteryInfo(): JSONObject {
        val obj = JSONObject()
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager

        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) ((level * 100.0) / scale).roundToInt() else 0

        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val plugText = when {
            status == BatteryManager.BATTERY_STATUS_FULL -> "ชาร์จเต็มแล้ว"
            plugged == BatteryManager.BATTERY_PLUGGED_AC -> "ชาร์จไฟบ้าน (AC)"
            plugged == BatteryManager.BATTERY_PLUGGED_USB -> "ชาร์จผ่าน USB"
            plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS -> "ชาร์จไร้สาย"
            else -> "ใช้พลังงานแบตเตอรี่"
        }

        val tempRaw = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        val tempC = if (tempRaw != Int.MIN_VALUE) round1(tempRaw / 10.0) else null

        val voltRaw = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) ?: -1
        val voltageV = when {
            voltRaw > 100 -> round2(voltRaw / 1000.0)
            voltRaw > 0 -> round2(voltRaw.toDouble())
            else -> null
        }

        val healthCode = intent?.getIntExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_UNKNOWN)
            ?: BatteryManager.BATTERY_HEALTH_UNKNOWN
        val healthText = when (healthCode) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "ดี (ปกติ)"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "ร้อนเกินไป"
            BatteryManager.BATTERY_HEALTH_DEAD -> "แบตเตอรี่เสื่อม"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "แรงดันเกิน"
            BatteryManager.BATTERY_HEALTH_COLD -> "เย็นเกินไป"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "ผิดปกติ"
            else -> "ไม่ระบุ"
        }

        val technology = intent?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "—"

        val rawCurrent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        val currentMa: Int? = if (rawCurrent != Int.MIN_VALUE && rawCurrent != 0) {
            if (abs(rawCurrent) > 10000) rawCurrent / 1000 else rawCurrent
        } else {
            null
        }

        val chargeCounterUah = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val remainingMah: Int? = if (chargeCounterUah != Int.MIN_VALUE && chargeCounterUah > 0) {
            chargeCounterUah / 1000
        } else {
            null
        }

        val powerW: Double? = if (voltageV != null && currentMa != null) {
            round2((abs(currentMa) / 1000.0) * voltageV)
        } else {
            null
        }

        var estMinutes: Long? = null
        if (isCharging && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ms = bm.computeChargeTimeRemaining()
            if (ms > 0) estMinutes = ms / 60000L
        } else if (!isCharging && remainingMah != null && currentMa != null && abs(currentMa) >= 20) {
            val hours = remainingMah.toDouble() / abs(currentMa).toDouble()
            if (hours in 0.05..200.0) {
                estMinutes = (hours * 60.0).toLong()
            }
        }

        obj.put("levelPct", pct)
        obj.put("isCharging", isCharging)
        obj.put("plugText", plugText)
        obj.put("tempC", tempC ?: JSONObject.NULL)
        obj.put("voltageV", voltageV ?: JSONObject.NULL)
        obj.put("currentMa", currentMa ?: JSONObject.NULL)
        obj.put("powerW", powerW ?: JSONObject.NULL)
        obj.put("remainingMah", remainingMah ?: JSONObject.NULL)
        obj.put("healthText", healthText)
        obj.put("healthGood", healthCode == BatteryManager.BATTERY_HEALTH_GOOD)
        obj.put("technology", technology)
        obj.put("estMinutes", estMinutes ?: JSONObject.NULL)
        return obj
    }

    private fun readMemoryInfo(): JSONObject {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)

        val gb = 1024.0 * 1024.0 * 1024.0
        val totalGb = mi.totalMem / gb
        val availGb = mi.availMem / gb
        val usedGb = max(0.0, totalGb - availGb)
        val usedPct = if (mi.totalMem > 0) ((usedGb / totalGb) * 100.0).roundToInt() else 0

        return JSONObject().apply {
            put("totalGb", round2(totalGb))
            put("usedGb", round2(usedGb))
            put("availGb", round2(availGb))
            put("usedPct", usedPct)
            put("lowMemory", mi.lowMemory)
            put("availBytes", mi.availMem)
        }
    }

    private fun readStorageInfo(): JSONObject {
        val stat = StatFs(Environment.getDataDirectory().path)
        val totalBytes = stat.totalBytes
        val availBytes = stat.availableBytes
        val usedBytes = max(0L, totalBytes - availBytes)

        val gb = 1000.0 * 1000.0 * 1000.0
        val totalGb = totalBytes / gb
        val usedGb = usedBytes / gb
        val availGb = availBytes / gb
        val usedPct = if (totalBytes > 0) ((usedBytes.toDouble() / totalBytes.toDouble()) * 100.0).roundToInt() else 0

        return JSONObject().apply {
            put("totalGb", round1(totalGb))
            put("usedGb", round1(usedGb))
            put("availGb", round1(availGb))
            put("usedPct", usedPct)
        }
    }

    fun hasUsageStatsPermission(): Boolean {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                context.packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    @Suppress("DEPRECATION")
    private fun readRecentApps(): JSONObject {
        val res = JSONObject()
        val granted = hasUsageStatsPermission()
        res.put("permissionGranted", granted)
        val list = JSONArray()

        if (granted) {
            try {
                val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val endTime = System.currentTimeMillis()
                val startTime = endTime - 1000L * 60L * 60L * 24L
                val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime)
                val pm = context.packageManager

                val merged = LinkedHashMap<String, Pair<Long, Long>>()
                stats?.forEach { u ->
                    if (u.packageName == context.packageName) return@forEach
                    if (u.totalTimeInForeground <= 0L && u.lastTimeUsed <= 0L) return@forEach
                    val prev = merged[u.packageName]
                    if (prev == null) {
                        merged[u.packageName] = Pair(u.lastTimeUsed, u.totalTimeInForeground)
                    } else {
                        merged[u.packageName] = Pair(
                            max(prev.first, u.lastTimeUsed),
                            prev.second + u.totalTimeInForeground
                        )
                    }
                }

                val sorted = merged.entries
                    .filter { it.value.first > startTime }
                    .sortedByDescending { it.value.first }

                var count = 0
                for ((pkg, pair) in sorted) {
                    if (count >= 12) break
                    val appInfo = try {
                        pm.getApplicationInfo(pkg, 0)
                    } catch (_: PackageManager.NameNotFoundException) {
                        continue
                    }
                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val hasLauncher = pm.getLaunchIntentForPackage(pkg) != null
                    if (isSystem && !hasLauncher) continue

                    val label = pm.getApplicationLabel(appInfo).toString()
                    val item = JSONObject().apply {
                        put("name", label)
                        put("packageName", pkg)
                        put("foregroundMin", round1(pair.second / 60000.0))
                        put("lastUsedAgoMin", max(0L, (endTime - pair.first) / 60000L))
                    }
                    list.put(item)
                    count++
                }
            } catch (_: Exception) {
            }
        }

        res.put("items", list)
        return res
    }

    private fun readDeviceInfo(): JSONObject {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.ifBlank { Build.HARDWARE }
        } else {
            Build.HARDWARE
        }
        val uptimeSec = SystemClock.elapsedRealtime() / 1000L

        return JSONObject().apply {
            put("brand", Build.MANUFACTURER.replaceFirstChar { it.uppercase() })
            put("model", Build.MODEL)
            put("androidVersion", Build.VERSION.RELEASE)
            put("sdkInt", Build.VERSION.SDK_INT)
            put("soc", soc)
            put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "—")
            put("powerSaveMode", pm.isPowerSaveMode)
            put("uptimeSec", uptimeSec)
        }
    }

    @Suppress("DEPRECATION")
    fun cleanBackgroundMemory(): JSONObject {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val before = ActivityManager.MemoryInfo()
        am.getMemoryInfo(before)

        var attempted = 0
        try {
            val pm = context.packageManager
            val packages = pm.getInstalledApplications(PackageManager.GET_META_DATA)
            for (app in packages) {
                if (app.packageName == context.packageName) continue
                val isSystem = (app.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                if (!isSystem) {
                    am.killBackgroundProcesses(app.packageName)
                    attempted++
                }
            }
        } catch (_: Exception) {
        }

        System.gc()
        val after = ActivityManager.MemoryInfo()
        am.getMemoryInfo(after)

        val freedBytes = max(0L, after.availMem - before.availMem)
        val freedMb = (freedBytes / (1024.0 * 1024.0)).roundToInt()

        return JSONObject().apply {
            put("freedMb", freedMb)
            put("attemptedApps", attempted)
            put("availGbAfter", round2(after.availMem / (1024.0 * 1024.0 * 1024.0)))
        }
    }

    private fun readLongFile(path: String): Long? {
        return try {
            File(path).readText().trim().toLongOrNull()
        } catch (_: Exception) {
            null
        }
    }
}
