package org.zero.browser

import android.content.SharedPreferences
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

internal enum class ShieldStatCategory(val prefKey: String) {
    ADS("privacy_ads_blocked"),
    SCRIPTS_TRACKERS("privacy_scripts_blocked"),
    COOKIES("privacy_cookies_blocked"),
    TRACKING_PARAMS("privacy_tracking_parameters_removed"),
    HTTPS_UPGRADES("privacy_https_upgrades")
}

internal data class DailyShieldActivity(
    val dateIso: String,
    val shortLabel: String,
    val ads: Long,
    val trackers: Long,
    val cookies: Long,
    val httpsUpgrades: Long
) {
    val total: Long get() = ads + trackers + cookies + httpsUpgrades
}

internal data class ShieldDashboardSnapshot(
    val adsBlocked: Long,
    val scriptsBlocked: Long,
    val cookiesBlocked: Long,
    val paramsRemoved: Long,
    val httpsUpgrades: Long,
    val weeklyActivity: List<DailyShieldActivity>
) {
    val trackersBlocked: Long get() = scriptsBlocked + paramsRemoved
    val totalBlocked: Long get() = adsBlocked + trackersBlocked + cookiesBlocked + httpsUpgrades

    /**
     * Conservative estimate derived solely from persisted real block counts:
     * - Ad request ~48 KB & 110 ms saved
     * - Tracker/script ~24 KB & 85 ms saved
     * - Tracking query param ~0.2 KB
     * - Stripped tracker cookie ~0.6 KB & 2 ms
     */
    val estimatedDataSavedBytes: Long
        get() = (adsBlocked * 48L * 1024L) +
            (scriptsBlocked * 24L * 1024L) +
            (cookiesBlocked * 600L) +
            (paramsRemoved * 200L)

    val estimatedTimeSavedMs: Long
        get() = (adsBlocked * 110L) +
            (scriptsBlocked * 85L) +
            (cookiesBlocked * 2L)
}

/**
 * Persists real privacy & shield counters alongside a rolling 14-day per-day breakdown
 * so the Protection Dashboard renders honest historical metrics without blocking the UI thread
 * on every single blocked network subresource.
 */
internal object PrivacyDashboardStats {

    private const val DAILY_HISTORY_KEY = "privacy_daily_activity_v1"
    private const val MAX_STORED_DAYS = 14
    private val DAY_LABEL_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("EEE", Locale.US)

    private data class DayCounts(
        var ads: Long = 0L,
        var scripts: Long = 0L,
        var cookies: Long = 0L,
        var params: Long = 0L,
        var https: Long = 0L
    )

