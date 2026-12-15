package ru.nedotify.app.ui

import org.json.JSONArray
import org.json.JSONObject
import ru.nedotify.app.data.CatalogKey
import ru.nedotify.app.data.CatalogKind
import ru.nedotify.app.data.SearchSection

enum class RootTab { HOME, SEARCH, LIBRARY }
enum class AppPage {
    HOME, SEARCH, LIBRARY, PROFILE, SETTINGS, DOWNLOADS, COLLECTION, LIBRARY_SECTION, ARTIST, ALBUM, SEARCH_RESULTS,
    PROFILE_HOME, PROFILE_SECTION, PROFILE_STATS, PROFILE_ANNUAL, PROFILE_MONTHLY, PROFILE_LICENSES,
}

internal enum class ProfileSection(val title: String, val subtitle: String? = null) {
    GENERAL("Основные"),
    AUDIO("Аудио"),
    PLAYBACK("Воспроизведение"),
    STORAGE("Кэш и хранилище"),
    APPEARANCE("Внешний вид", "Тема, акцент, стекло и эффекты"),
    PLAYER("Плеер", "Стиль, фон, ползунок и элементы плеера"),
    MINI_PLAYER("Мини-плеер", "Стиль, фон, обложка и прогресс"),
    GESTURES("Жесты", "Действия свайпов и тапов"),
    GLASS("Стеклянные панели и фон"),
    YOUR_SOUND("Твой звук", "Твой музыкальный профиль"),
    SERVICES("Музыкальные сервисы"),
    PLAYLIST_IMPORT("Импорт плейлистов"),
    LOCAL_MUSIC("Локальная музыка"),
    TRANSFERS("Перенос и резервные копии"),
    WAVE_BLOCKED("Заблокированное"),
    PRIVACY("Конфиденциальность"),
    ABOUT("О приложении"),
}

internal val AppPage.isBrandedProfile: Boolean
    get() = this == AppPage.PROFILE_HOME || this == AppPage.PROFILE_SECTION ||
        this == AppPage.PROFILE_STATS || this == AppPage.PROFILE_ANNUAL || this == AppPage.PROFILE_MONTHLY ||
        this == AppPage.PROFILE_LICENSES

internal fun ProfileSection.destination() = AppDestination(AppPage.PROFILE_SECTION, filter = name)

private val librarySectionFilters = setOf("playlists", "favorites", "downloads", "smart", "local", "all")

/** Navigation carries durable identifiers, never tracks, credentials or stream URLs. */
data class AppDestination(val page:AppPage,val itemId:String="",val filter:String="")

fun rootStacks():Map<RootTab,List<AppDestination>> = RootTab.entries.associateWith {
    listOf(AppDestination(AppPage.valueOf(it.name)))
}

data class AppNavigationState(
    val selectedTab:RootTab=RootTab.HOME,
    val stacks:Map<RootTab,List<AppDestination>> = rootStacks(),
    val playerOpen:Boolean=false,
) {
    val current:AppDestination get()=stacks[selectedTab]?.lastOrNull()?:AppDestination(AppPage.valueOf(selectedTab.name))
    val canGoBack:Boolean get()=playerOpen || stacks[selectedTab].orEmpty().size>1 || selectedTab!=RootTab.HOME

    fun selectTab(tab:RootTab):AppNavigationState=copy(selectedTab=tab)

    /** The fourth slot opens over the current tab and preserves its back stack. */
    internal fun selectChromeTab(tab: RootTab): AppNavigationState {
        val previous = withoutBrandedProfile().let { if (it.current.page == AppPage.SETTINGS) it.popPage() else it }
        val target = previous.selectTab(tab).withoutBrandedProfile()
        return if (target.current.page == AppPage.SETTINGS) target.popPage() else target
    }

    internal fun openProfile(): AppNavigationState =
        withoutBrandedProfile().open(AppDestination(AppPage.PROFILE_HOME))

    /** Old saved stacks may still contain the two removed screens. */
    internal fun migrateLegacyProfile(): AppNavigationState {
        if (stacks.values.none { stack -> stack.any { it.page == AppPage.PROFILE || it.page == AppPage.SETTINGS } }) return this
        return copy(stacks = stacks.mapValues { (_, stack) ->
            buildList {
                for (destination in stack) {
                    val page = when (destination.page) {
                        AppPage.PROFILE, AppPage.SETTINGS -> AppDestination(AppPage.PROFILE_HOME)
                        else -> destination
                    }
                    if (page != lastOrNull()) add(page)
                }
            }
        })
    }

    private fun withoutBrandedProfile(): AppNavigationState {
        val stack = stacks[selectedTab].orEmpty()
        val remaining = stack.dropLastWhile { it.page.isBrandedProfile }
        return if (remaining.size == stack.size) this else copy(stacks = stacks + (selectedTab to remaining))
    }

    private fun popPage(): AppNavigationState =
        copy(stacks = stacks + (selectedTab to stacks.getValue(selectedTab).dropLast(1)))

    fun openTabRoot(tab:RootTab):AppNavigationState {
        if(tab==RootTab.LIBRARY)return open(AppDestination(AppPage.LIBRARY))
        val root=stacks[tab]?.firstOrNull()?:AppDestination(AppPage.valueOf(tab.name))
        return open(root)
    }

    fun openLibrarySection(filter:String):AppNavigationState {
        if(filter !in librarySectionFilters)return this
        val destination=AppDestination(AppPage.LIBRARY_SECTION,filter=filter)
        if(current==destination)return this
        return withoutBrandedProfile().openTabRoot(RootTab.LIBRARY).open(destination)
    }

    fun open(destination:AppDestination):AppNavigationState {
        if(!destination.isValid())return this
        if(destination.page==AppPage.SEARCH_RESULTS && selectedTab!=RootTab.SEARCH)return this
        val root=RootTab.entries.firstOrNull {it.name==destination.page.name}
        if(root!=null)return copy(selectedTab=root,stacks=stacks+(root to listOf(destination)))
        val previous=stacks[selectedTab].orEmpty().ifEmpty {rootStacks().getValue(selectedTab)}
        if(previous.last()==destination)return this
        val next=previous+destination
        return copy(stacks=stacks+(selectedTab to if(next.size<=8)next else listOf(previous.first())+next.takeLast(7)))
    }

    fun showPlayer(open:Boolean=true):AppNavigationState=copy(playerOpen=open)

    fun back():AppNavigationState=when {
        playerOpen->copy(playerOpen=false)
        stacks[selectedTab].orEmpty().size>1->popPage()
        selectedTab!=RootTab.HOME->copy(selectedTab=RootTab.HOME)
        else->this
    }
}

