package ru.nedotify.app.downloads

import android.content.SharedPreferences

/** Download workers share server backoff even when they are downloading different tracks. */
internal class DownloadOriginCooldown(private val preferences: SharedPreferences? = null) {
    private val deadlines = mutableMapOf<String, Long>()

    @Synchronized
    fun until(origin: String): Long = maxOf(
        deadlines[origin] ?: 0L,
        preferences?.getLong(origin, 0L) ?: 0L,
    )

    @Synchronized
    fun defer(origin: String, deadline: Long): Long {
        val latest = maxOf(until(origin), deadline)
        deadlines[origin] = latest
        preferences?.edit()?.putLong(origin, latest)?.commit()
        return latest
    }
}
