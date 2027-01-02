package ru.nedotify.app.ui


import android.os.PowerManager
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.core.content.ContextCompat
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import dev.chrisbanes.haze.*
import ru.nedotify.app.data.Appearance
import ru.nedotify.app.ui.style.BrandedMotion
import ru.nedotify.app.ui.style.LocalUiStyle
import ru.nedotify.app.ui.style.UiStyle
import ru.nedotify.app.ui.style.brandedColorScheme
import ru.nedotify.app.ui.tokens.DesignTokens

internal data class GlassStyle(
    val enabled: Boolean = true,
    val tier: String = "balanced",
    val opacity: Int = 49,
    val blurPx: Int = 20,
    val backgroundBlurPx: Int = 0,
)

val Blue:Color
    @Composable get()=MaterialTheme.colorScheme.primary
val Night=Color(DesignTokens.Dark.background)
val LocalGlass=staticCompositionLocalOf { true }
internal val LocalGlassStyle = staticCompositionLocalOf { GlassStyle() }
internal val LocalTabStyle = staticCompositionLocalOf { "floating" }
internal val LocalShowPlatforms = staticCompositionLocalOf { true }
internal val LocalNavLabels = staticCompositionLocalOf { true }
val LocalPowerSave=staticCompositionLocalOf { false }
internal val LocalReduceMotion=staticCompositionLocalOf { false }
internal val LocalSystemReduceMotion=staticCompositionLocalOf<Boolean?> { null }
internal val LocalChromeContentVisible=staticCompositionLocalOf { true }
val LocalOffline=staticCompositionLocalOf { false }
internal val LocalAnimatedPalette = staticCompositionLocalOf<AnimatedAppPalette?> { null }
val LocalBackdrop=staticCompositionLocalOf<HazeState> { error("Missing backdrop") }

@Stable
internal class AnimatedAppPalette(
    val background: State<Color>,
    val surface: State<Color>,
    val primary: State<Color>,
    val primaryContainer: State<Color>,
    val secondaryContainer: State<Color>,
    val surfaceContainer: State<Color>,
    val surfaceContainerHigh: State<Color>,
)

@Composable
internal fun NeDotifyTheme(appearance:Appearance,dark:Boolean,artworkColor:Color?,powerSave:Boolean=LocalPowerSave.current,content:@Composable ()->Unit) {
    val systemReduceMotion = LocalSystemReduceMotion.current ?: rememberReducedMotion()
    val reduceMotion = appearance.reduceMotion || systemReduceMotion
    val resolvedAccentColor = when (appearance.accent) {
        "system" -> wallpaperColorScheme(dark).primary
        "track" -> artworkColor
        else -> null
    }
    val glassStyle = remember(
        appearance.glass,
        appearance.glassTier,
        appearance.glassOpacity,
        appearance.glassBlurPx,
        appearance.backgroundBlurPx,
    ) {
        GlassStyle(
            enabled = appearance.glass,
            tier = appearance.glassTier,
            opacity = appearance.glassOpacity,
            blurPx = appearance.glassBlurPx,
            backgroundBlurPx = appearance.backgroundBlurPx,
        )
    }
    val typography = remember(appearance.fontFamily, appearance.fontSizeSp) {
        sonethTypographyFor(appearance.fontFamily, appearance.fontSizeSp)
    }
    CompositionLocalProvider(
        LocalReduceMotion provides reduceMotion,
        LocalSystemReduceMotion provides systemReduceMotion,
        LocalGlass provides appearance.glass,
        LocalGlassStyle provides glassStyle,
        LocalTabStyle provides appearance.tabStyle,
        LocalShowPlatforms provides appearance.showPlatforms,
        LocalNavLabels provides appearance.navLabels,
    ) {
        NeDotifyTheme(
            dark = dark,
            accent = appearance.accent,
            artworkColor = resolvedAccentColor,
            dynamicColors = false,
            uiStyle = UiStyle.Branded,
            brandedTypography = typography,
            powerSave = powerSave,
            content = content,
        )
    }
}

@Composable
private fun wallpaperColorScheme(dark: Boolean): ColorScheme {
    val context = LocalContext.current
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    return remember(context, configuration, dark) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    }
}

