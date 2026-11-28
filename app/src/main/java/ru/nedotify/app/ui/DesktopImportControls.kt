package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ru.nedotify.app.ui.style.BrandedReveal
import ru.nedotify.app.ui.style.controls.*

@Composable
fun DesktopImportControls(busy:Boolean,onImport:(String)->Unit) {
    var origin by rememberSaveable {mutableStateOf("")}
    var closed by rememberSaveable {mutableStateOf(false)}
    Column(Modifier.fillMaxWidth().glass().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("Перенести библиотеку с ПК",style=MaterialTheme.typography.titleMedium)
        Text("Закройте настольный плеер, дождитесь его завершения и скопируйте nedotify_storage.db. В системном окне выберите этот файл. Приложение прочитает копию базы.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        BrandedField(origin,{origin=it.take(80)},label={Text("Имя источника, например «Домашний ПК»")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!busy)
        Text("Повторный перенос с того же ПК узнаётся по постоянному идентификатору внутри копии. Имя источника — только подпись для вас.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        SettingSwitch("Настольный плеер закрыт","В копии сохранены все изменения базы",closed,{closed=it})
        BrandedOutlinedButton({onImport(origin.trim())},enabled=!busy&&closed&&origin.isNotBlank()&&origin.none {it.isISOControl()},modifier=Modifier.fillMaxWidth()) {
            Text("Выбрать копию БД ПК")
        }
        // Same busy pattern as BackupControls, revealed through the Branded voice only.
        BrandedReveal(busy) { BrandedLinearProgress(null, Modifier.fillMaxWidth()) }
    }
}
