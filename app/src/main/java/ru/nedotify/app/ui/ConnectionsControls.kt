package ru.nedotify.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.password
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.AuthPkce
import ru.nedotify.app.data.ProviderConnectionStatus
import ru.nedotify.app.data.PlaylistPlatform
import ru.nedotify.app.ui.style.controls.*

/**
 * Whether the credential editor may close.
 *
 * The typed value is only dropped when the service has accepted it: a failed
 * save keeps the value, so the user can correct the token instead of typing it
 * again. The Yandex account is recognised by its revision, the Spotify
 * application by the client id it has stored.
 */
internal fun credentialSaveSettled(service:String,entered:String,status:ProviderConnectionStatus,revisionAtSave:Long):Boolean=when(service) {
    "yandex"->status.yandexConnected && status.yandexRevision!=revisionAtSave
    "lastfm"->status.lastFmConfigured && status.lastFmRevision!=revisionAtSave
    "spotify"->status.spotifyConfigured && status.spotifyRevision!=revisionAtSave && status.spotifyClientId.equals(entered.trim(),ignoreCase=true)
    else->false
}

/** Kept by ConnectionsViewModel in RAM; secret text never enters a saved-state Bundle. */
class CredentialDraft {
    var value by mutableStateOf("")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionsControls(status:ProviderConnectionStatus,onConfigureSpotify:(String)->Unit,
    onBeginSpotify:()->Unit,onSaveYandex:(String)->Unit,onLogout:(String)->Unit,onOpenCatalog:(String)->Unit,
    onConfigureLastFm:(String)->Unit,
    draft:CredentialDraft=remember {CredentialDraft()}, compact: Boolean = false) {
    // The editor itself survives a configuration change: the panel must not
    // close under the user because the screen was turned.
    var editor by rememberSaveable {mutableStateOf("")}
    // Credentials intentionally stay in memory only, never in a saved-state Bundle.
    var value by draft::value
    // The value is only dropped when the service has accepted it.
    var saving by rememberSaveable {mutableStateOf(false)}
    // The revision is a Long and stays unboxed: `mutableLongStateOf` needs an
    // explicit saver, because it is not a `MutableState<Long>`.
    var revision by rememberSaveable(saver=Saver<MutableLongState,Any>(
        save={it.longValue},restore={mutableLongStateOf(it as Long)})) {mutableLongStateOf(0L)}
    var revealed by rememberSaveable {mutableStateOf(false)}
    val settled=editor.isNotEmpty() && saving && credentialSaveSettled(editor,value,status,revision)
    LaunchedEffect(settled) {
        if(settled){editor="";value="";saving=false;revealed=false}
    }
    SettingsControlGroup(compact, 10.dp) {
        if (!compact) Text("Музыкальные сервисы",style=MaterialTheme.typography.titleMedium)
        Text("Spotify — поиск и перенос коллекции. Для воспроизведения подбирается версия в доступном источнике. Яндекс Музыка использует ваш аккаунт и доступные ему полные записи.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        val spotifyState=when {status.spotifyConnected->"подключён";status.spotifyPending->"ожидает входа";status.spotifyConfigured->"готов к входу";else->"не настроен"}
        LiquidSwap(spotifyState,label="spotify-connection") { message ->
            Text("Spotify · $message",modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            BrandedOutlinedButton({value=status.spotifyClientId;editor="spotify";saving=false;revealed=false},enabled=!status.busy){Text("Client ID")}
            if(status.spotifyConnected) {
                BrandedButton({onOpenCatalog("spotify")},enabled=!status.busy){Text("Коллекция")}
                BrandedTextButton({onLogout("spotify")},enabled=!status.busy){Text("Выйти")}
            } else BrandedButton(onBeginSpotify,enabled=status.spotifyConfigured && !status.busy){Text(if(status.spotifyPending)"Начать заново" else "Войти")}
            // A started login can be abandoned: the pending login is dropped and
            // the account keeps its own state.
            if(status.spotifyPending)BrandedTextButton({onLogout("spotify-login")},enabled=!status.busy){Text("Отменить вход")}
        }
        HorizontalDivider()
        val yandexState=if(status.yandexConnected)status.yandexName.ifBlank {"подключена"} else "не подключена"
        LiquidSwap(yandexState,label="yandex-connection") { message ->
            Text("Яндекс Музыка · $message",modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})
        }
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            if(status.yandexConnected) {
                if (PlaylistPlatform.collectionImportEnabled("yandex")) {
                    BrandedButton({onOpenCatalog("yandex")},enabled=!status.busy){Text("Коллекция")}
                }
                BrandedTextButton({onLogout("yandex")},enabled=!status.busy){Text("Выйти")}
            } else BrandedOutlinedButton({value="";editor="yandex";saving=false;revealed=false},enabled=!status.busy){Text("Подключить")}
        }
        HorizontalDivider()
        Text(if(status.lastFmConfigured) "Last.fm · ключ сохранён" else "Last.fm · ключ не задан")
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            BrandedOutlinedButton({value="";editor="lastfm";saving=false;revealed=false},enabled=!status.busy) {
                Text(if(status.lastFmConfigured) "Заменить ключ" else "Добавить ключ")
            }
            if(status.lastFmConfigured)BrandedTextButton({onLogout("lastfm")},enabled=!status.busy){Text("Удалить ключ")}
        }
        HorizontalDivider()
        Text("VK Музыка · публичные ссылки (без входа)",style=MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            BrandedOutlinedButton({onOpenCatalog("vk")},enabled=!status.busy){Text("Открыть")}
        }
        LiquidReveal(status.busy) { BrandedLinearProgress(null, Modifier.fillMaxWidth()) }
        LiquidReveal(status.error!=null) {Text(status.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
            modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
    }
    if(editor.isNotEmpty())LiquidAlertDialog(onDismissRequest={editor="";value="";saving=false;revealed=false},
        title={Text(when(editor) {"spotify"->"Настройка Spotify";"lastfm"->"Настройка Last.fm";else->"Вход в Яндекс Музыку"})},
        text={Column(verticalArrangement=Arrangement.spacedBy(12.dp)) {
            if(editor=="spotify") {
                Text("Укажите Client ID своего приложения в Spotify Developer Dashboard. В его настройках зарегистрируйте этот адрес возврата:",style=MaterialTheme.typography.bodySmall)
                SelectionContainer {Text(AuthPkce.redirectUri(LocalContext.current),style=MaterialTheme.typography.bodySmall)}
                Text("Вход откроется в браузере. Client secret не требуется. Доступ зависит от ограничений вашего приложения Spotify.",style=MaterialTheme.typography.bodySmall)
                BrandedField(value,{value=it.take(64);saving=false},label={Text("Spotify Client ID")},singleLine=true,modifier=Modifier.fillMaxWidth())
            } else {
                val lastFm=editor=="lastfm"
                Text(if(lastFm) "Введите свой API-ключ Last.fm для подбора похожих треков."
                    else "Введите собственный OAuth-токен Яндекс Музыки. Пароль от аккаунта вводить не нужно. Доступ к полным записям зависит от аккаунта и подписки.",style=MaterialTheme.typography.bodySmall)
                BrandedField(value,{value=it.take(8192);saving=false},label={Text(if(lastFm) "API-ключ Last.fm" else "OAuth-токен")},singleLine=true,
                    visualTransformation=if(revealed)VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false),
                    trailingIcon={BrandedIconButton({revealed=!revealed},contentDescription=if(lastFm) {
                        if(revealed)"Скрыть ключ" else "Показать ключ"
                    } else if(revealed)"Скрыть токен" else "Показать токен"){AnimatedIcon(if(revealed)AppIcons.Hide else AppIcons.Show,null)}},
                    // The field carries a secret: a screen reader must not read it aloud.
                    modifier=Modifier.fillMaxWidth().semantics {password()})
            }
            // A failed save is reported here: the dialog covers the panel.
            LiquidReveal(status.error!=null) {Text(status.error.orEmpty(),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.semantics {liveRegion=LiveRegionMode.Polite})}
        }},confirmButton={WindowAction({
            // The value is kept until the service has accepted it.
            val entered=value.trim();val service=editor
            revision=when(service) {"lastfm"->status.lastFmRevision;"yandex"->status.yandexRevision;else->status.spotifyRevision}
            saving=true
            when(service) {"spotify"->onConfigureSpotify(entered);"lastfm"->onConfigureLastFm(entered);"yandex"->onSaveYandex(entered)}
        },enabled=value.isNotBlank() && !status.busy){Text("Сохранить")}},
        dismissButton={WindowAction({editor="";value="";saving=false;revealed=false}){Text("Отмена")}})
}
