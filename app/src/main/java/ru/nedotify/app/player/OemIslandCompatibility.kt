package ru.nedotify.app.player

import android.annotation.SuppressLint
import android.os.Build

/**
 * High-level OEM "Dynamic Island" / Live Activity family detected for the current device.
 */
enum class OemIslandFamily {
    VIVO_ORIGIN_OS,
    VIVO_FUNTOUCH_OS,
    XIAOMI_HYPER_OS,
    OPPO_COLOR_OS,
    SAMSUNG_ONE_UI,
    AOSP_LIVE_UPDATES,
    STANDARD_ANDROID,
}

/**
 * How native OEM media capsule / island integration behaves for a non-whitelisted third-party
 * audio app using standard Android [androidx.media3.session.MediaSession] and `MediaStyle`.
 */
enum class NativeMediaIslandSupport {
    /** Standard Android `MediaStyle` / `MediaSession` shade & lock-screen controls only. */
    STANDARD_MEDIA_STYLE,

    /** OEM system capsule/bar consumes standard `MediaStyle` / `MediaSession` natively. */
    SUPPORTED_VIA_MEDIA_STYLE,

    /**
     * OEM enforces a package whitelist or partner integration for its capsule/player service
     * (e.g., vivo Origin Player `com.vivo.musicwidgetmix`, ColorOS/OxygenOS Fluid Cloud).
     * Standard `MediaStyle` notifications still function normally in the shade.
     */
    OEM_WHITELIST_RESTRICTED,

    /** Legacy OEM skin without a media island surface. */
    NOT_SUPPORTED,
}

/**
 * Snapshot of device build fields and OEM system properties.
 *
 * Pure value type so OEM detection can be unit-tested on the JVM without Robolectric.
 */
data class DeviceEnvironment(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val sdkInt: Int,
    val vivoOsName: String? = null,
    val vivoOsVersion: String? = null,
    val vivoDisplayId: String? = null,
    val vivoOverseas: String? = null,
    val hyperOsVersionName: String? = null,
    val miuiVersionName: String? = null,
    val oplusRomVersion: String? = null,
    val realmeUiVersion: String? = null,
    val oneUiVersion: String? = null,
) {
    companion object {
        fun fromSystem(readProperty: (String) -> String? = OemIslandCompatibility::readSystemProperty): DeviceEnvironment =
            DeviceEnvironment(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                model = Build.MODEL.orEmpty(),
                sdkInt = Build.VERSION.SDK_INT,
                vivoOsName = readProperty("ro.vivo.os.name"),
                vivoOsVersion = readProperty("ro.vivo.os.version"),
                vivoDisplayId = readProperty("ro.vivo.os.build.display.id"),
                vivoOverseas = readProperty("ro.vivo.product.overseas"),
                hyperOsVersionName = readProperty("ro.mi.os.version.name"),
                miuiVersionName = readProperty("ro.miui.ui.version.name"),
                oplusRomVersion = readProperty("ro.build.version.oplusrom"),
                realmeUiVersion = readProperty("ro.build.version.realmeui"),
                oneUiVersion = readProperty("ro.build.version.oneui"),
            )
    }
}

/**
 * OEM island compatibility metadata and honest capability/limitation description.
 */
data class OemIslandCapabilities(
    val family: OemIslandFamily,
    val oemName: String,
    val osLabel: String,
    val osMajorVersion: Int?,
    val mediaIslandSupport: NativeMediaIslandSupport,
    val supportsExperimentalSuperX: Boolean,
    val requiresPackageWhitelistForNativeMedia: Boolean,
    val supportsStandardMediaStyle: Boolean = true,
    val userSummary: String,
    val technicalNotes: String,
)

object OemIslandCompatibility {

    fun detect(environment: DeviceEnvironment = DeviceEnvironment.fromSystem()): OemIslandCapabilities {
        val manufacturer = environment.manufacturer.trim().lowercase()
        val brand = environment.brand.trim().lowercase()

        return when {
            isVivoFamily(manufacturer, brand, environment) -> detectVivo(environment)
            isXiaomiFamily(manufacturer, brand, environment) -> detectXiaomi(environment)
            isOplusFamily(manufacturer, brand, environment) -> detectOplus(environment)
            isSamsungFamily(manufacturer, brand, environment) -> detectSamsung(environment)
            environment.sdkInt >= 36 -> OemIslandCapabilities(
                family = OemIslandFamily.AOSP_LIVE_UPDATES,
                oemName = environment.manufacturer.ifBlank { "Android" },
                osLabel = "Android ${environment.sdkInt} (Live Updates)",
                osMajorVersion = environment.sdkInt,
                mediaIslandSupport = NativeMediaIslandSupport.STANDARD_MEDIA_STYLE,
                supportsExperimentalSuperX = false,
                requiresPackageWhitelistForNativeMedia = false,
                userSummary = "Используется стандартный медиаплеер Android (MediaStyle). AOSP Live Updates (ProgressStyle) предназначен для поездок и доставок, а не для аудиоплееров.",
                technicalNotes = "Android 16+ Notification.ProgressStyle is separate from Notification.MediaStyle and cannot host media transport controls.",
            )
            else -> OemIslandCapabilities(
                family = OemIslandFamily.STANDARD_ANDROID,
                oemName = environment.manufacturer.ifBlank { "Android" },
                osLabel = "Android API ${environment.sdkInt}",
                osMajorVersion = null,
                mediaIslandSupport = NativeMediaIslandSupport.STANDARD_MEDIA_STYLE,
                supportsExperimentalSuperX = false,
                requiresPackageWhitelistForNativeMedia = false,
                userSummary = "Используется стандартное уведомление плеера Android (MediaStyle).",
                technicalNotes = "Standard Media3 MediaSession and MediaStyle notification path.",
            )
        }
    }

