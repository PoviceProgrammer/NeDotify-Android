package ru.nedotify.app.ui

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import ru.nedotify.app.ui.tokens.DesignTokens

enum class DockPlacement(val id: String) {
    BOTTOM("bottom"),
    LEFT("left"),
    RIGHT("right");

    companion object {
        fun fromId(id: String): DockPlacement = entries.firstOrNull { it.id == id } ?: BOTTOM
    }
}

enum class DisplayScreenRole {
    SINGLE,
    OUTER,
    INNER,
}

internal const val WIDE_DOCK_MIN_HEIGHT_DP = 480
internal const val WIDE_FOLD_OUTER_MIN_WIDTH_DP = 360
internal const val WIDE_FOLD_OUTER_MIN_HEIGHT_DP = 420
internal const val WIDE_OUTER_GEOMETRY_MIN_SHORT_DP = 400
internal const val WIDE_OUTER_UNCONDITIONAL_WIDTH_DP = 480
internal const val WIDE_ASPECT_RATIO_THRESHOLD = 0.54f
internal const val FOLD_UNFOLDED_HINGE_ANGLE_DEG = 25f

private val GENERIC_WIDE_FOLD_REGEX = Regex("""\b(?:z[\s_-]*|mix[\s_-]*)?fold[\s_-]*(?:[89]|[1-9]\d)\b""")
private val EXPLICIT_WIDE_FOLD_REGEX = Regex("""\b(?:wide[\s_-]*fold|fold[\s_-]*wide|fold[\s_-]*special|fold[\s_-]*se)\b""")
private val SAMSUNG_WIDE_FOLD_CODE_REGEX = Regex("""\bsm-f9(?:58|[789]\d)[a-z0-9]*\b|\bsm-w902[5-9][a-z0-9]*\b|\bq[89]q?\b""")
private val XIAOMI_WIDE_FOLD_REGEX = Regex("""\bfold[\s_-]*(?:1[89]|[2-9]\d|max|wide|ultra)\b""")
private val HUAWEI_PURA_X_REGEX = Regex("""\bpura[\s_-]*x(?:\b|\d|[\s_-]*(?:max|pro|ultra))""")
private val HUAWEI_PURA_X_CODE_REGEX = Regex("""\bvde-[a-z0-9]+\b""")
private val HUAWEI_MATE_XT_REGEX = Regex("""\bmate[\s_-]*xt\b""")
private val PIXEL_FOLD_REGEX = Regex("""\bpixel(?:\s*\d+\s*(?:pro\s*)?)?fold\b""")
private val PIXEL_FOLD_CODE_REGEX = Regex("""\b(?:felix|comet)\b""")
private val SURFACE_DUO_REGEX = Regex("""\bsurface[\s_-]*duo\b""")
private val OPPO_FIND_N_REGEX = Regex("""\bfind[\s_-]*n(?:\b|\d)""")
private val ONEPLUS_OPEN_REGEX = Regex("""\boneplus[\s_-]*open\b""")
private val HONOR_MAGIC_V_REGEX = Regex("""\bmagic[\s_-]*v(?:s|\d)\b""")
private val VIVO_X_FOLD_REGEX = Regex("""\bx[\s_-]*fold(?:\b|\d)""")
private val TECNO_PHANTOM_V_FOLD_REGEX = Regex("""\bphantom[\s_-]*v[\s_-]*fold(?:\b|\d)""")
private val KNOWN_FOLDABLE_MODEL_REGEX = Regex("""\b(?:z[\s_-]*fold|mix[\s_-]*fold|fold\d*|mate[\s_-]*x\d*|flip\d*|razr|surface[\s_-]*duo)\b""")

data class DeviceScreenCapabilities(
    val windowWidthDp: Int,
    val windowHeightDp: Int,
    val smallestScreenWidthDp: Int = 0,
    val maxDisplayWidthDp: Int = 0,
    val maxDisplayHeightDp: Int = 0,
    val hasMultipleDisplays: Boolean = false,
    val hasHingeSensor: Boolean = false,
    val isDesktopDevice: Boolean = false,
    val isFoldableModel: Boolean = false,
    val isWideFoldDevice: Boolean = false,
    val hingeAngleDeg: Float? = null,
)

