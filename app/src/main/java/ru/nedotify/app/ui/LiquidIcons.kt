package ru.nedotify.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Native vector paths transcribed from the user-supplied Liquid Music SVG kit. */
object LiquidIcons {
    val Home:ImageVector by lazy {
        ImageVector.Builder(name="LiquidHome",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m3 10 9-7 9 7v10a1 1 0 0 1-1 1h-5v-7H9v7H4a1 1 0 0 1-1-1z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Search:ImageVector by lazy {
        ImageVector.Builder(name="LiquidSearch",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M3.8 10.9 A7.1 7.1 0 1 0 18 10.9 A7.1 7.1 0 1 0 3.8 10.9 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("m16.4 16.4 4.5 4.5").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Library:ImageVector by lazy {
        ImageVector.Builder(name="LiquidLibrary",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4.7 3.5v17M9 3.5v17M13.2 5.5l5.2-1.4 4.1 15.2-5.2 1.4z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M2.8 20.5h8.1").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Play:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPlay",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m6.5 4.7 12 7.3-12 7.3z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Pause:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPause",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M7.5 4.5v15M16.5 4.5v15").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=4.5f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Next:ImageVector by lazy {
        ImageVector.Builder(name="LiquidNext",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m4.8 5.8 12 6.2-12 6.2z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M19.3 5.1v13.8").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=2.6f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Previous:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPrevious",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m19.2 5.8-12 6.2 12 6.2z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M4.7 5.1v13.8").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=2.6f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    internal val SkipDouble: ImageVector by lazy {
        ImageVector.Builder("LiquidSkipDouble", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M2 6.8Q2 5.5 3.1 6.2l7.2 5q1.1.8 0 1.6l-7.2 5Q2 18.5 2 17.2ZM12 6.8q0-1.3 1.1-.6l7.2 5q1.1.8 0 1.6l-7.2 5q-1.1.7-1.1-.6Z",
                ).toNodes(),
                fill = SolidColor(Color.Black),
            )
        }.build()
    }
    internal val LyricsSettings: ImageVector by lazy {
        ImageVector.Builder("LiquidLyricsSettings", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M2.5 7.5h9m5 0h5M2.5 16.5h4m5 0h10M11.5 7.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0ZM6.5 16.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0Z",
                ).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round,
            )
        }.build()
    }
    val Favorite:ImageVector by lazy {
        ImageVector.Builder(name="LiquidFavorite",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78L12 21.23l8.84-8.84a5.5 5.5 0 0 0 0-7.78z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    internal val Dislike: ImageVector by lazy {
        ImageVector.Builder("LiquidDislike", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = PathParser().parsePathString(
                    "M12 21S2.8 15.5 2.8 8.8A5.2 5.2 0 0 1 12 5.5a5.2 5.2 0 0 1 9.2 3.3C21.2 15.5 12 21 12 21ZM12 5.5l-2.4 4 4.5 3.2-3.1 3.8 1 4.5",
                ).toNodes(),
                stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }.build()
    }

    internal val LyricsLetter: ImageVector by lazy {
        ImageVector.Builder("LiquidLyricsLetter", 24.dp, 24.dp, 24f, 24f).apply {
            addPath(
                pathData = PathParser().parsePathString("M5 4h14v2.3h-5.8V20h-2.4V6.3H5Z").toNodes(),
                fill = SolidColor(Color.Black),
            )
        }.build()
    }
    val More:ImageVector by lazy {
        ImageVector.Builder(name="LiquidMore",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M3.7 12 A1.3 1.3 0 1 0 6.3 12 A1.3 1.3 0 1 0 3.7 12 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M10.7 12 A1.3 1.3 0 1 0 13.3 12 A1.3 1.3 0 1 0 10.7 12 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M17.7 12 A1.3 1.3 0 1 0 20.3 12 A1.3 1.3 0 1 0 17.7 12 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Shuffle:ImageVector by lazy {
        ImageVector.Builder(name="LiquidShuffle",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M17 3h4v4M3 17h3c5 0 7-10 12-10h3M17 21h4v-4M3 7h3c2.8 0 4.3 2 5.7 4.4M14.1 16.9C15.3 18.2 16.6 19 18 19h3").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Repeat:ImageVector by lazy {
        ImageVector.Builder(name="LiquidRepeat",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m17 2 4 4-4 4M3 10V8a2 2 0 0 1 2-2h16M7 22l-4-4 4-4M21 14v2a2 2 0 0 1-2 2H3").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Queue:ImageVector by lazy {
        ImageVector.Builder(name="LiquidQueue",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 5h16M4 10h16M4 15h10M4 20h10M18 15l4 3-4 3z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Lyrics:ImageVector by lazy {
        ImageVector.Builder(name="LiquidLyrics",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 4h16M4 9h13M4 14h16M4 19h9").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M18.6 19 A1.4 1.4 0 1 0 21.4 19 A1.4 1.4 0 1 0 18.6 19 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Back:ImageVector by lazy {
        ImageVector.Builder(name="LiquidBack",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=true).apply {
            addPath(pathData=PathParser().parsePathString("m15.5 4.5-7.5 7.5 7.5 7.5").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Download:ImageVector by lazy {
        ImageVector.Builder(name="LiquidDownload",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M12 3v12m-5-5 5 5 5-5M4 18v3h16v-3").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Sort:ImageVector by lazy {
        ImageVector.Builder(name="LiquidSort",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 6h16M4 12h12M4 18h8").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Grid:ImageVector by lazy {
        ImageVector.Builder(name="LiquidGrid",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 3 H9 Q10 3 10 4 V9 Q10 10 9 10 H4 Q3 10 3 9 V4 Q3 3 4 3 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M15 3 H20 Q21 3 21 4 V9 Q21 10 20 10 H15 Q14 10 14 9 V4 Q14 3 15 3 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M4 14 H9 Q10 14 10 15 V20 Q10 21 9 21 H4 Q3 21 3 20 V15 Q3 14 4 14 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M15 14 H20 Q21 14 21 15 V20 Q21 21 20 21 H15 Q14 21 14 20 V15 Q14 14 15 14 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Plus:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPlus",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M12 4v16M4 12h16").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Device:ImageVector by lazy {
        ImageVector.Builder(name="LiquidDevice",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M5 4.3 H19 Q21 4.3 21 6.3 V14.9 Q21 16.9 19 16.9 H5 Q3 16.9 3 14.9 V6.3 Q3 4.3 5 4.3 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M8 21h8m-4-4v4").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Check:ImageVector by lazy {
        ImageVector.Builder(name="LiquidCheck",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("m4 12 5 5L20 6").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Chevron:ImageVector by lazy {
        ImageVector.Builder(name="LiquidChevron",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=true).apply {
            addPath(pathData=PathParser().parsePathString("m9 6 6 6-6 6").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Close:ImageVector by lazy {
        ImageVector.Builder(name="LiquidClose",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M5 5l14 14M19 5 5 19").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Music:ImageVector by lazy {
        ImageVector.Builder(name="LiquidMusic",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M9 17V5l11-2v12M9 9l11-2").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M4 18 A2.5 2 0 1 0 9 18 A2.5 2 0 1 0 4 18 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M15 16 A2.5 2 0 1 0 20 16 A2.5 2 0 1 0 15 16 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Clock:ImageVector by lazy {
        ImageVector.Builder(name="LiquidClock",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M3 12 A9 9 0 1 0 21 12 A9 9 0 1 0 3 12 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M12 6v6l4 2").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Wave:ImageVector by lazy {
        ImageVector.Builder(name="LiquidWave",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 16V9m5 11V4m5 13V7m5 8v-5").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=3f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Soundwave:ImageVector by lazy {
        ImageVector.Builder(name="LiquidEqualizer",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 10v4M8 6v12M12 3v18M16 6v12M20 10v4").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=2.1f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val ArrowForward:ImageVector by lazy {
        ImageVector.Builder(name="LiquidArrowForward",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=true).apply {
            addPath(pathData=PathParser().parsePathString("M5 12h14m-6-6 6 6-6 6").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val PlaylistPlay:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPlaylistPlay",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=true).apply {
            addPath(pathData=PathParser().parsePathString("m4 6 6 4-6 4z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M13 7h7M13 12h7M4 18h16").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val FolderOpen:ImageVector by lazy {
        ImageVector.Builder(name="LiquidFolderOpen",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M4 20h16a2 2 0 0 0 2-2V8a2 2 0 0 0-2-2h-7.93a2 2 0 0 1-1.66-.9l-.82-1.2A2 2 0 0 0 7.93 3H4a2 2 0 0 0-2 2v13c0 1.1.9 2 2 2Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val MoreVertical:ImageVector by lazy {
        ImageVector.Builder(name="LiquidMoreVertical",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M10.7 5 A1.3 1.3 0 1 0 13.3 5 A1.3 1.3 0 1 0 10.7 5 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M10.7 12 A1.3 1.3 0 1 0 13.3 12 A1.3 1.3 0 1 0 10.7 12 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M10.7 19 A1.3 1.3 0 1 0 13.3 19 A1.3 1.3 0 1 0 10.7 19 Z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val Person:ImageVector by lazy {
        ImageVector.Builder(name="LiquidPerson",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M8 8 A4 4 0 1 0 16 8 A4 4 0 1 0 8 8 Z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M5 20a7 7 0 0 1 14 0").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
    val ProfileChart by outline("ProfileChart", "M4 19h16M7 15v-3m5 3V8m5 7V5")
    val ProfileStorage by outline("ProfileStorage", "M5 7a7 3 0 1 0 14 0A7 3 0 1 0 5 7ZM5 7v10a7 3 0 0 0 14 0V7M5 12a7 3 0 0 0 14 0")
    val ProfileAppearance by outline("ProfileAppearance", "M12 3a9 9 0 1 0 0 18h1a2 2 0 0 0 1.5-3.3 1.5 1.5 0 0 1 1.1-2.5H17a4 4 0 0 0 4-4c0-4.5-4-8.2-9-8.2ZM7 12h.1M9 8h.1M13 7h.1M17 10h.1")
    val ProfilePanels by outline("ProfilePanels", "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM7 16h10")
    val ProfilePrivacy by outline("ProfilePrivacy", "M12 3l8 3v5c0 4.5-3 8-8 10-5-2-8-5.5-8-10V6l8-3Z")
    val ProfileInfo by outline("ProfileInfo", "M3 12a9 9 0 1 0 18 0 9 9 0 1 0-18 0ZM12 11v5m0-8h.1")
    val ProfileTransfers by outline("ProfileTransfers", "M4 8h15m-4-4 4 4-4 4M20 16H5m4-4-4 4 4 4")
    val Bell by outline("LiquidBell", "M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9M10.3 21a1.94 1.94 0 0 0 3.4 0")
    val DockBottom by outline("LiquidDockBottom", "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM6 16h12")
    val DockLeft by outline("LiquidDockLeft", "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM8 7v10")
    val DockRight by outline("LiquidDockRight", "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2ZM16 7v10")

    private fun outline(name: String, path: String) = lazy {
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            addPath(PathParser().parsePathString(path).toNodes(), fill = null, stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }.build()
    }

    val Settings:ImageVector by lazy {
        ImageVector.Builder(name="LiquidSettings",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M9 12a3 3 0 1 0 6 0a3 3 0 1 0 -6 0").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
            addPath(pathData=PathParser().parsePathString("M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
        }.build()
    }
}
