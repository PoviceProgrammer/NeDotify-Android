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
            addPath(pathData=PathParser().parsePathString("m8.2 4.7 12 7.3-12 7.3z").toNodes(),fill=SolidColor(Color.Black),stroke=null,strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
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
    val Favorite:ImageVector by lazy {
        ImageVector.Builder(name="LiquidFavorite",defaultWidth=24.dp,defaultHeight=24.dp,viewportWidth=24f,viewportHeight=24f,autoMirror=false).apply {
            addPath(pathData=PathParser().parsePathString("M20.84 4.61a5.5 5.5 0 0 0-7.78 0L12 5.67l-1.06-1.06a5.5 5.5 0 0 0-7.78 7.78L12 21.23l8.84-8.84a5.5 5.5 0 0 0 0-7.78z").toNodes(),fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.9f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round)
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
}