    private fun isVivoFamily(manufacturer: String, brand: String, env: DeviceEnvironment): Boolean =
        manufacturer in VIVO_NAMES || brand in VIVO_NAMES ||
            !env.vivoOsName.isNullOrBlank() || !env.vivoOsVersion.isNullOrBlank() || !env.vivoDisplayId.isNullOrBlank()

    private fun detectVivo(env: DeviceEnvironment): OemIslandCapabilities {
        val osName = env.vivoOsName.orEmpty().trim().lowercase()
        val displayId = env.vivoDisplayId.orEmpty().trim()
        val rawVersion = env.vivoOsVersion.orEmpty().trim()
        val displayLower = displayId.lowercase()

        val displayOriginMajor = ORIGIN_DISPLAY_REGEX.find(displayId)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val numericVersionMajor = MAJOR_INT_REGEX.find(rawVersion)?.groupValues?.getOrNull(1)?.toIntOrNull()

        // The X300 Pro can report "Funtouch" here even when its display ID says "OriginOS 7".
        val isFuntouch = displayOriginMajor == null && (osName.contains("funtouch") ||
            (displayLower.contains("funtouch") && !displayLower.contains("origin")))
        val isOriginOs = !isFuntouch && (
            osName.contains("origin") ||
                displayLower.contains("origin") ||
                osName == "vos" ||
                (numericVersionMajor != null && env.vivoOverseas.equals("0", ignoreCase = true))
            )

        if (!isOriginOs) {
            return OemIslandCapabilities(
                family = OemIslandFamily.VIVO_FUNTOUCH_OS,
                oemName = "vivo / iQOO",
                osLabel = displayId.ifBlank { "Funtouch OS ${rawVersion.ifBlank { "" }}".trim() },
                osMajorVersion = numericVersionMajor,
                mediaIslandSupport = NativeMediaIslandSupport.NOT_SUPPORTED,
                supportsExperimentalSuperX = false,
                requiresPackageWhitelistForNativeMedia = false,
                userSummary = "Funtouch OS использует стандартный медиаплеер Android (MediaStyle) без Origin Island.",
                technicalNotes = "Legacy Funtouch OS builds do not expose Origin Island.",
            )
        }

        // Some Vivo builds store OriginOS major (4/5/6/7) in ro.vivo.os.version, while others
        // store the Android version (e.g. 17.0) there and put "OriginOS 7" in display.id.
        val originMajor = displayOriginMajor ?: numericVersionMajor?.takeIf { it in 1..9 }
        val osLabel = when {
            displayOriginMajor != null -> "OriginOS $displayOriginMajor"
            originMajor != null -> "OriginOS $originMajor"
            displayId.isNotBlank() -> displayId
            else -> "OriginOS"
        }

        return OemIslandCapabilities(
            family = OemIslandFamily.VIVO_ORIGIN_OS,
            oemName = "vivo / iQOO",
            osLabel = osLabel,
            osMajorVersion = originMajor,
            mediaIslandSupport = NativeMediaIslandSupport.OEM_WHITELIST_RESTRICTED,
            supportsExperimentalSuperX = originMajor == null || originMajor >= 5,
            requiresPackageWhitelistForNativeMedia = true,
            userSummary = "Музыкальная капсула в $osLabel доступна приложениям из списка поддержки vivo. Android показывает стандартное уведомление плеера.",
            technicalNotes = "Origin Player (com.vivo.musicwidgetmix) uses package allowlists, including on OriginOS 7. SystemUI may separately filter experimental notification.superx.* capsules.",
        )
    }

    private fun isXiaomiFamily(manufacturer: String, brand: String, env: DeviceEnvironment): Boolean =
        manufacturer in XIAOMI_NAMES || brand in XIAOMI_NAMES ||
            !env.hyperOsVersionName.isNullOrBlank() || !env.miuiVersionName.isNullOrBlank()

