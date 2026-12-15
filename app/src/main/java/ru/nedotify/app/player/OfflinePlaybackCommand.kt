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

internal const val ADD_TO_QUEUE_ACTION = "ru.nedotify.app.ADD_TO_QUEUE"
internal val ADD_TO_QUEUE_COMMAND = SessionCommand(ADD_TO_QUEUE_ACTION, Bundle.EMPTY)
internal const val REMOVE_QUEUE_ROW_ACTION = "ru.nedotify.app.REMOVE_QUEUE_ROW"
internal val REMOVE_QUEUE_ROW_COMMAND = SessionCommand(REMOVE_QUEUE_ROW_ACTION, Bundle.EMPTY)
internal const val UNDO_QUEUE_ROW_ACTION = "ru.nedotify.app.UNDO_QUEUE_ROW"
internal val UNDO_QUEUE_ROW_COMMAND = SessionCommand(UNDO_QUEUE_ROW_ACTION, Bundle.EMPTY)
internal const val QUEUE_ROW_INDEX = "queueIndex"
internal const val QUEUE_STAMP = "queueStamp"
internal const val QUEUE_UNDO_TOKEN = "queueUndoToken"
