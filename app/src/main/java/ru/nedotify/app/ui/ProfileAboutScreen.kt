package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.nedotify.app.R

private const val sourceRepository = "https://github.com/PoviceProgrammer/NeDotify-Android"
private const val telegramCommunity = "https://t.me/Soneth_main"
private const val projectSupport = "https://boosty.to/nedotify"

@Composable
internal fun ProfileAboutContent(onLicenses: () -> Unit) {
    val context = LocalContext.current
    val versionName = remember(context) {
        val manager = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(context.packageName, 0)
        }
        info.versionName.orEmpty()
    }
    val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileControlPanel {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Image(
                    painterResource(R.drawable.ic_soneth_launcher),
                    null,
                    Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Fit,
                )
                Column {
                    val wordmark = sonethWordmark(MaterialTheme.typography.titleLarge)
                    Text("Soneth", style = wordmark, maxLines = 1, autoSize = sonethHeadingAutoSize(wordmark.fontSize))
                    ProfileNote("Музыка всегда с тобой")
                }
            }
            ProfileDivider(0.dp)
            Text("Версия " + versionName, style = MaterialTheme.typography.bodyMedium)
            ProfileNote(if (debug) "Отладочная сборка" else "Релизная сборка")
        }
        ProfilePanel {
            ProfileExternalRow("Исходный код", sourceRepository)
            ProfileDivider(44.dp)
            ProfileExternalRow("История изменений", sourceRepository + "/releases")
            ProfileDivider(44.dp)
            ProfileExternalRow("Сообщество Telegram", telegramCommunity)
            ProfileDivider(44.dp)
            ProfileExternalRow("Поддержать проект", projectSupport)
            ProfileDivider(44.dp)
            ProfileRow("Лицензии", LiquidIcons.ProfileInfo, onClick = onLicenses)
        }
        ProfileNote("Музыка играет в фоне. После перезапуска очередь восстанавливается на паузе.",
            Modifier.padding(horizontal = 4.dp))
    }
}

private val bundledLicenses = listOf("Soneth" to "Soneth.txt", "Fluent" to "Fluent.txt", "Heroicons" to "Heroicons.txt",
    "Iconoir" to "Iconoir.txt", "Inter" to "Inter.txt", "Lucide" to "Lucide.txt", "Material Symbols" to "MaterialSymbols.txt",
    "Phosphor" to "Phosphor.txt", "Remix Icon" to "Remix.txt", "Riff Mobile" to "RiffMobile.txt", "Tabler" to "Tabler.txt",
    "Unbounded" to "Unbounded.txt")

@Composable
internal fun ProfileLicensesScreen() {
    val assets = LocalContext.current.assets
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    ProfilePage {
        item {
            ProfilePanel {
                ProfileExternalRow("AndroidX, Media3, Kotlin, Coil, OkHttp, Haze",
                    "https://www.apache.org/licenses/LICENSE-2.0.txt", "Apache License 2.0")
                ProfileDivider(44.dp)
                ProfileExternalRow("jsoup", "https://jsoup.org/license", "MIT")
            }
        }
        items(bundledLicenses, key = { it.second }) { (name, file) ->
            ProfilePanel {
                val expanded = selected == file
                ProfileRow(name, LiquidIcons.ProfileInfo,
                    hint = if (expanded) "Свернуть текст лицензии" else "Показать текст лицензии") {
                    selected = if (expanded) null else file
                }
                LiquidReveal(expanded) {
                    val license by produceState<String?>(null, file) {
                        value = withContext(Dispatchers.IO) {
                            try {
                                assets.open("licenses/" + file).bufferedReader().use { it.readText() }
                            } catch (_: IOException) {
                                "Не удалось прочитать текст лицензии"
                            }
                        }
                    }
                    ProfileDivider()
                    SelectionContainer {
                        LiquidSwap(license, label = "license-text", motion = { _, _ -> LiquidTransition.Fade }) { text ->
                            ProfileNote(text ?: "Загружаем текст лицензии", Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileExternalRow(title: String, url: String, hint: String? = null) {
    val handler = LocalUriHandler.current
    var failed by rememberSaveable { mutableStateOf(false) }
    ProfileRow(title, AppIcons.ExternalLink, hint, endIcon = LiquidIcons.ArrowForward) {
        failed = try {
            handler.openUri(url)
            false
        } catch (_: IllegalArgumentException) {
            true
        }
    }
    LiquidReveal(failed) {
        Text("Не удалось открыть ссылку", Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}