fun isKnownWideFoldDevice(
    manufacturer: String,
    brand: String,
    model: String,
    device: String,
    product: String,
): Boolean {
    val maker = "$manufacturer $brand".lowercase()
    val combined = listOf(manufacturer, brand, model, device, product)
        .joinToString(" ")
        .lowercase()
    val isSamsung = "samsung" in maker
    val isXiaomi = "xiaomi" in maker || "redmi" in maker || "poco" in maker
    val isHuawei = "huawei" in maker
    val isGoogle = "google" in maker

    return GENERIC_WIDE_FOLD_REGEX.containsMatchIn(combined) ||
        EXPLICIT_WIDE_FOLD_REGEX.containsMatchIn(combined) ||
        (isSamsung && SAMSUNG_WIDE_FOLD_CODE_REGEX.containsMatchIn(combined)) ||
        (isXiaomi && XIAOMI_WIDE_FOLD_REGEX.containsMatchIn(combined)) ||
        HUAWEI_PURA_X_REGEX.containsMatchIn(combined) ||
        (isHuawei && HUAWEI_PURA_X_CODE_REGEX.containsMatchIn(combined)) ||
        HUAWEI_MATE_XT_REGEX.containsMatchIn(combined) ||
        PIXEL_FOLD_REGEX.containsMatchIn(combined) ||
        (isGoogle && PIXEL_FOLD_CODE_REGEX.containsMatchIn(combined)) ||
        SURFACE_DUO_REGEX.containsMatchIn(combined) ||
        OPPO_FIND_N_REGEX.containsMatchIn(combined) ||
        ONEPLUS_OPEN_REGEX.containsMatchIn(combined) ||
        HONOR_MAGIC_V_REGEX.containsMatchIn(combined) ||
        VIVO_X_FOLD_REGEX.containsMatchIn(combined) ||
        TECNO_PHANTOM_V_FOLD_REGEX.containsMatchIn(combined)
}

fun isKnownFoldableModel(
    manufacturer: String,
    brand: String,
    model: String,
    device: String,
    product: String,
): Boolean {
    if (isKnownWideFoldDevice(manufacturer, brand, model, device, product)) return true
    val combined = listOf(manufacturer, brand, model, device, product)
        .joinToString(" ")
        .lowercase()
    return KNOWN_FOLDABLE_MODEL_REGEX.containsMatchIn(combined)
}

fun isFoldableDevice(capabilities: DeviceScreenCapabilities): Boolean =
    capabilities.hasHingeSensor ||
        capabilities.isWideFoldDevice ||
        capabilities.isFoldableModel ||
        capabilities.hasMultipleDisplays

fun currentDisplayScreenRole(capabilities: DeviceScreenCapabilities): DisplayScreenRole {
    if (!isFoldableDevice(capabilities)) return DisplayScreenRole.SINGLE
    if (capabilities.smallestScreenWidthDp >= DesignTokens.Layout.railBreakpoint ||
        minOf(capabilities.maxDisplayWidthDp, capabilities.maxDisplayHeightDp) >= DesignTokens.Layout.railBreakpoint ||
        minOf(capabilities.windowWidthDp, capabilities.windowHeightDp) >= DesignTokens.Layout.railBreakpoint
    ) {
        return DisplayScreenRole.INNER
    }
    if (capabilities.hingeAngleDeg != null && capabilities.hingeAngleDeg > FOLD_UNFOLDED_HINGE_ANGLE_DEG) {
        return DisplayScreenRole.INNER
    }
    return DisplayScreenRole.OUTER
}

fun hasWideOuterScreenGeometry(capabilities: DeviceScreenCapabilities): Boolean {
    if (capabilities.windowWidthDp < WIDE_FOLD_OUTER_MIN_WIDTH_DP ||
        capabilities.windowHeightDp < WIDE_FOLD_OUTER_MIN_HEIGHT_DP
    ) {
        return false
    }
    val shortSide = minOf(capabilities.windowWidthDp, capabilities.windowHeightDp)
    val longSide = maxOf(capabilities.windowWidthDp, capabilities.windowHeightDp)
    val aspectRatio = if (longSide > 0) shortSide.toFloat() / longSide.toFloat() else 0f
    return (capabilities.windowWidthDp >= WIDE_OUTER_UNCONDITIONAL_WIDTH_DP &&
        capabilities.windowHeightDp >= WIDE_DOCK_MIN_HEIGHT_DP) ||
        (shortSide >= WIDE_OUTER_GEOMETRY_MIN_SHORT_DP && aspectRatio >= WIDE_ASPECT_RATIO_THRESHOLD)
}

fun isWideScreenForDock(capabilities: DeviceScreenCapabilities): Boolean {
    if (capabilities.windowWidthDp >= DesignTokens.Layout.railBreakpoint &&
        capabilities.windowHeightDp >= WIDE_DOCK_MIN_HEIGHT_DP
    ) {
        return true
    }
    if (currentDisplayScreenRole(capabilities) == DisplayScreenRole.INNER &&
        capabilities.smallestScreenWidthDp >= DesignTokens.Layout.railBreakpoint
    ) {
        return false
    }
    if (capabilities.isWideFoldDevice &&
        capabilities.windowWidthDp >= WIDE_FOLD_OUTER_MIN_WIDTH_DP &&
        capabilities.windowHeightDp >= WIDE_FOLD_OUTER_MIN_HEIGHT_DP
    ) {
        return true
    }
    return hasWideOuterScreenGeometry(capabilities)
}

fun shouldShowDockSetting(
    capabilities: DeviceScreenCapabilities,
    currentPlacement: DockPlacement = DockPlacement.BOTTOM,
    dockOnInnerScreen: Boolean = true,
): Boolean =
    isWideScreenForDock(capabilities) ||
        capabilities.smallestScreenWidthDp >= DesignTokens.Layout.railBreakpoint ||
        (capabilities.maxDisplayWidthDp >= DesignTokens.Layout.railBreakpoint &&
            capabilities.maxDisplayHeightDp >= WIDE_DOCK_MIN_HEIGHT_DP) ||
        capabilities.hasMultipleDisplays ||
        capabilities.hasHingeSensor ||
        capabilities.isDesktopDevice ||
        capabilities.isWideFoldDevice ||
        capabilities.isFoldableModel ||
        currentPlacement != DockPlacement.BOTTOM ||
        !dockOnInnerScreen