internal val AppNavigationState.chromeSectionIndex: Int
    get() = if (current.page.isBrandedProfile) RootTab.entries.size else selectedTab.ordinal

/** The profile has its own dock slot but lives on the current tab's stack. */
internal fun AppNavigationState.adjacentChromeSection(step: Int): AppNavigationState? {
    val target = chromeSectionIndex + step
    return when (target) {
        RootTab.entries.size -> openProfile()
        in RootTab.entries.indices -> selectChromeTab(RootTab.entries[target])
        else -> null
    }
}

internal fun navigationDirection(from: AppNavigationState, to: AppNavigationState): Int {
    if (from.selectedTab != to.selectedTab) return to.selectedTab.compareTo(from.selectedTab)
    val previous = from.stacks[from.selectedTab].orEmpty()
    val next = to.stacks[to.selectedTab].orEmpty()
    return if (next.size < previous.size || to.current in previous.dropLast(1)) -1 else 1
}

private fun String.isCompactArgument(limit:Int):Boolean = length<=limit && none {it.isISOControl()} &&
    !contains("://") && !startsWith("data:",ignoreCase=true) && !startsWith("file:",ignoreCase=true)

private fun AppDestination.isValid():Boolean = itemId.isCompactArgument(256) && filter.isCompactArgument(32) &&
    (page!=AppPage.LIBRARY_SECTION || filter in librarySectionFilters) &&
    when (page) {
        AppPage.COLLECTION -> itemId.isNotBlank()
        AppPage.ARTIST -> CatalogKey.parse(itemId, CatalogKind.ARTIST) != null && filter.isEmpty()
        AppPage.ALBUM -> CatalogKey.parse(itemId, CatalogKind.ALBUM) != null && filter.isEmpty()
        AppPage.SEARCH_RESULTS -> itemId.isEmpty() && SearchSection.entries.any { it.name == filter }
        AppPage.LIBRARY_SECTION -> itemId.isEmpty() || filter == "smart"
        AppPage.PROFILE_SECTION -> itemId.isEmpty() && ProfileSection.entries.any { it.name == filter }
        AppPage.PROFILE_HOME, AppPage.PROFILE_STATS, AppPage.PROFILE_ANNUAL, AppPage.PROFILE_MONTHLY, AppPage.PROFILE_LICENSES ->
            itemId.isEmpty() && filter.isEmpty()
        else -> itemId.isEmpty()
    }

/** Bounded JSON also permits restoration on API 26 without serializing domain objects. */
fun encodeNavigation(state:AppNavigationState):String {
    val stacks=JSONObject()
    for(tab in RootTab.entries) {
        val rows=JSONArray()
        state.stacks[tab].orEmpty().forEach {destination->
            rows.put(JSONObject().put("page",destination.page.name).put("id",destination.itemId).put("filter",destination.filter))
        }
        stacks.put(tab.name,rows)
    }
    val raw=JSONObject().put("version",1).put("tab",state.selectedTab.name).put("player",state.playerOpen).put("stacks",stacks).toString()
    return if(raw.length<=8192 && decodeNavigation(raw)==state)raw else encodeNavigation(AppNavigationState())
}

fun decodeNavigation(raw:String):AppNavigationState=runCatching {
    require(raw.length<=8192)
    val json=JSONObject(raw)
    require(json.getInt("version")==1)
    val selected=RootTab.valueOf(json.getString("tab"))
    val stacksJson=json.getJSONObject("stacks")
    val stacks=RootTab.entries.associateWith {tab->
        val rows=stacksJson.getJSONArray(tab.name)
        require(rows.length() in 1..8)
        List(rows.length()) {index->
            val row=rows.getJSONObject(index)
            AppDestination(AppPage.valueOf(row.getString("page")),row.getString("id"),row.getString("filter")).also {
                require(it.isValid())
                require(it.page!=AppPage.SEARCH_RESULTS || tab==RootTab.SEARCH)
                if(index==0)require(it.page.name==tab.name)
                else require(it.page.name !in RootTab.entries.map(RootTab::name))
            }
        }
    }
    AppNavigationState(selected,stacks,json.getBoolean("player"))
}.getOrDefault(AppNavigationState())
