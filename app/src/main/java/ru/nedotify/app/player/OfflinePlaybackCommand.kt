package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.session.SessionCommand

internal const val DETACH_OFFLINE_ACTION="ru.nedotify.app.DETACH_OFFLINE"
internal val DETACH_OFFLINE_COMMAND=SessionCommand(DETACH_OFFLINE_ACTION,Bundle.EMPTY)
internal const val OFFLINE_TRACK_ID="trackId"