    private fun detectXiaomi(env: DeviceEnvironment): OemIslandCapabilities {
        val raw = env.hyperOsVersionName.orEmpty().trim()
        val major = HYPER_OS_MAJOR_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val isHyperOs = raw.startsWith("OS", ignoreCase = true) || major != null
        val label = if (isHyperOs) {
            major?.let { "HyperOS $it" } ?: "HyperOS ($raw)"
        } else {
            env.miuiVersionName?.takeIf { it.isNotBlank() }?.let { "MIUI $it" } ?: "Xiaomi OS"
        }

        val support = if (isHyperOs && (major == null || major >= 2)) {
            NativeMediaIslandSupport.SUPPORTED_VIA_MEDIA_STYLE
        } else {
            NativeMediaIslandSupport.STANDARD_MEDIA_STYLE
        }

        return OemIslandCapabilities(
            family = OemIslandFamily.XIAOMI_HYPER_OS,
            oemName = "Xiaomi / Redmi / POCO",
            osLabel = label,
            osMajorVersion = major,
            mediaIslandSupport = support,
            supportsExperimentalSuperX = false,
            requiresPackageWhitelistForNativeMedia = false,
            userSummary = if (support == NativeMediaIslandSupport.SUPPORTED_VIA_MEDIA_STYLE) {
                "$label обрабатывает плеер через стандартное уведомление MediaStyle; отображение в Hyper Island / Super Island зависит от версии прошивки и разрешений уведомлений."
            } else {
                "Используется стандартное уведомление плеера Android (MediaStyle)."
            },
            technicalNotes = "HyperOS 2+/3 consumes standard MediaStyle for media playback; miui.focus.param is Xiaomi's JSON extra for custom Focus Notifications.",
        )
    }

    private fun isOplusFamily(manufacturer: String, brand: String, env: DeviceEnvironment): Boolean =
        manufacturer in OPLUS_NAMES || brand in OPLUS_NAMES ||
            !env.oplusRomVersion.isNullOrBlank() || !env.realmeUiVersion.isNullOrBlank()

    private fun detectOplus(env: DeviceEnvironment): OemIslandCapabilities {
        val raw = env.oplusRomVersion?.takeIf { it.isNotBlank() } ?: env.realmeUiVersion.orEmpty()
        val major = MAJOR_INT_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val label = major?.let { "ColorOS / OxygenOS $it" } ?: "ColorOS / OxygenOS"
        return OemIslandCapabilities(
            family = OemIslandFamily.OPPO_COLOR_OS,
            oemName = "OPPO / OnePlus / Realme",
            osLabel = label,
            osMajorVersion = major,
            mediaIslandSupport = NativeMediaIslandSupport.OEM_WHITELIST_RESTRICTED,
            supportsExperimentalSuperX = false,
            requiresPackageWhitelistForNativeMedia = true,
            userSummary = "В $label капсула Fluid Cloud / Live Alerts для сторонних плееров зависит от системного белого списка OEM. Стандартное уведомление Android (MediaStyle) работает полностью.",
            technicalNotes = "ColorOS 14-16 / OxygenOS Fluid Cloud restricts third-party media capsule triggers unless whitelisted by OEM OTA.",
        )
    }

    private fun isSamsungFamily(manufacturer: String, brand: String, env: DeviceEnvironment): Boolean =
        manufacturer in SAMSUNG_NAMES || brand in SAMSUNG_NAMES || !env.oneUiVersion.isNullOrBlank()

    private fun detectSamsung(env: DeviceEnvironment): OemIslandCapabilities {
        val raw = env.oneUiVersion.orEmpty().trim()
        val parsed = MAJOR_INT_REGEX.find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
        val major = when {
            parsed == null -> null
            parsed >= 10000 -> parsed / 10000
            else -> parsed
        }
        val hasNowBar = major != null && major >= 7
        val label = major?.let { "One UI $it" } ?: "One UI"
        return OemIslandCapabilities(
            family = OemIslandFamily.SAMSUNG_ONE_UI,
            oemName = "Samsung",
            osLabel = label,
            osMajorVersion = major,
            mediaIslandSupport = if (hasNowBar) NativeMediaIslandSupport.SUPPORTED_VIA_MEDIA_STYLE else NativeMediaIslandSupport.STANDARD_MEDIA_STYLE,
            supportsExperimentalSuperX = false,
            requiresPackageWhitelistForNativeMedia = false,
            userSummary = if (hasNowBar) {
                "$label отображает активную MediaSession в Now Bar на экране блокировки и в полном виде в панели уведомлений."
            } else {
                "Используется стандартное уведомление плеера Android (MediaStyle)."
            },
            technicalNotes = "Samsung One UI 7/8 Now Bar reads standard Media3 MediaSession/MediaStyle notifications without custom OEM extras.",
        )
    }

    @SuppressLint("PrivateApi")
    internal fun readSystemProperty(key: String): String? = try {
        val clazz = Class.forName("android.os.SystemProperties")
        val get = clazz.getMethod("get", String::class.java, String::class.java)
        (get.invoke(null, key, "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: Throwable) {
        null
    }

    private val VIVO_NAMES = setOf("vivo", "iqoo")
    private val XIAOMI_NAMES = setOf("xiaomi", "redmi", "poco")
    private val OPLUS_NAMES = setOf("oppo", "oneplus", "realme")
    private val SAMSUNG_NAMES = setOf("samsung")
    private val ORIGIN_DISPLAY_REGEX = Regex("""origin\s*os\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val HYPER_OS_MAJOR_REGEX = Regex("""os(\d+)""", RegexOption.IGNORE_CASE)
    private val MAJOR_INT_REGEX = Regex("""(\d+)""")
}