    private val lock = Any()
    private val pendingIncrements = mutableMapOf<ShieldStatCategory, Long>()
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            listener()
        }
    }

    fun queueIncrement(category: ShieldStatCategory, delta: Long = 1L) {
        if (delta <= 0L) return
        synchronized(lock) {
            pendingIncrements[category] = (pendingIncrements[category] ?: 0L) + delta
        }
        notifyListeners()
    }

    fun flushPending(prefs: SharedPreferences, today: LocalDate = LocalDate.now()) {
        val batch: Map<ShieldStatCategory, Long>
        synchronized(lock) {
            if (pendingIncrements.isEmpty()) return
            batch = pendingIncrements.toMap()
            pendingIncrements.clear()
        }
        applyBatch(prefs, batch, today)
    }

    fun recordImmediate(
        prefs: SharedPreferences,
        category: ShieldStatCategory,
        delta: Long = 1L,
        today: LocalDate = LocalDate.now()
    ) {
        if (delta <= 0L) return
        applyBatch(prefs, mapOf(category to delta), today)
    }

    private fun parseDailyMap(raw: String?): MutableMap<LocalDate, DayCounts> {
        val map = linkedMapOf<LocalDate, DayCounts>()
        if (raw.isNullOrBlank()) return map
        for (entry in raw.split(';')) {
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val date = runCatching { LocalDate.parse(entry.substring(0, eq)) }.getOrNull() ?: continue
            val nums = entry.substring(eq + 1).split(',')
            if (nums.size < 5) continue
            map[date] = DayCounts(
                ads = nums[0].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                scripts = nums[1].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                cookies = nums[2].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                params = nums[3].toLongOrNull()?.coerceAtLeast(0L) ?: 0L,
                https = nums[4].toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            )
        }
        return map
    }

    private fun encodeDailyMap(map: Map<LocalDate, DayCounts>): String {
        return map.entries
            .sortedBy { it.key }
            .joinToString(";") { (date, c) ->
                "$date=${c.ads},${c.scripts},${c.cookies},${c.params},${c.https}"
            }
    }

    private fun applyBatch(
        prefs: SharedPreferences,
        batch: Map<ShieldStatCategory, Long>,
        today: LocalDate
    ) {
        synchronized(lock) {
            val editor = prefs.edit()
            for ((category, delta) in batch) {
                val updated = prefs.getLong(category.prefKey, 0L) + delta
                editor.putLong(category.prefKey, updated)
            }

            val dailyMap = parseDailyMap(prefs.getString(DAILY_HISTORY_KEY, null))
            val dayCounts = dailyMap.getOrPut(today) { DayCounts() }
            for ((category, delta) in batch) {
                when (category) {
                    ShieldStatCategory.ADS -> dayCounts.ads += delta
                    ShieldStatCategory.SCRIPTS_TRACKERS -> dayCounts.scripts += delta
                    ShieldStatCategory.COOKIES -> dayCounts.cookies += delta
                    ShieldStatCategory.TRACKING_PARAMS -> dayCounts.params += delta
                    ShieldStatCategory.HTTPS_UPGRADES -> dayCounts.https += delta
                }
            }

            pruneOldDays(dailyMap, today)
            editor.putString(DAILY_HISTORY_KEY, encodeDailyMap(dailyMap))
            editor.apply()
        }
        notifyListeners()
    }

    fun readSnapshot(
        prefs: SharedPreferences,
        today: LocalDate = LocalDate.now()
    ): ShieldDashboardSnapshot {
        flushPending(prefs, today)
        synchronized(lock) {
            val ads = prefs.getLong(ShieldStatCategory.ADS.prefKey, 0L)
            val scripts = prefs.getLong(ShieldStatCategory.SCRIPTS_TRACKERS.prefKey, 0L)
            val cookies = prefs.getLong(ShieldStatCategory.COOKIES.prefKey, 0L)
            val params = prefs.getLong(ShieldStatCategory.TRACKING_PARAMS.prefKey, 0L)
            val https = prefs.getLong(ShieldStatCategory.HTTPS_UPGRADES.prefKey, 0L)

            val dailyMap = parseDailyMap(prefs.getString(DAILY_HISTORY_KEY, null))

            val weekly = (6 downTo 0).map { offset ->
                val day = today.minusDays(offset.toLong())
                val counts = dailyMap[day]
                DailyShieldActivity(
                    dateIso = day.toString(),
                    shortLabel = if (offset == 0) "Today" else day.format(DAY_LABEL_FORMAT),
                    ads = counts?.ads ?: 0L,
                    trackers = (counts?.scripts ?: 0L) + (counts?.params ?: 0L),
                    cookies = counts?.cookies ?: 0L,
                    httpsUpgrades = counts?.https ?: 0L
                )
            }

            return ShieldDashboardSnapshot(
                adsBlocked = ads,
                scriptsBlocked = scripts,
                cookiesBlocked = cookies,
                paramsRemoved = params,
                httpsUpgrades = https,
                weeklyActivity = weekly
            )
        }
    }

    fun reset(prefs: SharedPreferences) {
        synchronized(lock) {
            pendingIncrements.clear()
            prefs.edit()
                .putLong(ShieldStatCategory.ADS.prefKey, 0L)
                .putLong(ShieldStatCategory.SCRIPTS_TRACKERS.prefKey, 0L)
                .putLong(ShieldStatCategory.COOKIES.prefKey, 0L)
                .putLong(ShieldStatCategory.TRACKING_PARAMS.prefKey, 0L)
                .putLong(ShieldStatCategory.HTTPS_UPGRADES.prefKey, 0L)
                .remove(DAILY_HISTORY_KEY)
                .apply()
        }
        notifyListeners()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        return when {
            kb < 1024.0 -> String.format(Locale.US, "%.0f KB", kb.coerceAtLeast(1.0))
            kb < 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f MB", kb / 1024.0)
            else -> String.format(Locale.US, "%.2f GB", kb / (1024.0 * 1024.0))
        }
    }

    fun formatDuration(ms: Long): String {
        if (ms <= 0L) return "0.0s"
        val seconds = ms / 1000.0
        return when {
            seconds < 60.0 -> String.format(Locale.US, "%.1fs", seconds)
            seconds < 3600.0 -> {
                val mins = (seconds / 60).toInt()
                val remSec = (seconds % 60).toInt()
                "${mins}m ${remSec}s"
            }
            else -> {
                val hrs = (seconds / 3600).toInt()
                val mins = ((seconds % 3600) / 60).toInt()
                "${hrs}h ${mins}m"
            }
        }
    }

    private fun pruneOldDays(map: MutableMap<LocalDate, DayCounts>, today: LocalDate) {
        val cutoff = today.minusDays(MAX_STORED_DAYS.toLong() - 1L)
        map.keys.removeAll { it.isBefore(cutoff) }
    }
}