@Composable
fun NeDotifyTheme(
    dark: Boolean,
    accent: String = "neutral",
    artworkColor: Color? = null,
    dynamicColors: Boolean = accent == "system",
    uiStyle: UiStyle = UiStyle.Classic,
    powerSave: Boolean = LocalPowerSave.current,
    content: @Composable () -> Unit,
) = NeDotifyTheme(dark, accent, artworkColor, dynamicColors, uiStyle, sonethTypography, powerSave, content)

@Composable
private fun NeDotifyTheme(
    dark: Boolean,
    accent: String,
    artworkColor: Color?,
    dynamicColors: Boolean,
    uiStyle: UiStyle,
    brandedTypography: Typography,
    powerSave: Boolean,
    content: @Composable () -> Unit,
) {
    val target=if(dynamicColors && artworkColor==null) {
        wallpaperColorScheme(dark)
    } else {
        val (primary,onPrimary)=themeAccentColors(if(uiStyle==UiStyle.Branded && accent=="system")"" else accent,dark)
        val isAmoled = accent == "amoled"
        val tintSurfaces = uiStyle == UiStyle.Branded && accent !in setOf("neutral", "amoled", "system", "")
        remember(dark,artworkColor,primary,onPrimary,uiStyle,isAmoled,tintSurfaces) {
            val accentColor = artworkColor ?: primary
            val resolvedOnPrimary = contrastInk(accentColor, onPrimary)
            if (uiStyle == UiStyle.Branded) {
                brandedColorScheme(
                    dark = dark,
                    primary = accentColor,
                    onPrimary = resolvedOnPrimary,
                    amoled = isAmoled,
                    surfaceTint = if (tintSurfaces) accentColor else null,
                )
            } else {
                neDotifyColorScheme(dark, accentColor, resolvedOnPrimary)
            }
        }
    }
    val animated = animatedPalette(target, powerSave)
    val typography = remember(uiStyle, brandedTypography) {
        if (uiStyle == UiStyle.Branded) brandedTypography else {
            fun type(size:Int,line:Int,weight:Int)=androidx.compose.ui.text.TextStyle(
                fontFamily=FontFamily.SansSerif,fontSize=size.sp,lineHeight=line.sp,fontWeight=FontWeight(weight))
            val body=type(DesignTokens.Typography.Body.size,DesignTokens.Typography.Body.lineHeight,DesignTokens.Typography.Body.weight)
            val small=type(DesignTokens.Typography.BodySmall.size,DesignTokens.Typography.BodySmall.lineHeight,DesignTokens.Typography.BodySmall.weight)
            val label=type(DesignTokens.Typography.Label.size,DesignTokens.Typography.Label.lineHeight,DesignTokens.Typography.Label.weight)
            val sectionTitle = DesignTokens.Typography.SectionTitle.let { type(it.size, it.lineHeight, it.weight) }
            val title=type(DesignTokens.Typography.Title.size,DesignTokens.Typography.Title.lineHeight,DesignTokens.Typography.Title.weight)
            val headline=type(DesignTokens.Typography.Headline.size,DesignTokens.Typography.Headline.lineHeight,DesignTokens.Typography.Headline.weight)
            Typography(
                headlineLarge=headline,headlineMedium=headline,headlineSmall=sectionTitle,
                titleLarge=title,titleMedium=body.copy(fontWeight=FontWeight.SemiBold),titleSmall=small.copy(fontWeight=FontWeight.SemiBold),
                bodyLarge=body,bodyMedium=body,bodySmall=small,
                labelLarge=small.copy(fontWeight=FontWeight.Medium),labelMedium=label,labelSmall=label
            )
        }
    }
    MaterialTheme(colorScheme = target, typography = typography) {
        CompositionLocalProvider(
            LocalContentColor provides target.onBackground,
            LocalUiStyle provides uiStyle,
            LocalAnimatedPalette provides animated,
            content = content,
        )
    }
}

