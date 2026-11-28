package ru.nedotify.app.player

import android.os.Bundle
import androidx.media3.session.SessionCommand

internal const val DETACH_OFFLINE_ACTION="ru.nedotify.app.DETACH_OFFLINE"
internal val DETACH_OFFLINE_COMMAND=SessionCommand(DETACH_OFFLINE_ACTION,Bundle.EMPTY)
internal const val REMOVE_TRACK_ACTION="ru.nedotify.app.REMOVE_TRACK"
internal val REMOVE_TRACK_COMMAND=SessionCommand(REMOVE_TRACK_ACTION,Bundle.EMPTY)
internal const val OFFLINE_TRACK_ID="trackId"
internal const val PLAY_NEXT_ACTION = "ru.nedotify.app.PLAY_NEXT"
internal val PLAY_NEXT_COMMAND = SessionCommand(PLAY_NEXT_ACTION, Bundle.EMPTY)
