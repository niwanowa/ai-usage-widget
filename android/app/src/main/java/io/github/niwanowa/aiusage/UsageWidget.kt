package io.github.niwanowa.aiusage

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.util.DisplayMetrics
import android.util.TypedValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import java.time.ZoneId

private val BACKGROUND = Color(0xFF0B0B0C)
private val CARD = Color(CARD_COLOR)
private val PRIMARY = Color(0xFFF2F2F2)
private val SECONDARY = Color(0xFFA3A3A8)
private val WARNING = Color(0xFFE8C35A)
private val OUTER_PADDING = 12.dp
private val CARD_PADDING = 14.dp
private val BAR_HEIGHT = 8.dp
private val DOT_SIZE = 10.dp

/** 左右の文字の間に空ける幅（dp）。端末の字体と測った幅の小さなずれもここで吸収する */
private const val MIN_GAP = 10f

private const val MUSE_PACKAGE = "com.facebook.aura"

class UsageWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = UsageWidget()

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        RefreshWorker.schedule(context)
        RefreshWorker.runNow(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        RefreshWorker.cancel(context)
    }
}

class RefreshAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) =
        RefreshWorker.runNow(context)
}

class UsageWidget : GlanceAppWidget() {
    // 棒を実際の幅で描くので、置かれた大きさごとに作る
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) = provideContent {
        val now by redrawnAt.collectAsState()
        val store = Store(context)
        Content(
            buildScreen(store.settings != null, store.usage, store.fetchedAt, store.result, now, ZoneId.systemDefault()),
        )
    }
}

@Composable
fun Content(screen: Screen) {
    val context = LocalContext.current
    val onTap = if (screen.opensSettings) {
        actionStartActivity(Intent(context, SettingsActivity::class.java))
    } else {
        actionRunCallback<RefreshAction>()
    }
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().background(BACKGROUND).cornerRadius(26.dp)
            .clickable(onTap).padding(OUTER_PADDING),
    ) {
        Ends(
            Side("AI 使用量", 13.sp, bold = true),
            Side(screen.header, 11.sp, if (screen.headerWarns) WARNING else SECONDARY),
            LocalSize.current.width - (OUTER_PADDING + 6.dp) * 2,
            GlanceModifier.padding(start = 6.dp, end = 6.dp, bottom = 8.dp),
        )
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            items(screen.cards, itemId = { it.service.ordinal.toLong() }) { card ->
                val muse = if (card.service == Service.MUSE) context.packageManager.getLaunchIntentForPackage(MUSE_PACKAGE) else null
                // カードの間の余白もタップできるように、余白ごと1つの項目にする
                Box(
                    GlanceModifier.fillMaxWidth().clickable(if (muse != null) actionStartActivity(muse) else onTap)
                        .padding(bottom = if (card == screen.cards.last()) 0.dp else 7.dp),
                ) {
                    CardView(card)
                }
            }
        }
    }
}

@Composable
private fun CardView(card: Card) {
    val width = LocalSize.current.width - (OUTER_PADDING + CARD_PADDING) * 2
    Column(
        GlanceModifier.fillMaxWidth().background(CARD).cornerRadius(18.dp)
            .padding(start = CARD_PADDING, end = CARD_PADDING, top = 10.dp, bottom = 11.dp),
    ) {
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Spacer(GlanceModifier.size(DOT_SIZE).background(Color(card.service.color)).cornerRadius(4.dp))
            Ends(
                Side(card.service.title, 14.5.sp, bold = true),
                Side(card.note, 11.sp, if (card.noteWarns) WARNING else SECONDARY),
                width - DOT_SIZE - 8.dp,
                GlanceModifier.padding(start = 8.dp),
            )
        }
        card.rows.forEach { RowView(it, card, width) }
    }
}

@Composable
private fun RowView(row: io.github.niwanowa.aiusage.Row, card: Card, width: Dp) {
    Ends(Side(row.label, 13.sp), Side(row.value, 13.sp, bold = row.bar != null), width, GlanceModifier.padding(top = 4.5.dp))
    if (row.bar != null) {
        val density = LocalContext.current.resources.displayMetrics.density
        Image(
            provider = ImageProvider(drawBar(row.bar, card.service.color, card.dim, width.value, BAR_HEIGHT.value, density)),
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = GlanceModifier.fillMaxWidth().padding(top = 2.dp).height(BAR_HEIGHT + 2.dp),
        )
    }
    if (row.bottomStart.isNotEmpty()) {
        Ends(Side(row.bottomStart, 11.sp, SECONDARY), Side(row.bottomEnd, 11.sp, SECONDARY), width, GlanceModifier.padding(top = 2.dp))
    }
}

private class Side(val text: String, val size: TextUnit, val color: Color = PRIMARY, val bold: Boolean = false)

/** 左右の端に文字を置く。[width] に並びきらなければ、切らずに2段にする */
@Composable
private fun Ends(start: Side, end: Side, width: Dp, modifier: GlanceModifier) {
    val metrics = LocalContext.current.resources.displayMetrics
    val needed = (textWidth(start, metrics) + textWidth(end, metrics)) / metrics.density + if (end.text.isEmpty()) 0f else MIN_GAP
    if (needed <= width.value) {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(start, GlanceModifier.defaultWeight())
            Label(end)
        }
    } else {
        Column(modifier.fillMaxWidth()) {
            Label(start, GlanceModifier.fillMaxWidth(), maxLines = 3)
            if (end.text.isNotEmpty()) Label(end, GlanceModifier.fillMaxWidth(), TextAlign.End, maxLines = 3)
        }
    }
}

private fun textWidth(side: Side, metrics: DisplayMetrics) = Paint().run {
    textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, side.size.value, metrics)
    typeface = if (side.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    measureText(side.text)
}

@Composable
private fun Label(side: Side, modifier: GlanceModifier = GlanceModifier, align: TextAlign = TextAlign.Start, maxLines: Int = 1) {
    Text(
        side.text,
        modifier,
        TextStyle(ColorProvider(side.color), side.size, if (side.bold) FontWeight.Bold else FontWeight.Normal, textAlign = align),
        maxLines = maxLines,
    )
}