@Composable
private fun animatedPalette(target:ColorScheme, powerSave:Boolean):AnimatedAppPalette? {
    if (LocalReduceMotion.current || powerSave) return null
    val transition=updateTransition(target,label="app-palette")
    @Composable fun color(label:String, role:(ColorScheme)->Color):State<Color> = transition.animateColor(
        transitionSpec={tween(DesignTokens.MotionBranded.palette,easing=LiquidEase)},label=label) { role(it) }
    val background=color("background"){it.background}
    val surface=color("surface"){it.surface}
    val primary=color("primary"){it.primary}
    val primaryContainer=color("selected-container"){it.primaryContainer}
    val secondaryContainer=color("secondary-container"){it.secondaryContainer}
    val surfaceContainer=color("surface-container"){it.surfaceContainer}
    val surfaceContainerHigh=color("surface-high"){it.surfaceContainerHigh}
    return remember(transition) {
        AnimatedAppPalette(
            background = background,
            surface = surface,
            primary = primary,
            primaryContainer = primaryContainer,
            secondaryContainer = secondaryContainer,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
        )
    }
}

/** Wallpaper-derived accent only; the app's neutral surfaces keep the reference's hierarchy. */
@Composable
fun themeAccentColors(name:String,dark:Boolean):Pair<Color,Color> {
    if(name=="system") {
        val context=LocalContext.current
        val scheme=if(dark)dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        return scheme.primary to scheme.onPrimary
    }
    return accentColor(name,dark) to if(dark)Color(DesignTokens.Dark.onPrimary) else Color(DesignTokens.Light.onPrimary)
}

fun accentColor(name:String,dark:Boolean):Color=when(name) {
    "track"->if(dark)Color(0xFF6BA6FF) else Color(0xFF1F58B8)
    "neutral"->if(dark)Color(0xFFDFEBEF) else Color(0xFF2D4852)
    "amoled"->if(dark)Color(0xFFE8ECF2) else Color(0xFF1B1D24)
    "cyan"->if(dark)Color(0xFF4CC9FF) else Color(0xFF006A94)
    "blue"->if(dark)Color(0xFF69ACFF) else Color(0xFF005AC4)
    "violet"->if(dark)Color(0xFFBDA1FF) else Color(0xFF6B42C8)
    "mint"->if(dark)Color(0xFF37D8BA) else Color(0xFF007563)
    "floral"->if(dark)Color(0xFFFF86B8) else Color(0xFFB82B64)
    "sand"->if(dark)Color(0xFFF2BE74) else Color(0xFF8C5A00)
    "sunset"->if(dark)Color(0xFFFF8562) else Color(0xFFB93C1A)
    "graphite"->if(dark)Color(0xFF9EA8BC) else Color(0xFF434C5E)
    else->if(dark)Color(DesignTokens.Dark.primary) else Color(DesignTokens.Light.primary)
}

@Composable
fun Modifier.glass(radius:Dp=DesignTokens.Radius.medium.dp,frosted:Boolean=false):Modifier {
    val colors=MaterialTheme.colorScheme
    val style = LocalGlassStyle.current
    val glassOn = LocalGlass.current && style.enabled
    val canBlur=frosted && !LocalPowerSave.current && !LocalReduceMotion.current && style.tier != "none" && style.blurPx > 0
    val enabled=canBlur && glassOn
    val shape=RoundedCornerShape(radius)
    val border = colors.onSurface.copy(alpha = .10f)
    if (!frosted) {
        val anim = LocalAnimatedPalette.current
        return this.clip(shape).drawBehind { drawRect(anim?.surface?.value ?: colors.surface) }
    }
    val targetBlur = when {
        !enabled -> 0.dp
        style.tier == "ultra" -> style.blurPx.dp
        else -> (style.blurPx * 0.7f).dp
    }
    val targetAlpha = if (glassOn) (1f - (style.opacity / 100f) * 0.72f).coerceIn(0.24f, 0.96f) else 1f
    val glassSpec = if (LocalReduceMotion.current || LocalPowerSave.current) snap<Dp>() else tween(DesignTokens.Motion.player, easing = LiquidEase)
    val tintSpec = if (LocalReduceMotion.current || LocalPowerSave.current) snap<Float>() else tween(DesignTokens.Motion.player, easing = LiquidEase)
    val blur by animateDpAsState(targetBlur, glassSpec, label = "glass-blur")
    val tint by animateFloatAsState(targetAlpha, tintSpec, label = "glass-tint")
    return this.clip(shape).then(if(canBlur && (enabled || blur>0.dp))Modifier.hazeEffect(LocalBackdrop.current,HazeStyle(
        backgroundColor=colors.surface,tint=HazeTint(colors.surface.copy(alpha=tint)),blurRadius=blur,
        noiseFactor=0f,fallbackTint=HazeTint(colors.surface))) else Modifier.background(colors.surface.copy(alpha = tint)))
        .border(1.dp,border,shape)
}

