package ru.nedotify.app.ui.style

import androidx.compose.runtime.staticCompositionLocalOf

/** Visual voice of the app: Classic keeps stock Material3 controls, Branded is the authored kit. */
enum class UiStyle { Classic, Branded }

val LocalUiStyle = staticCompositionLocalOf { UiStyle.Classic }