fun shouldShowInnerScreenDockSetting(
    capabilities: DeviceScreenCapabilities,
    dockOnInnerScreen: Boolean = true,
): Boolean = isFoldableDevice(capabilities) || !dockOnInnerScreen

fun effectiveDockPlacement(
    preferred: DockPlacement,
    capabilities: DeviceScreenCapabilities,
    dockOnInnerScreen: Boolean = true,
): DockPlacement {
    if (preferred == DockPlacement.BOTTOM) return DockPlacement.BOTTOM
    if (currentDisplayScreenRole(capabilities) == DisplayScreenRole.INNER && !dockOnInnerScreen) {
        return DockPlacement.BOTTOM
    }
    return if (isWideScreenForDock(capabilities)) preferred else DockPlacement.BOTTOM
}

@Composable
internal fun rememberDeviceScreenCapabilities(
    windowWidthDp: Int,
    windowHeightDp: Int,
): DeviceScreenCapabilities {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current.density

    val staticHardware = remember(appContext) {
        val pm = appContext.packageManager
        val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val hasHingeSensor = runCatching {
            pm.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE) ||
                sensorManager?.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE) != null ||
                sensorManager?.getSensorList(Sensor.TYPE_HINGE_ANGLE)?.isNotEmpty() == true
        }.getOrDefault(false)
        val isDesktopDevice = runCatching {
            pm.hasSystemFeature(PackageManager.FEATURE_PC)
        }.getOrDefault(false)
        val isWideFoldDevice = isKnownWideFoldDevice(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
        )
        val isFoldableModel = isKnownFoldableModel(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            brand = Build.BRAND.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            product = Build.PRODUCT.orEmpty(),
        )
        StaticDeviceHardware(
            hasHingeSensor = hasHingeSensor,
            isDesktopDevice = isDesktopDevice,
            isWideFoldDevice = isWideFoldDevice,
            isFoldableModel = isFoldableModel,
        )
    }

    var hingeAngleDeg by remember { mutableStateOf<Float?>(null) }
    DisposableEffect(appContext, staticHardware.hasHingeSensor) {
        if (!staticHardware.hasHingeSensor) return@DisposableEffect onDispose {}
        val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return@DisposableEffect onDispose {}
        val hingeSensor = runCatching {
            sensorManager.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
        }.getOrNull() ?: return@DisposableEffect onDispose {}
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent?) {
                val angle = event?.values?.firstOrNull() ?: return
                if (!angle.isNaN()) hingeAngleDeg = angle
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        runCatching {
            sensorManager.registerListener(listener, hingeSensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        onDispose {
            runCatching { sensorManager.unregisterListener(listener) }
        }
    }

    val displayManager = remember(appContext) {
        appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
    }
    var displayRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(displayManager) {
        if (displayManager == null) return@DisposableEffect onDispose {}
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) { displayRevision++ }
            override fun onDisplayRemoved(displayId: Int) { displayRevision++ }
            override fun onDisplayChanged(displayId: Int) { displayRevision++ }
        }
        runCatching {
            displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        }
        onDispose {
            runCatching { displayManager.unregisterDisplayListener(listener) }
        }
    }

    val hasMultipleDisplays = remember(displayManager, displayRevision) {
        runCatching { (displayManager?.displays?.size ?: 0) > 1 }.getOrDefault(false)
    }

    val (maxDisplayWidthDp, maxDisplayHeightDp) = remember(context, density, configuration, displayRevision) {
        val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val bounds = runCatching { windowManager?.maximumWindowMetrics?.bounds }.getOrNull()
        if (bounds != null && density > 0f) {
            (bounds.width() / density).toInt() to (bounds.height() / density).toInt()
        } else {
            0 to 0
        }
    }

    val smallestScreenWidthDp = configuration.smallestScreenWidthDp.coerceAtLeast(0)

    return DeviceScreenCapabilities(
        windowWidthDp = windowWidthDp,
        windowHeightDp = windowHeightDp,
        smallestScreenWidthDp = smallestScreenWidthDp,
        maxDisplayWidthDp = maxDisplayWidthDp,
        maxDisplayHeightDp = maxDisplayHeightDp,
        hasMultipleDisplays = hasMultipleDisplays,
        hasHingeSensor = staticHardware.hasHingeSensor,
        isDesktopDevice = staticHardware.isDesktopDevice,
        isFoldableModel = staticHardware.isFoldableModel,
        isWideFoldDevice = staticHardware.isWideFoldDevice,
        hingeAngleDeg = hingeAngleDeg,
    )
}

private data class StaticDeviceHardware(
    val hasHingeSensor: Boolean,
    val isDesktopDevice: Boolean,
    val isWideFoldDevice: Boolean,
    val isFoldableModel: Boolean,
)