/** One observer per app composition, rather than one receiver per glass row/card. */
@Composable
internal fun rememberPowerSaveMode():Boolean {
    val context=LocalContext.current.applicationContext
    val power=remember(context) {context.getSystemService(Context.POWER_SERVICE) as PowerManager}
    var saving by remember(power) {mutableStateOf(power.isPowerSaveMode)}
    DisposableEffect(context,power) {
        val receiver=object:BroadcastReceiver() {
            override fun onReceive(context:Context,intent:Intent) {saving=power.isPowerSaveMode}
        }
        ContextCompat.registerReceiver(context,receiver,IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),ContextCompat.RECEIVER_NOT_EXPORTED)
        saving=power.isPowerSaveMode
        onDispose {context.unregisterReceiver(receiver)}
    }
    return saving
}

@Composable
fun NightSky(modifier:Modifier=Modifier,dark:Boolean=true,decorated:Boolean=true) {
    val background=MaterialTheme.colorScheme.background
    val accent=MaterialTheme.colorScheme.primary
    val anim=LocalAnimatedPalette.current
    Canvas(modifier) {
        drawRect(anim?.background?.value ?: background)
        if(!decorated)return@Canvas
        val w=size.width;val h=size.height
        val resolvedAccent=anim?.primary?.value ?: accent
        drawCircle(Brush.radialGradient(listOf(resolvedAccent.copy(alpha=if(dark).055f else .035f),Color.Transparent),
            Offset(w*.9f,h*.12f),w),w,Offset(w*.9f,h*.12f))
    }
}

internal val TransparentPainter = androidx.compose.ui.graphics.painter.ColorPainter(Color.Transparent)
private val DefaultCoverShape = RoundedCornerShape(DesignTokens.Radius.small.dp)

