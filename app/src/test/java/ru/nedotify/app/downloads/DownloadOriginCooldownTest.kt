package ru.nedotify.app.downloads

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadOriginCooldownTest {
    private class FakePreferences : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = mutableMapOf<String, Any?>()
            private val removed = mutableSetOf<String>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { if (key != null) staged[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) staged[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) staged[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) staged[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removed += key }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (cleared) values.clear()
                removed.forEach(values::remove)
                values.putAll(staged)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    @Test fun `clamps abnormally distant stored deadline and overwrites persisted value`() {
        val prefs = FakePreferences()
        val now = 1_000_000L
        prefs.values["soundcloud"] = now + 24 * 60 * 60_000L
        val cooldown = DownloadOriginCooldown(prefs) { now }

        val clamped = cooldown.until("soundcloud", now)
        assertEquals(now + MAX_RETRY_AFTER_MS, clamped)
        assertEquals(now + MAX_RETRY_AFTER_MS, prefs.values["soundcloud"])
    }

    @Test fun `defer caps requested deadline to max retry window`() {
        val prefs = FakePreferences()
        val now = 500_000L
        val cooldown = DownloadOriginCooldown(prefs) { now }

        val stored = cooldown.defer("youtube", now + 60 * 60_000L, now)
        assertEquals(now + MAX_RETRY_AFTER_MS, stored)
        assertEquals(now + MAX_RETRY_AFTER_MS, prefs.values["youtube"])
    }
}
