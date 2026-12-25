package ru.nedotify.app.downloads

import android.content.SharedPreferences

/** Download workers share server backoff even when they are downloading different tracks. */
internal class DownloadOriginCooldown(
    private val preferences: SharedPreferences? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val deadlines = mutableMapOf<String, Long>()

    @Synchronized
    fun until(origin: String, currentTime: Long = now()): Long {
        val maxDeadline = capRetryDeadline(Long.MAX_VALUE, currentTime)
        val stored = maxOf(
            deadlines[origin] ?: 0L,
            preferences?.getLong(origin, 0L) ?: 0L,
        )
        if (stored > maxDeadline) {
            deadlines[origin] = maxDeadline
            preferences?.edit()?.putLong(origin, maxDeadline)?.commit()
            return maxDeadline
        }
        return stored
    }

    @Synchronized
    fun defer(origin: String, deadline: Long, currentTime: Long = now()): Long {
        val bounded = capRetryDeadline(deadline, currentTime)
        val latest = maxOf(until(origin, currentTime), bounded)
        deadlines[origin] = latest
        preferences?.edit()?.putLong(origin, latest)?.commit()
        return latest
    }
}
