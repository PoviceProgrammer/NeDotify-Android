package ru.nedotify.app.ui

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Architecture guard; actual first-frame timing/StrictMode needs Android instrumentation. */
class MainActivityBootstrapTest {
    @Test fun launchersRegisterBeforeFeatureUiIsGatedOnBootstrap() {
        val source=activitySource()
        val gate=source.indexOf("if(ready)MusicApp(")
        assertTrue(gate>0)
        assertTrue(source.lastIndexOf("rememberLauncherForActivityResult(")<gate)
        assertTrue(source.contains("val persistedAsked=withContext(Dispatchers.IO)"))
        assertFalse(source.contains("remember {getPreferences("))
        assertTrue(source.contains("musicPermissionAsked=musicPermissionAsked || persistedAsked"))
    }

    @Test fun oauthHandsOffAfterReadinessAndOnlyThenConsumesTheIntent() {
        val source=activitySource()
        val handler=source.substringAfter("private fun readOAuth(intent:Intent)").substringBefore("override fun onCreate")
        assertTrue(handler.indexOf("whenReady {")<handler.indexOf("connections.handleSpotifyRedirect("))
        assertTrue(handler.indexOf("connections.handleSpotifyRedirect(")<handler.indexOf("intent.data=null"))
        assertTrue(source.contains("(application as NeDotifyApp).awaitUiBootstrap()"))
    }

    private fun activitySource():String {
        var root=File("").absoluteFile
        while(true) {
            for(path in listOf("src/main/java/ru/nedotify/app/MainActivity.kt","app/src/main/java/ru/nedotify/app/MainActivity.kt")) {
                val file=File(root,path)
                if(file.isFile)return file.readText()
            }
            root=root.parentFile?:error("Android activity source was not found")
        }
    }
}