@Composable
fun Cover(url:String,modifier:Modifier=Modifier,description:String?=null,placeholder:ImageVector=AppIcons.Music,
    cachedOnly:Boolean=false, shape: androidx.compose.ui.graphics.Shape = DefaultCoverShape) {
    val context=LocalContext.current
    val model=rememberArtworkModel(url,offline=cachedOnly || LocalOffline.current,allowCachedNetwork=cachedOnly)
        ?.takeUnless { cachedOnly && it.startsWith("content:", ignoreCase = true) }
    val reduced = LocalReduceMotion.current
    val request = remember(model, context, reduced, cachedOnly) {
        model?.let {
            ImageRequest.Builder(context)
                .data(it)
                .precision(coil3.size.Precision.INEXACT)
                .crossfade(if (reduced) 0 else BrandedMotion.CoverCrossfade)
                .apply {
                    if (cachedOnly) networkCachePolicy(coil3.request.CachePolicy.DISABLED)
                }.build()
        }
    }
    var loaded by remember(model) { mutableStateOf(false) }
    val semMod = if (description != null) modifier.semantics { contentDescription = description } else modifier
    Box(
        semMod.clip(shape).then(if (loaded) Modifier else Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)),
        contentAlignment = Alignment.Center,
    ) {
        if (!loaded) {
            Icon(placeholder, null, modifier = Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                error = TransparentPainter,
                onSuccess = { loaded = true },
                onError = { loaded = false },
            )
        }
    }
}
@Composable
fun PageTitle(title:String,subtitle:String) {
    Column(Modifier.padding(bottom=DesignTokens.Spacing.sm.dp)) {
        Text(title,style=MaterialTheme.typography.headlineMedium)
        Text(subtitle,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=4.dp))
    }
}
@Composable
fun EmptyState(title:String,text:String,action:String?=null,onAction:()->Unit={}) {
    Column(Modifier.fillMaxWidth().glass().padding(DesignTokens.Spacing.xxl.dp),verticalArrangement=Arrangement.spacedBy(DesignTokens.Spacing.md.dp)) {
        Text(title,style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurface)
        Text(text,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(action!=null)ru.nedotify.app.ui.style.controls.BrandedButton(onAction){Text(action)}
    }
}
fun clock(ms:Long):String {
    val totalSec = ms.coerceAtLeast(0L) / 1_000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return if (sec < 10L) "$min:0$sec" else "$min:$sec"
}

internal fun contrastInk(background: Color, preferred: Color): Color {
    val backdrop = background.luminance() + .05f
    val ink = preferred.luminance() + .05f
    if (maxOf(backdrop, ink) / minOf(backdrop, ink) >= 4.5f) return preferred
    return if (backdrop >= .229f) Color.Black else Color.White
}

/** Every Material role is intentional: dialogs, chips and sliders share the app palette. */
internal fun neDotifyColorScheme(dark:Boolean,primary:Color,onPrimary:Color):ColorScheme {
    val surface=if(dark)Color(DesignTokens.Dark.surface) else Color(DesignTokens.Light.surface)
    val background=if(dark)Color(DesignTokens.Dark.background) else Color(DesignTokens.Light.background)
    val ink=if(dark)Color(DesignTokens.Dark.onSurface) else Color(DesignTokens.Light.onSurface)
    val muted=if(dark)Color(DesignTokens.Dark.onSurfaceVariant) else Color(DesignTokens.Light.onSurfaceVariant)
    val variant=if(dark)Color(DesignTokens.Dark.surfaceRaised) else Color(DesignTokens.Light.surfaceRaised)
    val container=primary.copy(alpha=if(dark).24f else .13f).compositeOver(surface)
    val secondary=if(dark)Color(0xFFA7CEE6) else Color(0xFF35617C)
    val tertiary=if(dark)Color(0xFFFF91C1) else Color(0xFF9C376B)
    val base=if(dark)darkColorScheme() else lightColorScheme()
    return base.copy(primary=primary,onPrimary=onPrimary,primaryContainer=container,onPrimaryContainer=ink,
        inversePrimary=accentColor("cyan",!dark),secondary=secondary,onSecondary=if(dark)Night else Color.White,
        secondaryContainer=secondary.copy(alpha=.2f).compositeOver(surface),onSecondaryContainer=ink,
        tertiary=tertiary,onTertiary=if(dark)Night else Color.White,
        tertiaryContainer=tertiary.copy(alpha=.2f).compositeOver(surface),onTertiaryContainer=ink,
        background=background,onBackground=ink,surface=surface,onSurface=ink,
        surfaceVariant=variant,onSurfaceVariant=muted,surfaceTint=primary,
        inverseSurface=if(dark)Color(0xFFE2EBF4) else Color(0xFF1C3042),inverseOnSurface=if(dark)Night else Color(0xFFF2F7FF),
        outline=if(dark)Color(DesignTokens.Dark.outline) else Color(DesignTokens.Light.outline),outlineVariant=if(dark)Color(DesignTokens.Dark.outline).copy(alpha=.55f) else Color(DesignTokens.Light.outline).copy(alpha=.35f),
        scrim=Color.Black,error=if(dark)Color(DesignTokens.Dark.error) else Color(DesignTokens.Light.error),
        onError=if(dark)Color(0xFF690005) else Color.White,errorContainer=if(dark)Color(0xFF93000A) else Color(0xFFFFDAD6),
        onErrorContainer=if(dark)Color(0xFFFFDAD6) else Color(0xFF410002),
        surfaceBright=variant,surfaceDim=background,
        surfaceContainerLowest=background,surfaceContainerLow=surface,
        surfaceContainer=surface,surfaceContainerHigh=variant,surfaceContainerHighest=variant)
}
