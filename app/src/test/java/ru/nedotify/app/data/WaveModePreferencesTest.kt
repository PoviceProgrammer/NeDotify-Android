package ru.nedotify.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.Preferences as DataStorePreferences
import androidx.datastore.preferences.core.PreferencesSerializer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveModePreferencesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun diskStore(file: File, scope: CoroutineScope, kind: PreferenceFile): DataStore<DataStorePreferences> =
        createStore(
            kind,
            PreferenceResets(),
            scope,
            file,
            OkioStorage(
                fileSystem = FileSystem.SYSTEM,
                serializer = PreferencesSerializer,
                producePath = { file.absolutePath.toPath() },
            ),
        )

    private fun scope(): Pair<CoroutineScope, Job> {
        val job = SupervisorJob()
        return CoroutineScope(job + Dispatchers.IO) to job
    }

    @Test
    fun waveModeAndMoodPersistAcrossRestartAndDefaultSafely() = runBlocking {
        val settingsFile = File(folder.root, "wave-settings.preferences_pb")
        val queueFile = File(folder.root, "wave-queue.preferences_pb")
        val identity = File(folder.root, "wave-identity")
        fun prefs(scope: CoroutineScope) = Preferences(
            diskStore(settingsFile, scope, PreferenceFile.SETTINGS),
            diskStore(queueFile, scope, PreferenceFile.QUEUE),
            identity,
            PreferenceResets(),
            scope,
        )

        val (scope1, job1) = scope()
        try {
            val p = prefs(scope1)
            assertEquals(WaveSettings(WaveMode.FOR_YOU, WaveMood.BRIGHT), p.waveSettings.first())
            p.setWaveMode(WaveMode.MOOD)
            p.setWaveMood(WaveMood.NIGHT)
            assertEquals(WaveSettings(WaveMode.MOOD, WaveMood.NIGHT), p.waveSettings.first())
            p.updateWaveSettings { it.copy(mode = WaveMode.ENERGY) }
            assertEquals(WaveSettings(WaveMode.ENERGY, WaveMood.NIGHT), p.waveSettings.first())
        } finally {
            job1.cancelAndJoin()
        }

        val (scope2, job2) = scope()
        try {
            val p = prefs(scope2)
            assertEquals(WaveSettings(WaveMode.ENERGY, WaveMood.NIGHT), p.waveSettings.first())
            assertEquals(WaveMode.FOR_YOU, WaveMode.fromKey("unknown_mode"))
            assertEquals(WaveMood.BRIGHT, WaveMood.fromKey("unknown_mood"))
        } finally {
            job2.cancelAndJoin()
        }
    }
}
