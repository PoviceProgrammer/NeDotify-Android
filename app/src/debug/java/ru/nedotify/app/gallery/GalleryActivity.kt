package ru.nedotify.app.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * Debug-only design-system gallery, no launcher icon:
 * adb shell am start -n ru.nedotify.app.debug/ru.nedotify.app.gallery.GalleryActivity
 */
class GalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { GalleryApp() }
    }
}
