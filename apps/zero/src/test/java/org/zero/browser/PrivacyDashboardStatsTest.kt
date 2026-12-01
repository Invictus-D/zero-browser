package org.zero.browser

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class PrivacyDashboardStatsTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            (map[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            @Suppress("UNCHECKED_CAST") ((map[key] as? Set<String>)?.toMutableSet() ?: defValues)
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = values?.toSet() }
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) { removals.remove(key); pending[key] = value }
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) { pending.remove(key); removals.add(key) }
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true; pending.clear(); removals.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) map.clear()
                removals.forEach { map.remove(it) }
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
    }

    @Test
    fun emptyPrefsProduceZeroStatsWithSevenDayWindow() {
        val prefs = InMemorySharedPreferences()
        PrivacyDashboardStats.reset(prefs)
        val today = LocalDate.of(2026, 11, 30)
        val snap = PrivacyDashboardStats.readSnapshot(prefs, today)

        assertEquals(0L, snap.totalBlocked)
        assertEquals(0L, snap.estimatedDataSavedBytes)
        assertEquals(0L, snap.estimatedTimeSavedMs)
        assertEquals(7, snap.weeklyActivity.size)
        assertEquals("Today", snap.weeklyActivity.last().shortLabel)
        assertEquals("2026-11-24", snap.weeklyActivity.first().dateIso)
        assertEquals("0 KB", PrivacyDashboardStats.formatBytes(snap.estimatedDataSavedBytes))
        assertEquals("0.0s", PrivacyDashboardStats.formatDuration(snap.estimatedTimeSavedMs))
    }

    @Test
    fun incrementsPersistDailyActivityAndResetClearsEverything() {
        val prefs = InMemorySharedPreferences()
        PrivacyDashboardStats.reset(prefs)
        val yesterday = LocalDate.of(2026, 11, 29)
        val today = LocalDate.of(2026, 11, 30)

        PrivacyDashboardStats.recordImmediate(prefs, ShieldStatCategory.ADS, 3L, yesterday)
        PrivacyDashboardStats.queueIncrement(ShieldStatCategory.SCRIPTS_TRACKERS, 4L)
        PrivacyDashboardStats.queueIncrement(ShieldStatCategory.TRACKING_PARAMS, 2L)
        PrivacyDashboardStats.queueIncrement(ShieldStatCategory.COOKIES, 5L)
        PrivacyDashboardStats.queueIncrement(ShieldStatCategory.HTTPS_UPGRADES, 1L)
        PrivacyDashboardStats.flushPending(prefs, today)

        val snap = PrivacyDashboardStats.readSnapshot(prefs, today)
        assertEquals(3L, snap.adsBlocked)
        assertEquals(4L, snap.scriptsBlocked)
        assertEquals(2L, snap.paramsRemoved)
        assertEquals(6L, snap.trackersBlocked)
        assertEquals(5L, snap.cookiesBlocked)
        assertEquals(1L, snap.httpsUpgrades)
        assertEquals(15L, snap.totalBlocked)
        assertEquals(3L, snap.weeklyActivity[5].total)
        assertEquals(12L, snap.weeklyActivity[6].total)

        PrivacyDashboardStats.reset(prefs)
        val cleared = PrivacyDashboardStats.readSnapshot(prefs, today)
        assertEquals(0L, cleared.totalBlocked)
        assertEquals(0L, cleared.weeklyActivity.sumOf { it.total })
    }

    @Test
    fun listenersAreNotifiedOnQueueFlushImmediateAndResetAndStopAfterRemoval() {
        val prefs = InMemorySharedPreferences()
        PrivacyDashboardStats.reset(prefs)
        val today = LocalDate.of(2026, 11, 30)

        var notifications = 0
        val listener: () -> Unit = { notifications++ }
        PrivacyDashboardStats.addListener(listener)
        try {
            PrivacyDashboardStats.queueIncrement(ShieldStatCategory.ADS, 2L)
            assertEquals(1, notifications)

            PrivacyDashboardStats.flushPending(prefs, today)
            assertEquals(2, notifications)

            PrivacyDashboardStats.recordImmediate(prefs, ShieldStatCategory.COOKIES, 1L, today)
            assertEquals(3, notifications)

            PrivacyDashboardStats.reset(prefs)
            assertEquals(4, notifications)

            PrivacyDashboardStats.removeListener(listener)
            PrivacyDashboardStats.queueIncrement(ShieldStatCategory.HTTPS_UPGRADES, 1L)
            PrivacyDashboardStats.flushPending(prefs, today)
            assertEquals(4, notifications)
        } finally {
            PrivacyDashboardStats.removeListener(listener)
        }
    }
}
