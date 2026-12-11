package ru.nedotify.app.data

/** Fixed provider payloads. Interest and recording labels are fixture ground truth, independent of both rankers. */
internal object HomeRankingFixture {
    const val day = 86_400_000L
    const val now = 120 * day
    private const val rap = "Рэп"
    private const val electronic = "Электроника"

    data class Offered(
        val track: Track,
        val interest: String,
        val recording: String = track.id,
        val creditedArtist: String = track.artist,
    )

    data class Metrics(
        val length: Int,
        val duplicates: Int,
        val artists: Int,
        val rap: Int,
        val electronic: Int,
        val shown: Int,
        val skipped: Int,
    ) {
        override fun toString() = listOf(length, duplicates, artists, rap, electronic, shown, skipped).joinToString("\t")
    }

    data class Heard(
        val track: Track,
        val meaningful: Int,
        val days: Int,
        val recent: Int,
        val age: Long,
    ) {
        val oldRow get() = DiscoveryCandidate(
            track = track,
            listenedMs = meaningful * 150_000L,
            playCount = meaningful,
            lastPlayed = now - day * age,
        )
    }

    data class Profile(
        val name: String,
        val heard: List<Heard>,
        val radio: Map<String, List<Offered>>,
        val shown: List<Offered>,
        val skipped: List<Offered> = emptyList(),
        val unavailable: String? = null,
        val popular: List<Offered> = emptyList(),
    ) {
        val offered get() = (radio.values.flatten() + popular).associateBy { it.track.id }
        val shortPlays get() = skipped.map {
            DiscoveryCandidate(it.track, listenedMs = 9_000, playCount = 3, lastPlayed = now - day)
        }

        fun metrics(tracks: List<Track>): Metrics {
            val entries = tracks.map { offered.getValue(it.id) }
            val duplicates = entries.size - entries.map { it.recording }.toSet().size
            val artists = entries.map { RiffTrackIdentity.normalizedPrimaryArtist(it.creditedArtist) }.toSet().size
            val shownKeys = shown.map { it.recording }.toSet()
            val shownCount = entries.count { it.recording in shownKeys }
            val skippedKeys = skipped.map { it.recording }.toSet()
            val skippedCount = entries.count { it.recording in skippedKeys }
            return Metrics(
                tracks.size, duplicates, artists, entries.count { it.interest == rap },
                entries.count { it.interest == electronic }, shownCount, skippedCount,
            )
        }
    }

    private fun track(id: String, title: String, artist: String, source: String = "youtube", length: Long = 190_000) =
        Track("$source:$id", title, artist, durationMs = length, source = source, sourceId = id, addedAt = now - 60 * day)

    private fun offered(id: String, title: String, artist: String, source: String = "youtube", interest: String = rap) =
        Offered(track(id, title, artist, source), interest)

    private val rapSeed = track("rap-seed", "Old Lines", "Night Courier").copy(favorite = true)
    private val rapSeedSecond = track("rap-seed-2", "Cargo", "Night Courier").copy(favorite = true)
    private val electronicSeed = track("el-seed", "Neon Wire", "Acid Current", "soundcloud")
    private val stableRap = Heard(rapSeed, meaningful = 14, days = 9, recent = 0, age = 19)
    private val secondRap = Heard(rapSeedSecond, meaningful = 12, days = 7, recent = 0, age = 16)
    private val stableElectronic = Heard(electronicSeed.copy(favorite = true), meaningful = 9, days = 5, recent = 0, age = 15)
    private val recentElectronic = Heard(electronicSeed, meaningful = 4, days = 2, recent = 4, age = 0)
    private val unwanted = offered("unwanted", "Back Seat", "Station Road")
    private val unwantedUpload = Offered(
        track("unwanted-upload", "Station Road - Back Seat [Official Audio]", "Back Room Channel"),
        rap, unwanted.recording, unwanted.creditedArtist,
    )
    private val streetlight = offered("streetlight", "Streetlight", "Night Courier - Topic")
    private val streetlightUpload = Offered(
        track("streetlight-upload", "Night Courier – Streetlight (Official Video)", "Vault Channel", length = 192_000),
        rap, streetlight.recording, streetlight.creditedArtist,
    )
    private val streetlightLive = offered("live", "Streetlight (Live at Beacon)", "Night Courier")
    private val streetlightMix = offered("remix", "Streetlight [Nexus Remix]", "Night Courier")
    private val savedUpload = Offered(track("old-upload", "Night Courier - Old Lines [Official Audio]", "Vault Channel"),
        rap, creditedArtist = rapSeed.artist)

    private val rapRadio = listOf(
        streetlight, streetlightUpload, unwanted, savedUpload, streetlightLive, streetlightMix,
        offered("rap-hit", "Fourth Exit", "Night Courier"),
        offered("rap-near", "Cold Hour", "Station Road"),
        offered("rap-3", "Northbound", "Limestone"), offered("rap-4", "Coal Dust", "Street Dial"),
        offered("rap-5", "Voltage", "Echo Park"), offered("rap-6", "Fog", "June City"),
        offered("rap-7", "Courier Post", "Night Courier"), offered("rap-8", "No Longer", "Brickhouse"),
        offered("rap-9", "Flint", "Outroute"), offered("rap-10", "Window", "Pink Archive"),
        offered("rap-11", "Short Line", "Five Blocks"), offered("rap-12", "Concrete", "Limestone"),
        offered("rap-13", "South Gate", "Mosaic"), offered("rap-14", "In Time", "Tramstop"),
        offered("rap-15", "Worn Paper", "Northbound Crew"), offered("rap-16", "Crosswind", "Old Tapes"),
        offered("rap-17", "Outskirts", "East Haze"), offered("rap-18", "Lights Out", "Last Stop"),
    )
    private val rapRadioSecond = listOf(streetlightUpload, unwanted, streetlightMix, rapRadio[9], rapRadio[13]) + rapRadio.drop(14)
    private val electronicRadio = (1..24).map { index ->
        val artist = listOf("Acid Current", "Pulse Engine", "Neon Circuit", "Civic Signals", "Delay Operator",
            "Signal Study", "Radar Unit", "Infra Grid", "Air Duct", "Below Zero", "Late Frequency", "Four Phases")[(index - 1) % 12]
        offered("el-$index", "Waveform $index", artist, "soundcloud", electronic)
    }
    private val charts = listOf(streetlight, streetlightUpload) + electronicRadio.take(10) + rapRadio.drop(8)
    private val bothPools = linkedMapOf(rapSeed.sourceId to rapRadio, electronicSeed.sourceId to electronicRadio)

    val profiles = listOf(
        Profile("cold", emptyList(), emptyMap(), charts.take(4), popular = charts),
        Profile("one-artist", listOf(stableRap), mapOf(rapSeed.sourceId to rapRadio), rapRadio.take(9)),
        Profile("two-interests", listOf(stableRap, stableElectronic), bothPools, rapRadio.take(8) + electronicRadio.take(3)),
        Profile("recent-shift", listOf(stableRap, secondRap, recentElectronic), bothPools + (rapSeedSecond.sourceId to rapRadioSecond), rapRadio.take(8)),
        Profile("repeated-skips", listOf(stableRap, stableElectronic),
            bothPools + (rapSeed.sourceId to (listOf(unwantedUpload) + rapRadio)), rapRadio.drop(3).take(6), listOf(unwanted)),
        Profile("provider-failed", listOf(stableRap, stableElectronic), bothPools, rapRadio.take(8), unavailable = "soundcloud"),
    )
}
