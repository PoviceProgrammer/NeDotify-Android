package ru.nedotify.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ru.nedotify.app.data.DailyListening
import ru.nedotify.app.data.ReportPeriod
import ru.nedotify.app.ui.tokens.DesignTokens
import java.time.format.DateTimeFormatter
import java.util.Locale

internal fun reportPeriodLabel(period:ReportPeriod)=when(period) {
    ReportPeriod.WEEK->"7 дней"
    ReportPeriod.MONTH->"30 дней"
    ReportPeriod.ALL->"Всё время"
}

internal fun listeningTime(ms:Long):String {
    val minutes=ms.coerceAtLeast(0)/60_000
    return when {
        ms in 1..59_999->"меньше минуты"
        minutes>=60->"${minutes/60} ч ${minutes%60} мин"
        else->"$minutes мин"
    }
}

@Composable
internal fun ProfileStatTile(title:String,value:String,icon:ImageVector,modifier:Modifier=Modifier,onClick:(()->Unit)?=null) {
    Column(modifier.glass(14.dp).then(if(onClick!=null)Modifier.clickable(onClick=onClick) else Modifier).padding(12.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)) {
        AnimatedIcon(icon,null,tint=Blue,modifier=Modifier.size(27.dp))
        LiquidSwap(value,label="profile-stat") { count ->
            Text(count,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
        }
        Text(title,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ProfileShortcut(title:String,subtitle:String,icon:ImageVector,onClick:()->Unit) {
    Row(Modifier.fillMaxWidth().glass(14.dp).clickable(onClick=onClick).padding(14.dp),verticalAlignment=Alignment.CenterVertically) {
        AnimatedIcon(icon,null,tint=Blue,modifier=Modifier.size(27.dp))
        Column(Modifier.weight(1f).padding(horizontal=12.dp)) {
            Text(title,style=MaterialTheme.typography.bodyMedium)
            Text(subtitle,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AnimatedIcon(AppIcons.Chevron,null,tint=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ReportComparison(previousMs:Long?,changePercent:Double?) {
    val text=when {
        previousMs==null->"За всё время"
        previousMs==0L->"В прошлом периоде прослушиваний не было"
        changePercent==null || !changePercent.isFinite()->"Прошлый период: ${listeningTime(previousMs)}"
        else->"${if(changePercent>0)"+" else ""}${String.format(Locale.ROOT,"%.0f",changePercent)}% к прошлому периоду · было ${listeningTime(previousMs)}"
    }
    Text(text,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Bars are decorative; equivalent daily values are available to TalkBack. */
@Composable
internal fun ListeningChart(daily:List<DailyListening>,modifier:Modifier=Modifier,maxDays:Int=30,showLabel:Boolean=true) {
    val days=daily.takeLast(maxDays)
    if(days.isEmpty())return
    val accent=Blue
    val muted=MaterialTheme.colorScheme.outline.copy(alpha=.4f)
    val format=chartDateFormat
    val description=days.joinToString("; ") {"${format.format(it.date)}: ${listeningTime(it.listenedMs)}"}
    val max=days.maxOf {it.listenedMs}.coerceAtLeast(1L)
    val reduced = LocalReduceMotion.current
    var animatedOnce by rememberSaveable { mutableStateOf(false) }
    val reveal = remember(days.first().date, days.last().date) { Animatable(if (animatedOnce || reduced) 1f else 0f) }
    LaunchedEffect(reveal, reduced) {
        if (reduced || animatedOnce) {
            reveal.snapTo(1f)
        } else {
            reveal.animateTo(1f, tween(DesignTokens.MotionBranded.palette, easing = LiquidEase))
        }
        animatedOnce = true
    }
    Column(modifier.fillMaxWidth()) {
        if (showLabel) Text(if(daily.size>maxDays)"Последние $maxDays дней" else "По дням",style=MaterialTheme.typography.labelMedium)
        Canvas(Modifier.fillMaxWidth().height(112.dp).padding(top=12.dp).semantics {contentDescription=description}) {
            val step=size.width/days.size
            val width=(step*.66f).coerceAtLeast(1f)
            days.forEachIndexed {index,day->
                val rate=(day.listenedMs.toDouble()/max).toFloat()
                val height=(rate*reveal.value*size.height).coerceAtLeast(2f)
                drawRoundRect(if(day.listenedMs>0)accent else muted,Offset(index*step+(step-width)/2,size.height-height),Size(width,height),CornerRadius(3.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top=6.dp),horizontalArrangement=Arrangement.SpaceBetween) {
            Text(format.format(days.first().date),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(days.size>1)Text(format.format(days.last().date),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val peak=days.maxByOrNull {it.listenedMs}
        if(peak!=null && peak.listenedMs>0)Text("Больше всего: ${format.format(peak.date)} — ${listeningTime(peak.listenedMs)}",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=6.dp))
        Text("Прослушивания сгруппированы по дате начала сессии",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=6.dp))
    }
}

private val chartDateFormat=DateTimeFormatter.ofPattern("d MMM",Locale.forLanguageTag("ru"))
